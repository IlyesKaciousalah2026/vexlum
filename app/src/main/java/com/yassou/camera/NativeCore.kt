package com.yassou.camera

object NativeCore {
    init {
        System.loadLibrary("poco_camera")
    }

    external fun runCameraProbe(): String
}