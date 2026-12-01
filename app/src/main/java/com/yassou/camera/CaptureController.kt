package com.yassou.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class PhotoMode(val label: String) {
    MP_12("12MP"),
    MP_24("24MP"),
    MP_48("48MP"),
    RAW("RAW"),
    NIGHT("Night")
}

enum class AspectRatioMode(val label: String, val ratioFloat: Float) {
    RATIO_3_4("3:4", 3f / 4f),
    RATIO_9_16("9:16", 9f / 16f),
    RATIO_1_1("1:1", 1f),
    RATIO_CINEMA("Cinema", 9f / 21f)
}

enum class FlashCycleMode(val label: String) {
    AUTO("Flash Auto"),
    ON("Flash On"),
    OFF("Flash Off");

    fun next(): FlashCycleMode = when (this) {
        AUTO -> ON
        ON -> OFF
        OFF -> AUTO
    }
}

enum class HdrCycleMode(val label: String) {
    AUTO("HDR Auto"),
    ON("HDR On"),
    OFF("HDR Off");

    fun next(): HdrCycleMode = when (this) {
        AUTO -> ON
        ON -> OFF
        OFF -> AUTO
    }
}

enum class AiCycleMode(val label: String) {
    OFF("AI Off"),
    ON("AI On");

    fun next(): AiCycleMode = when (this) {
        OFF -> ON
        ON -> OFF
    }
}

private enum class SaveSubfolder(val relPath: String, val fallbackSub: String) {
    DCIM_PHOTOS("DCIM/LumenPro", "LumenPro"),
    DCIM_DNGS("DCIM/LumenPro", "LumenPro")
}

