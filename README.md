# AxionOS RamEnhancer

An LSPosed module that displays **per-app RAM consumption** directly on each card in the Recents/Overview screen.

Built for **AxionOS** and other AOSP-based custom ROMs using **Pulse Launcher** (AOSP Launcher3 fork).

## Features

- **Per-App RAM (PSS)** shown as a sleek badge on each recents card
- **Color-Coded**: green (light) -> lime -> yellow -> orange -> red (heavy)
- **High-Performance**: Non-blocking background memory fetching with in-memory caching for silky smooth 120Hz recents scrolling
- **Instant Launcher Restart**: Quick-action restart icon in the top corner to apply changes immediately
- **Hide from Launcher**: Option to hide the app icon from home screens and app drawers (accessible via LSPosed Manager)
- **Customizable**:
  - Badge position (5 options: Bottom End, Bottom Start, Top End, Top Start, Center)
  - Adjustable text size and background opacity
  - Toggle color-coded text or solid white
- **Works on Android 12+ (API 31+)**

## Requirements

- Rooted Android device (Magisk / KernelSU / APatch)
- LSPosed (Zygisk) or EdXposed
- Android 12+ (API 31+)
- AOSP-based ROM (AxionOS, LineageOS, PixelOS, etc.)

## Installation

1. Install the APK
2. Open **LSPosed Manager** -> **Modules**
3. Enable **RAM Recents**
4. Set scope to **com.android.launcher3** (or your launcher)
5. Reboot (or click the restart icon in the app)
6. Open Recents to see per-app RAM badges 🎉

## How It Works

On Android 12+, the Recents screen (RecentsView, TaskView) runs inside the **Launcher process**, not SystemUI. This module hooks into the launcher to:

1. Intercept `TaskView.bind()` and `RecentsView` layout events to detect each app card
2. Extract the package name from the Task object with 5 fallback reflection strategies
3. Query `ActivityManager.getProcessMemoryInfo()` in a background worker for real-time PSS RAM
4. Overlay a color-coded badge on each card without causing UI frame drops

## Build

### Android Studio
Open the project folder and build normally.

### Manual (command line)
```bash
# Requires Android SDK (build-tools 34, platforms android-34) and JDK 17
./gradlew assembleDebug
```

## License

Open source. Do whatever you want with it.
