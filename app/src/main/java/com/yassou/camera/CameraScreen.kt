package com.yassou.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

private val XiaomiGold = Color(0xFFFFB800)
private val PanelBg = Color(0xE6121212)
private val PillBg = Color(0x66222222)

@Composable
fun CameraScreen(
    controller: CaptureController,
    status: String,
    liveEvIndex: Int,
    liveFocusDiopters: Float?
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted = it }

    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(Manifest.permission.CAMERA)
    }

    var menuOpen by remember { mutableStateOf(false) }
    var proPanelOpen by remember { mutableStateOf(false) }

    var selectedMode by remember { mutableStateOf(PhotoMode.MP_12) }
    var selectedRatio by remember { mutableStateOf(AspectRatioMode.RATIO_3_4) }
    var selectedZoom by remember { mutableStateOf(1f) }
    var showGrid by remember { mutableStateOf(true) }

    var flashMode by remember { mutableStateOf(FlashCycleMode.AUTO) }
    var hdrMode by remember { mutableStateOf(HdrCycleMode.AUTO) }
    var aiMode by remember { mutableStateOf(AiCycleMode.OFF) }

    val evStep = controller.evStep
    val evRange = controller.evRange
    val maxFocus = controller.minFocusDiopters

    var evValue by remember { mutableStateOf(0f) }
    var focusValue by remember { mutableStateOf(0f) }
    var afEnabled by remember { mutableStateOf(true) }
    var aeLocked by remember { mutableStateOf(false) }

    LaunchedEffect(liveEvIndex, evStep) {
        if (!aeLocked && evStep > 0f) {
            evValue = liveEvIndex * evStep
        }
    }
    LaunchedEffect(liveFocusDiopters, afEnabled) {
        if (afEnabled && liveFocusDiopters != null && maxFocus > 0f) {
            focusValue = liveFocusDiopters.coerceIn(0f, maxFocus)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Always-visible Top Bar (stays visible in 3:4, 9:16, 1:1, and Cinema)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(Color.Black)
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = when (flashMode) {
                    FlashCycleMode.AUTO -> "⚡A"
                    FlashCycleMode.ON -> "⚡ON"
                    FlashCycleMode.OFF -> "⚡OFF"
                },
                color = if (flashMode == FlashCycleMode.ON) XiaomiGold else Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.clickable {
                    val next = flashMode.next()
                    flashMode = next
                    controller.setFlashMode(next)
                }
            )

            Text(
                text = when (hdrMode) {
                    HdrCycleMode.AUTO -> "HDR A"
                    HdrCycleMode.ON -> "HDR ON"
                    HdrCycleMode.OFF -> "HDR OFF"
                },
                color = if (hdrMode == HdrCycleMode.ON) XiaomiGold else Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.clickable {
                    val next = hdrMode.next()
                    hdrMode = next
                    controller.setHdrMode(next)
                }
            )

            Text(
                text = if (aiMode == AiCycleMode.ON) "AI ON" else "AI",
                color = if (aiMode == AiCycleMode.ON) XiaomiGold else Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.clickable {
                    val next = aiMode.next()
                    aiMode = next
                    controller.setAiMode(next)
                }
            )

            Text(
                text = "≡",
                color = if (menuOpen) XiaomiGold else Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { menuOpen = !menuOpen }
            )
        }

        // Main stage: Preview + overlays + bottom dock
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (granted) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(selectedRatio.ratioFloat)
                            .clip(RoundedCornerShape(4.dp))
                            .pointerInput(controller, menuOpen, proPanelOpen) {
                                detectTapGestures { offset ->
                                    if (menuOpen) {
                                        menuOpen = false
                                    } else if (proPanelOpen) {
                                        proPanelOpen = false
                                    } else {
                                        controller.tapAt(offset.x, offset.y)
                                    }
                                }
                            }
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    surfaceTextureListener = previewListener(this, controller)
                                }
                            }
                        )
                        if (showGrid) {
                            RuleOfThirdsGrid()
                        }

                        // Zoom pills live inside the preview frame
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(1f to "1X", 2f to "2X").forEach { (z, label) ->
                                val active = selectedZoom == z
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(if (active) XiaomiGold else PillBg)
                                        .clickable {
                                            selectedZoom = z
                                            controller.setZoom(z)
                                        }
                                ) {
                                    Text(
                                        text = label,
                                        color = if (active) Color.Black else Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "Camera permission is required",
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            // Top Dropdown Menu
            if (menuOpen) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(PanelBg)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (selectedRatio == AspectRatioMode.RATIO_3_4) {
                        Text("PHOTO MODES (3:4)", color = Color.LightGray, fontSize = 11.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PhotoMode.entries.forEach { mode ->
                                SelectorPill(
                                    text = mode.label,
                                    active = selectedMode == mode,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        selectedMode = mode
                                        controller.setPhotoMode(mode)
                                        menuOpen = false
                                    }
                                )
                            }
                        }
                    }

                    Text("ASPECT RATIO & GRID", color = Color.LightGray, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AspectRatioMode.entries.forEach { ratio ->
                            SelectorPill(
                                text = ratio.label,
                                active = selectedRatio == ratio,
                                modifier = Modifier.weight(1f),
                                onClick = { selectedRatio = ratio }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SelectorPill(
                            text = if (showGrid) "Grid ON" else "Grid OFF",
                            active = showGrid,
                            modifier = Modifier.weight(1f),
                            onClick = { showGrid = !showGrid }
                        )
                    }
                }
            }

            // Bottom Dock: PRO panel toggle + collapsible AE/AF/sliders + Shutter
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xE6000000))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(text = status, color = Color.White, fontSize = 12.sp)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (proPanelOpen) XiaomiGold else PillBg)
                        .clickable { proPanelOpen = !proPanelOpen }
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (proPanelOpen) "PRO ✕" else "PRO ⋯",
                        color = if (proPanelOpen) Color.Black else XiaomiGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                AnimatedVisibility(visible = proPanelOpen && granted) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = {
                                    afEnabled = !afEnabled
                                    controller.setAutoFocusEnabled(afEnabled, focusValue)
                                },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (afEnabled) XiaomiGold else Color.Transparent,
                                    contentColor = if (afEnabled) Color.Black else Color.White
                                )
                            ) {
                                Text(
                                    if (afEnabled) "AF ON" else "AF OFF",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    aeLocked = !aeLocked
                                    controller.setAeLock(aeLocked)
                                },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (aeLocked) XiaomiGold else Color.Transparent,
                                    contentColor = if (aeLocked) Color.Black else Color.White
                                )
                            ) {
                                Text(
                                    if (aeLocked) "AE Lock" else "AE Auto",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        if (evRange != null && evStep > 0f) {
                            val lower = evRange.lower * evStep
                            val upper = evRange.upper * evStep
                            Text(
                                text = "EV ${"%+.1f".format(evValue)}",
                                color = Color.White,
                                fontSize = 11.sp
                            )
                            Slider(
                                value = evValue.coerceIn(lower, upper),
                                onValueChange = { value ->
                                    evValue = value
                                    controller.setExposureIndex((value / evStep).roundToInt())
                                },
                                valueRange = lower..upper,
                                steps = (evRange.upper - evRange.lower - 1).coerceAtLeast(0),
                                modifier = Modifier.height(26.dp)
                            )
                        }

                        if (maxFocus > 0f) {
                            Text(
                                text = if (afEnabled) {
                                    "Focus %.2f D (AF)".format(focusValue)
                                } else {
                                    "Focus %.2f D (Manual)".format(focusValue)
                                },
                                color = Color.White,
                                fontSize = 11.sp
                            )
                            Slider(
                                value = focusValue.coerceIn(0f, maxFocus),
                                onValueChange = { value ->
                                    focusValue = value
                                    afEnabled = false
                                    controller.setManualFocus(value)
                                },
                                valueRange = 0f..maxFocus,
                                modifier = Modifier.height(26.dp)
                            )
                        }
                    }
                }

                if (granted) {
                    Button(
                        onClick = { controller.captureCurrentMode() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = XiaomiGold,
                            contentColor = Color.Black
                        )
                    ) {
                        Text("Capture (${selectedMode.label})", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectorPill(
    text: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(
                when {
                    !enabled -> Color(0x33222222)
                    active -> XiaomiGold
                    else -> PillBg
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp)
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> Color.Gray
                active -> Color.Black
                else -> Color.White
            },
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun RuleOfThirdsGrid() {
    androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
        val lineColor = Color.White.copy(alpha = 0.35f)
        val strokeWidth = 1.dp.toPx()

        val thirdW = size.width / 3f
        val thirdH = size.height / 3f

        // Two vertical lines
        drawLine(
            color = lineColor,
            start = androidx.compose.ui.geometry.Offset(thirdW, 0f),
            end = androidx.compose.ui.geometry.Offset(thirdW, size.height),
            strokeWidth = strokeWidth
        )
        drawLine(
            color = lineColor,
            start = androidx.compose.ui.geometry.Offset(thirdW * 2f, 0f),
            end = androidx.compose.ui.geometry.Offset(thirdW * 2f, size.height),
            strokeWidth = strokeWidth
        )

        // Two horizontal lines
        drawLine(
            color = lineColor,
            start = androidx.compose.ui.geometry.Offset(0f, thirdH),
            end = androidx.compose.ui.geometry.Offset(size.width, thirdH),
            strokeWidth = strokeWidth
        )
        drawLine(
            color = lineColor,
            start = androidx.compose.ui.geometry.Offset(0f, thirdH * 2f),
            end = androidx.compose.ui.geometry.Offset(size.width, thirdH * 2f),
            strokeWidth = strokeWidth
        )
    }
}

private fun previewListener(view: TextureView, controller: CaptureController) =
    object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
            controller.updateViewSize(width, height)
            controller.open(texture)
        }

        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
            controller.updateViewSize(width, height)
        }

        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            controller.close()
            return true
        }

        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
    }