class CaptureController(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onLiveTelemetry: (evIndex: Int, focusDiopters: Float?) -> Unit = { _, _ -> }
) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraThread = HandlerThread("camera").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val backId: String? = findBackCameraId()
    private val backChars: CameraCharacteristics? = backId?.let { manager.getCameraCharacteristics(it) }
    private val streamMap = backChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)

    private val sensorOrientation: Int =
        backChars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

    private val activeArray: Rect? =
        backChars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

    private val isoRange: Range<Int>? =
        backChars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)

    private val exposureTimeRangeNs: Range<Long>? =
        backChars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)

    val evRange: Range<Int>? = backChars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)

    val evStep: Float = backChars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
        ?.let { it.numerator.toFloat() / it.denominator } ?: 1f

    val minFocusDiopters: Float =
        backChars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f

    private val rawSizes: List<Size> = streamMap
        ?.getOutputSizes(ImageFormat.RAW_SENSOR)
        ?.sortedByDescending { it.width.toLong() * it.height }
        ?: emptyList()

    private val jpegSizes: List<Size> = buildList {
        streamMap?.getOutputSizes(ImageFormat.JPEG)?.let { addAll(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            streamMap?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.let { addAll(it) }
        }
    }.distinctBy { "${it.width}x${it.height}" }
        .sortedByDescending { it.width.toLong() * it.height }

    val rawSize: Size? = rawSizes.firstOrNull { it.width.toLong() * it.height >= 45_000_000L }
        ?: rawSizes.firstOrNull()

    val bestJpegSize: Size? = jpegSizes.firstOrNull { it.width * 3 == it.height * 4 }
        ?: jpegSizes.firstOrNull()

    val size12MpJpeg: Size? = jpegSizes.firstOrNull {
        val mp = it.width.toLong() * it.height
        mp in 11_000_000L..14_000_000L && it.width * 3 == it.height * 4
    } ?: jpegSizes.firstOrNull { it.width.toLong() * it.height >= 11_000_000L }
    ?: bestJpegSize

    val previewSize: Size = streamMap
        ?.getOutputSizes(SurfaceTexture::class.java)
        ?.filter { it.width <= 1920 && it.width * 3 == it.height * 4 }
        ?.maxByOrNull { it.width.toLong() * it.height }
        ?: Size(1440, 1080)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var rawReader: ImageReader? = null
    private var jpegReader: ImageReader? = null
    private var previewSurface: Surface? = null

    private var photoMode: PhotoMode = PhotoMode.MP_12
    private var flashMode: FlashCycleMode = FlashCycleMode.AUTO
    private var hdrMode: HdrCycleMode = HdrCycleMode.AUTO
    private var aiMode: AiCycleMode = AiCycleMode.OFF
    private var zoomRatio: Float = 1f
    private var evIndex = 0
    private var autoFocusEnabled = true
    private var manualFocus: Float? = null
    private var aeLocked = false
    private var afRegion: MeteringRectangle? = null
    private var aeRegion: MeteringRectangle? = null
    @Volatile private var lastIso: Int? = null

    private var viewW = 0f
    private var viewH = 0f

    private val pairLock = Any()
    private var pendingImage: Image? = null
    private var pendingResult: TotalCaptureResult? = null
    @Volatile private var shotInFlight = false

    fun updateViewSize(width: Int, height: Int) {
        viewW = width.toFloat()
        viewH = height.toFloat()
    }

    @SuppressLint("MissingPermission")
    fun open(texture: SurfaceTexture) {
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(texture)
        cameraHandler.post {
            if (device != null) {
                surface.release()
                return@post
            }
            val id = backId
            if (id == null) {
                surface.release()
                report("No back camera found")
                return@post
            }
            previewSurface = surface
            try {
                manager.openCamera(id, deviceCallback, cameraHandler)
            } catch (e: CameraAccessException) {
                report("Open failed: error ${e.reason}")
            } catch (e: SecurityException) {
                report("Camera permission missing")
            }
        }
    }

    fun setPhotoMode(mode: PhotoMode) {
        cameraHandler.post {
            photoMode = mode
            pushRepeating()
            report("Mode: ${mode.label}")
        }
    }

    fun setFlashMode(mode: FlashCycleMode) {
        cameraHandler.post {
            flashMode = mode
            pushRepeating()
            report(mode.label)
        }
    }

    fun setHdrMode(mode: HdrCycleMode) {
        cameraHandler.post {
            hdrMode = mode
            pushRepeating()
            report(mode.label)
        }
    }

    fun setAiMode(mode: AiCycleMode) {
        cameraHandler.post {
            aiMode = mode
            pushRepeating()
            report(mode.label)
        }
    }

    fun setZoom(zoom: Float) {
        cameraHandler.post {
            zoomRatio = zoom.coerceAtLeast(1f)
            pushRepeating()
        }
    }

    fun tapAt(x: Float, y: Float) {
        if (viewW <= 0f || viewH <= 0f) return
        val u = (x / viewW).coerceIn(0f, 1f)
        val v = (y / viewH).coerceIn(0f, 1f)
        cameraHandler.post { focusAt(u, v) }
    }

    fun setExposureIndex(index: Int) {
        cameraHandler.post {
            evIndex = index
            pushRepeating()
        }
    }

    fun setAutoFocusEnabled(enabled: Boolean, fallbackDiopters: Float? = null) {
        cameraHandler.post {
            autoFocusEnabled = enabled
            if (enabled) {
                manualFocus = null
                afRegion = null
                aeRegion = null
                report("AF enabled")
            } else {
                val safeDiopters = (fallbackDiopters ?: manualFocus ?: 3f)
                    .coerceIn(0f, if (minFocusDiopters > 0f) minFocusDiopters else 10f)
                manualFocus = safeDiopters
                report("Manual focus: ${"%.2f".format(safeDiopters)} D")
            }
            pushRepeating()
        }
    }

    fun setManualFocus(diopters: Float) {
        cameraHandler.post {
            autoFocusEnabled = false
            manualFocus = diopters.coerceIn(0f, if (minFocusDiopters > 0f) minFocusDiopters else 10f)
            pushRepeating()
        }
    }

    fun setAeLock(locked: Boolean) {
        cameraHandler.post {
            aeLocked = locked
            pushRepeating()
        }
    }

    fun captureCurrentMode() {
        cameraHandler.post {
            when (photoMode) {
                PhotoMode.RAW -> triggerRawCapture()
                PhotoMode.MP_12, PhotoMode.MP_24, PhotoMode.MP_48, PhotoMode.NIGHT ->
                    triggerJpegCapture(photoMode)
            }
        }
    }

    private fun resolveAfMode(): Int = if (autoFocusEnabled && manualFocus == null) {
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    } else {
        CaptureRequest.CONTROL_AF_MODE_OFF
    }

    private fun triggerRawCapture() {
        val cam = device
        val s = session
        val reader = rawReader
        if (cam == null || s == null || reader == null) {
            report("Camera not ready")
            return
        }
        if (shotInFlight) {
            report("Still saving previous photo")
            return
        }
        shotInFlight = true
        try {
            val request = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyCommon(resolveAfMode(), stillCapture = true)
            }.build()
            s.capture(request, rawCallback, cameraHandler)
            report("Capturing RAW…")
        } catch (e: CameraAccessException) {
            shotInFlight = false
            report("RAW capture failed: error ${e.reason}")
        } catch (e: IllegalStateException) {
            shotInFlight = false
            report("Session closed")
        }
    }

    private fun triggerJpegCapture(targetMode: PhotoMode) {
        val cam = device
        val s = session
        val reader = jpegReader
        if (cam == null || s == null || reader == null) {
            report("JPEG surface not ready")
            return
        }
        if (shotInFlight) {
            report("Still saving previous photo")
            return
        }
        shotInFlight = true
        try {
            val request = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyCommon(resolveAfMode(), stillCapture = true)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
            }.build()
            s.capture(request, jpegCallback, cameraHandler)
            report("Capturing ${targetMode.label}…")
        } catch (e: CameraAccessException) {
            shotInFlight = false
            report("Capture failed: error ${e.reason}")
        } catch (e: IllegalStateException) {
            shotInFlight = false
            report("Session closed")
        }
    }

    fun close() {
        cameraHandler.post { closeInternal() }
    }

    fun release() {
        cameraHandler.post {
            closeInternal()
            cameraThread.quitSafely()
        }
        ioExecutor.shutdown()
    }

    private fun closeInternal() {
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { rawReader?.close() }
        rawReader = null
        runCatching { jpegReader?.close() }
        jpegReader = null
        previewSurface?.release()
        previewSurface = null
        synchronized(pairLock) {
            pendingImage?.close()
            pendingImage = null
            pendingResult = null
        }
        shotInFlight = false
    }

    private fun CaptureRequest.Builder.applyCommon(afMode: Int, stillCapture: Boolean = false) {
        val isNight = photoMode == PhotoMode.NIGHT

        when (flashMode) {
            FlashCycleMode.AUTO -> {
                set(
                    CaptureRequest.CONTROL_AE_MODE,
                    if (stillCapture) CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH else CaptureRequest.CONTROL_AE_MODE_ON
                )
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            FlashCycleMode.ON -> {
                set(
                    CaptureRequest.CONTROL_AE_MODE,
                    if (stillCapture) CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH else CaptureRequest.CONTROL_AE_MODE_ON
                )
                set(
                    CaptureRequest.FLASH_MODE,
                    if (stillCapture) CaptureRequest.FLASH_MODE_SINGLE else CaptureRequest.FLASH_MODE_TORCH
                )
            }
            FlashCycleMode.OFF -> {
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
        }

        // Apply ISO & shutter speed caps unless Night mode is selected
        if (!isNight && isoRange != null && exposureTimeRangeNs != null) {
            val maxNormalIso = 800
            val minNormalShutterNs = 8_000_000L // 1/125s cap to limit motion blur outside Night mode
            val clampedIso = (lastIso ?: 200).coerceIn(isoRange.lower, minOf(isoRange.upper, maxNormalIso))
            val clampedExposureNs = minNormalShutterNs.coerceIn(exposureTimeRangeNs.lower, exposureTimeRangeNs.upper)
            if (!stillCapture) {
                set(CaptureRequest.SENSOR_SENSITIVITY, clampedIso)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExposureNs)
            }
        }

        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex)
        set(CaptureRequest.CONTROL_AE_LOCK, aeLocked)
        set(CaptureRequest.CONTROL_AF_MODE, afMode)
        if (afMode == CaptureRequest.CONTROL_AF_MODE_OFF) {
            manualFocus?.let { set(CaptureRequest.LENS_FOCUS_DISTANCE, it) }
        }
        afRegion?.let { set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)) }
        aeRegion?.let { set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it)) }
        val arr = activeArray
        if (arr != null && zoomRatio > 1f) {
            val cropW = (arr.width() / zoomRatio).toInt()
            val cropH = (arr.height() / zoomRatio).toInt()
            val cx = arr.centerX()
            val cy = arr.centerY()
            set(
                CaptureRequest.SCALER_CROP_REGION,
                Rect(cx - cropW / 2, cy - cropH / 2, cx + cropW / 2, cy + cropH / 2)
            )
        }
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            s: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
            val reportedEv = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: evIndex
            val lensFocus = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            if (autoFocusEnabled && lensFocus != null) {
                mainHandler.post { onLiveTelemetry(reportedEv, lensFocus) }
            }
        }
    }

    private fun pushRepeating() {
        val cam = device ?: return
        val s = session ?: return
        val surface = previewSurface ?: return
        try {
            val request = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applyCommon(resolveAfMode(), stillCapture = false)
            }.build()
            s.setRepeatingRequest(request, previewCallback, cameraHandler)
        } catch (e: CameraAccessException) {
            report("Preview update failed: error ${e.reason}")
        } catch (_: IllegalStateException) {
        }
    }

    private fun focusAt(u: Float, v: Float) {
        val arr = activeArray ?: return
        val half = arr.width() / 32
        val cx = arr.left + (u * arr.width()).toInt()
        val cy = arr.top + (v * arr.height()).toInt()
        val left = (cx - half).coerceIn(arr.left, arr.right - 2 * half)
        val top = (cy - half).coerceIn(arr.top, arr.bottom - 2 * half)
        val region = MeteringRectangle(left, top, 2 * half, 2 * half, MeteringRectangle.METERING_WEIGHT_MAX)
        afRegion = region
        aeRegion = region

        val cam = device ?: return
        val s = session ?: return
        val surface = previewSurface ?: return
        try {
            val trigger = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applyCommon(
                    if (autoFocusEnabled) CaptureRequest.CONTROL_AF_MODE_AUTO else CaptureRequest.CONTROL_AF_MODE_OFF,
                    stillCapture = false
                )
                if (autoFocusEnabled) {
                    set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                }
            }.build()
            s.capture(trigger, previewCallback, cameraHandler)
            cameraHandler.postDelayed({ pushRepeating() }, 600)
            report("Focus & AE updated")
        } catch (e: CameraAccessException) {
            report("Focus failed: error ${e.reason}")
        } catch (_: IllegalStateException) {
        }
    }

    private val deviceCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            device = camera
            createSession(camera)
        }

        override fun onDisconnected(camera: CameraDevice) {
            closeInternal()
            report("Camera disconnected")
        }

        override fun onError(camera: CameraDevice, error: Int) {
            closeInternal()
            report("Camera error $error")
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(camera: CameraDevice) {
        val surface = previewSurface
        val rSize = rawSize
        if (surface == null || rSize == null) {
            report("Missing preview surface or RAW size")
            return
        }
        val rReader = ImageReader.newInstance(rSize.width, rSize.height, ImageFormat.RAW_SENSOR, 2).apply {
            setOnImageAvailableListener(rawImageListener, cameraHandler)
        }
        rawReader = rReader

        val outputs = mutableListOf<Surface>(surface, rReader.surface)
        val jSize = when (photoMode) {
            PhotoMode.MP_12 -> size12MpJpeg ?: bestJpegSize
            else -> bestJpegSize
        }
        if (jSize != null) {
            val jReader = ImageReader.newInstance(jSize.width, jSize.height, ImageFormat.JPEG, 1).apply {
                setOnImageAvailableListener(jpegImageListener, cameraHandler)
            }
            jpegReader = jReader
            outputs.add(jReader.surface)
        }

        camera.createCaptureSession(outputs, sessionCallback, cameraHandler)
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(newSession: CameraCaptureSession) {
            if (device == null) {
                runCatching { newSession.close() }
                return
            }
            session = newSession
            pushRepeating()
            report("Ready · ${photoMode.label}")
        }

        override fun onConfigureFailed(newSession: CameraCaptureSession) {
            report("Session configuration failed")
        }
    }

    private val rawImageListener = ImageReader.OnImageAvailableListener { reader ->
        val image = reader.acquireNextImage() ?: return@OnImageAvailableListener
        offer(image = image, result = null)
    }

    private val jpegImageListener = ImageReader.OnImageAvailableListener { reader ->
        val image = reader.acquireNextImage() ?: return@OnImageAvailableListener
        val activeMode = photoMode
        val activeHdr = hdrMode
        val activeAi = aiMode
        val activeIso = lastIso
        try {
            ioExecutor.execute { saveJpeg(image, activeMode, activeHdr, activeAi, activeIso) }
        } catch (_: RejectedExecutionException) {
            image.close()
            shotInFlight = false
        }
    }

    private val rawCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            s: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            offer(image = null, result = result)
        }

        override fun onCaptureFailed(
            s: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure
        ) {
            synchronized(pairLock) {
                pendingImage?.close()
                pendingImage = null
                pendingResult = null
            }
            shotInFlight = false
            report("RAW capture failed")
        }
    }

    private val jpegCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureFailed(
            s: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure
        ) {
            shotInFlight = false
            report("Photo capture failed")
        }
    }

    private fun offer(image: Image?, result: TotalCaptureResult?) {
        var ready: Pair<Image, TotalCaptureResult>? = null
        synchronized(pairLock) {
            if (image != null) {
                pendingImage?.close()
                pendingImage = image
            }
            if (result != null) pendingResult = result
            val img = pendingImage
            val res = pendingResult
            if (img != null && res != null) {
                pendingImage = null
                pendingResult = null
                ready = img to res
            }
        }
        val pair = ready ?: return
        try {
            ioExecutor.execute { saveDng(pair.first, pair.second) }
        } catch (_: RejectedExecutionException) {
            pair.first.close()
            shotInFlight = false
        }
    }

    private fun saveDng(image: Image, result: TotalCaptureResult) {
        try {
            val chars = backChars ?: run {
                report("No camera characteristics")
                return
            }
            val fileName = "LUMEN_${timestamp()}.dng"
            openOutput(fileName, "image/x-adobe-dng", SaveSubfolder.DCIM_DNGS).use { out ->
                DngCreator(chars, result).use { dng ->
                    dng.setOrientation(exifOrientation())
                    dng.writeImage(out, image)
                }
            }
            report("Saved dcim/lumenpro/$fileName")
        } catch (e: Exception) {
            report("DNG save failed: ${e.message}")
        } finally {
            image.close()
            shotInFlight = false
        }
    }

    private fun saveJpeg(
        image: Image,
        mode: PhotoMode,
        hdr: HdrCycleMode,
        ai: AiCycleMode,
        isoValue: Int?
    ) {
        try {
            val buffer = image.planes[0].buffer
            val rawBytes = ByteArray(buffer.remaining())
            buffer.get(rawBytes)

            val finalBytes = ImageProcessor.processJpeg(
                jpegBytes = rawBytes,
                mode = mode,
                hdrMode = hdr,
                aiMode = ai,
                isoValue = isoValue
            )

            val fileName = "LUMEN_${mode.label}_${timestamp()}.jpg"
            openOutput(fileName, "image/jpeg", SaveSubfolder.DCIM_PHOTOS).use { out ->
                out.write(finalBytes)
            }
            report("Saved dcim/lumenpro/$fileName")
        } catch (e: Exception) {
            report("Photo save failed: ${e.message}")
        } finally {
            image.close()
            shotInFlight = false
        }
    }

    private fun openOutput(fileName: String, mimeType: String, folder: SaveSubfolder): OutputStream {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, folder.relPath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            val stream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("MediaStore stream failed")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return stream
        }
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
        val dir = File(base, folder.fallbackSub).apply { mkdirs() }
        return FileOutputStream(File(dir, fileName))
    }

    private fun exifOrientation(): Int = when (sensorOrientation) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun jpegOrientation(): Int = sensorOrientation % 360

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    private fun findBackCameraId(): String? = manager.cameraIdList.firstOrNull { id ->
        manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
    }

    private fun report(message: String) {
        mainHandler.post { onStatus(message) }
    }
}