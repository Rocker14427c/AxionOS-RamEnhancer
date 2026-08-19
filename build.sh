#!/bin/bash
# Build script for RAM Recents module
# Requires: Android SDK, Java 17+

set -e

echo "╔══════════════════════════════════════════╗"
echo "║    RAM Recents — LSPosed Module Builder   ║"
echo "╚══════════════════════════════════════════╝"
echo ""

# Check for gradle wrapper
if [ -f "./gradlew" ]; then
    echo "→ Building with Gradle Wrapper..."
    chmod +x gradlew
    ./gradlew assembleDebug
elif command -v gradle &>/dev/null; then
    echo "→ Generating Gradle Wrapper..."
    gradle wrapper
    echo "→ Building..."
    ./gradlew assembleDebug
else
    echo "ERROR: No gradle found. Install Android Studio or the Gradle CLI."
    echo ""
    echo "Manual steps:"
    echo "  1. Install Android Studio: https://developer.android.com/studio"
    echo "  2. Open this project folder"
    echo "  3. Build → Build APK(s)"
    exit 1
fi

echo ""
echo "✅ Build complete!"
echo ""
APK="app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$APK" ]; then
    echo "📱 APK location: $APK"
    echo ""
    echo "Installation:"
    echo "  1. Transfer APK to your phone"
    echo "  2. Install the APK"
    echo "  3. Open LSPosed → Modules → Enable 'RAM Recents'"
    echo "  4. Set scope to: com.android.launcher3"
    echo "  5. Reboot"
    echo "  6. Open Recents and enjoy! 🎉"
else
    echo "⚠️  APK not found at expected path. Check build output above."
fi
