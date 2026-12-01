#include <jni.h>

#include "camera_probe.h"

extern "C" JNIEXPORT jstring JNICALL
Java_com_yassou_camera_NativeCore_runCameraProbe(JNIEnv* env, jobject /*thiz*/) {
    const std::string report = probe::run_camera_probe();
    return env->NewStringUTF(report.c_str());
}