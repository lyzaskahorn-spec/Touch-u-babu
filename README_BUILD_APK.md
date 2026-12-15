# TouchLoop Macro — Android Build & APK Instructions

## Project Summary
Native Kotlin Android application (`minSdk = 29` / Android 10, `targetSdk = 35` / Android 15) implementing touch macro recording and infinite gesture replay using official Android Accessibility APIs (`AccessibilityService.dispatchGesture`), `WindowManager` overlays, and a `specialUse` Foreground Service.

No root access, hidden APIs, or `MediaProjection` screen-capture permissions are required.

---

## Build an Installable APK in Android Studio

1. Open **Android Studio** (Ladybug 2024.2+ recommended) with **JDK 17**.
2. Click **Open** and select this `android-project` folder.
3. Let Gradle sync (`gradle-8.9`, AGP `8.7.3`, Kotlin `2.0.21`).
4. Build a debug APK:
   - Menu: **Build → Build Bundle(s) / APK(s) → Build APK(s)**
   - Output path: `app/build/outputs/apk/debug/app-debug.apk`
5. Or build from terminal:
   ```bash
   # Linux / macOS (after generating gradle wrapper or using installed gradle)
   gradle assembleDebug

   # Install directly to connected Android 10+ phone via USB debugging
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## Option B: Build APK Without Installing Android Studio (GitHub Actions)

This project includes `.github/workflows/build-apk.yml`.
1. Upload the extracted `TouchLoopMacro` folder to a GitHub repository.
2. Open the **Actions** tab → **Build Android APK** → **Run workflow**.
3. Download the compiled `TouchLoopMacro-debug-apk` artifact containing `app-debug.apk` and install it on your Android 10+ phone.

---

## How to Use on Your Android 10+ Device

1. Open **TouchLoop Macro**.
2. Tap **Enable** next to **Accessibility Gesture Engine** and turn on **TouchLoop Macro Touch Engine** in Android Accessibility Settings.
3. Grant **Display Over Other Apps** and **Engine Notification** (Android 13+).
4. Tap **Launch Floating Control Panel**, then switch to your game.
5. Drag the panel anywhere by its header bar, tap **Start Rec** to record taps, long presses, swipes, drags, or multi-touch gestures, then tap **Stop Rec**.
6. Configure **Loop: ON/OFF**, **Speed (0.5x / 1x / 2x)**, and **Delay (0s / 3s / 5s / 10s)**, then tap **Play**.
7. Tap **Save** to store named macros and **Load** to switch between saved gameplay macros anytime.

---

## Non-Root Android Platform Limitations (Important)

1. **Capture-and-Forward Recording Latency**: Because Android blocks background apps from silently sniffing touches sent to other apps (anti-tapjacking), recording places a transparent `TYPE_ACCESSIBILITY_OVERLAY` over the screen. When each finger lifts (`ACTION_UP`), the overlay briefly drops touchability and dispatches the recorded `GestureDescription` to the game underneath. Fast taps and swipes forward smoothly, while continuous real-time joystick steering feels a 1-gesture handoff delay during recording (during **Replay**, gestures run directly in the game with full timing accuracy).
2. **Multi-Touch & Stroke Caps**: `GestureDescription.Builder` enforces `GestureDescription.getMaxStrokeCount()` (typically 10 fingers) and `GestureDescription.getMaxGestureDuration()` (typically 60,000 ms per single continuous hold/gesture).
3. **Protected Windows**: Apps or games setting `FLAG_SECURE` or Android 12+ `setHideOverlayWindows(true)` may block third-party overlays while that specific screen is active.
