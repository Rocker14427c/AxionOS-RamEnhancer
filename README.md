# AxionOS RamEnhancer

An LSPosed module that displays **per-app RAM consumption** directly on each card in the Recents/Overview screen.

Built for **AxionOS** and other AOSP-based custom ROMs using **Pulse Launcher** (AOSP Launcher3 fork).

## Features

- Per-app RAM (PSS) shown as a badge on each recents card
- Color-coded: green (light) -> yellow -> orange -> red (heavy)
- Configurable badge position (5 options)
- Adjustable text size and background opacity
- Toggle on/off from settings
- Minimal performance impact
- Works on Android 12+ (API 31+)

## Requirements

- Rooted Android device
- LSPosed (Zygisk) or EdXposed
- Android 12+ (API 31+)
- AOSP-based ROM (AxionOS, LineageOS, PixelOS, etc.)

## Installation

1. Install the APK
2. Open **LSPosed Manager** -> **Modules**
3. Enable **RAM Recents**
4. Set scope to **com.android.launcher3**
5. Reboot
6. Open Recents to see per-app RAM badges

## How It Works

On Android 12+, the Recents screen (RecentsView, TaskView) runs inside the **Launcher process**, not SystemUI. This module hooks into the launcher to:

1. Intercept `TaskView.bind()` to detect each app card
2. Extract the package name from the Task object
3. Query `ActivityManager.getProcessMemoryInfo()` for real-time PSS RAM
4. Overlay a color-coded badge on each card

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
