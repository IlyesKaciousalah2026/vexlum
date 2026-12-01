package com.yassou.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object ImageProcessor {

    fun processJpeg(
        jpegBytes: ByteArray,
        mode: PhotoMode,
        hdrMode: HdrCycleMode,
        aiMode: AiCycleMode,
        isoValue: Int?
    ): ByteArray {
        val exifAngle = readExifRotationDegrees(jpegBytes)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return jpegBytes

        // Keep working long side <= 2048px so memory stays low without heavy downsampling
        val maxDim = max(rawW, rawH)
        var sampleSize = 1
        while (maxDim / sampleSize > 2048) {
            sampleSize *= 2
        }

        // For 48MP / RAW-adjacent high-res mode when HDR & AI are OFF, avoid re-encoding loss
        if (mode == PhotoMode.MP_48 && hdrMode == HdrCycleMode.OFF && aiMode == AiCycleMode.OFF && exifAngle == 0) {
            return jpegBytes
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val sampled = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, decodeOpts)
            ?: return jpegBytes

        val upright = if (exifAngle != 0) {
            val m = Matrix().apply { postRotate(exifAngle.toFloat()) }
            val rot = Bitmap.createBitmap(sampled, 0, 0, sampled.width, sampled.height, m, true)
            if (rot !== sampled) sampled.recycle()
            rot
        } else {
            sampled
        }

        val shadowLift = when (hdrMode) {
            HdrCycleMode.ON -> 0.14f
            HdrCycleMode.AUTO -> 0.06f
            HdrCycleMode.OFF -> 0f
        }
        val softHighlights = hdrMode != HdrCycleMode.OFF
        val sharpenStrength = when {
            aiMode == AiCycleMode.ON -> 0.55f
            hdrMode == HdrCycleMode.OFF -> 0.25f
            else -> 0.38f
        }
        val clarityStrength = when {
            aiMode == AiCycleMode.ON -> 0.25f
            hdrMode == HdrCycleMode.ON -> 0.18f
            else -> 0.10f
        }

        val resultBitmap = applyCrispTone(
            src = upright,
            shadowLift = shadowLift,
            softHighlights = softHighlights,
            sharpenStrength = sharpenStrength,
            clarityStrength = clarityStrength
        )
        if (resultBitmap !== upright) upright.recycle()

        val out = ByteArrayOutputStream()
        resultBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
        resultBitmap.recycle()
        return out.toByteArray()
    }

    private fun readExifRotationDegrees(jpegBytes: ByteArray): Int {
        return try {
            val exif = ExifInterface(ByteArrayInputStream(jpegBytes))
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) {
            0
        }
    }

    private fun applyCrispTone(
        src: Bitmap,
        shadowLift: Float,
        softHighlights: Boolean,
        sharpenStrength: Float,
        clarityStrength: Float
    ): Bitmap {
        val w = src.width
        val h = src.height
        val count = w * h
        val pixels = IntArray(count)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val yArr = FloatArray(count)
        for (i in 0 until count) {
            val c = pixels[i]
            val r = Color.red(c) / 255f
            val g = Color.green(c) / 255f
            val b = Color.blue(c) / 255f
            yArr[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        // 1px tight neighborhood for crisp edge detail
        val tightBlur = FloatArray(count)
        for (y in 0 until h) {
            val y0 = max(0, y - 1)
            val y1 = min(h - 1, y + 1)
            val row = y * w
            for (x in 0 until w) {
                val x0 = max(0, x - 1)
                val x1 = min(w - 1, x + 1)
                var sum = 0f
                var n = 0
                for (ny in y0..y1) {
                    val nRow = ny * w
                    for (nx in x0..x1) {
                        sum += yArr[nRow + nx]
                        n++
                    }
                }
                tightBlur[row + x] = sum / n
            }
        }

        // 3px horizontal + vertical pass for midtone clarity
        val hMid = FloatArray(count)
        val rMid = 3
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val x0 = max(0, x - rMid)
                val x1 = min(w - 1, x + rMid)
                var sum = 0f
                var n = 0
                for (nx in x0..x1) {
                    sum += yArr[row + nx]
                    n++
                }
                hMid[row + x] = sum / n
            }
        }

        val midBlur = FloatArray(count)
        for (y in 0 until h) {
            val y0 = max(0, y - rMid)
            val y1 = min(h - 1, y + rMid)
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                var n = 0
                for (ny in y0..y1) {
                    sum += hMid[ny * w + x]
                    n++
                }
                midBlur[row + x] = sum / n
            }
        }

        for (i in 0 until count) {
            val c = pixels[i]
            val r0 = Color.red(c) / 255f
            val g0 = Color.green(c) / 255f
            val b0 = Color.blue(c) / 255f

            val yVal = yArr[i]
            val edgeDelta = (yVal - tightBlur[i]) * sharpenStrength
            val clarityDelta = (yVal - midBlur[i]) * clarityStrength * (4f * yVal * (1f - yVal))
            val liftDelta = if (shadowLift > 0f) shadowLift * (1f - yVal).pow(1.6f) else 0f

            val totalDelta = edgeDelta + clarityDelta + liftDelta
            var r = r0 + totalDelta
            var g = g0 + totalDelta
            var b = b0 + totalDelta

            if (softHighlights) {
                r = rollOffHighlight(r)
                g = rollOffHighlight(g)
                b = rollOffHighlight(b)
            }

            pixels[i] = Color.rgb(
                (r.coerceIn(0f, 1f) * 255f).roundToInt(),
                (g.coerceIn(0f, 1f) * 255f).roundToInt(),
                (b.coerceIn(0f, 1f) * 255f).roundToInt()
            )
        }

        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun rollOffHighlight(v: Float): Float {
        if (v <= 0.80f) return v
        val over = v - 0.80f
        return 0.80f + over / (1f + over * 1.5f)
    }
}