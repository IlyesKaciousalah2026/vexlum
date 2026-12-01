package com.yassou.camera

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {

    private var status by mutableStateOf("Starting camera…")
    private var liveEvIndex by mutableStateOf(0)
    private var liveFocusDiopters by mutableStateOf<Float?>(null)
    private lateinit var camera: CaptureController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camera = CaptureController(
            context = this,
            onStatus = { message -> status = message },
            onLiveTelemetry = { ev, focus ->
                liveEvIndex = ev
                liveFocusDiopters = focus
            }
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CameraScreen(
                    controller = camera,
                    status = status,
                    liveEvIndex = liveEvIndex,
                    liveFocusDiopters = liveFocusDiopters
                )
            }
        }
    }

    override fun onDestroy() {
        camera.release()
        super.onDestroy()
    }
}