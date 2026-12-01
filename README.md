# Vexlum

Vexlum is an experimental Android camera app for the Poco F3, built with Camera2 and the NDK. It focuses on RAW capture, manual controls, and pro video formats.

**Status: early development (v0.2.0).** Expect rough edges and missing features.

## Features

Working now:
- Live preview in 4:3 and 3:4, rotated to match the screen
- RAW (DNG) capture from the main camera
- Tap to focus and meter
- Exposure compensation, manual focus, and AE lock
- Camera capability probe: lists sensor sizes, frame rates, and encoder limits

Planned:
- 12MP, 24MP, and 48MP photo modes (48MP depends on device support)
- Photo HDR from bracketed RAW frames
- Log video profiles
- Zoom and portrait mode
- Xiaomi-style interface

## Requirements

- Android 8.0 (API 26) or newer, 64-bit ARM (arm64-v8a)
- Tested on: Poco F3, Android 13
- Android Studio with NDK 26 or newer, CMake 3.22.1

## Building

1. Clone the repository and open it in Android Studio.
2. Let Gradle sync finish.
3. Run **Build → Rebuild Project**, then install on your phone.
4. Grant camera permission when prompted.

## Project layout

- `app/src/main/java/com/yassou/camera/`: Kotlin UI and camera control
- `app/src/main/cpp/`: native C++ code (camera probe, and future processing)

## Versioning

Version numbers follow [Semantic Versioning](https://semver.org). The current version is in `app/build.gradle.kts`.

## License

Not yet chosen. Until a license is added, all rights are reserved.