# AutoPilot

Android app that recognizes what is on the screen and runs repetitive workflows for you. Kotlin, Jetpack Compose, Material 3, OpenCV. Android 8.0 or newer.

## Build the APK

**One command (macOS or Linux, JDK 17 to 23):**

```
./scripts/build-apk.sh
```

It finds or downloads the Android SDK (you accept Google's licenses when asked), runs the unit tests, and builds
`app/build/outputs/apk/debug/app-universal-debug.apk`.

**Android Studio:** open this folder, let it sync, then Build > Build App Bundle(s) / APK(s) > Build APK(s).

**GitHub Actions:** push to a repository. `.github/workflows/build.yml` builds the APK as a download and runs the device test on an emulator.

**Release build:** put these in `~/.gradle/gradle.properties`, then run `./gradlew :app:assembleRelease`.

```
AUTOPILOT_KEYSTORE=/path/to/release.jks
AUTOPILOT_KEYSTORE_PASSWORD=...
AUTOPILOT_KEY_ALIAS=...
AUTOPILOT_KEY_PASSWORD=...
```

## First run

1. Install the APK and open AutoPilot.
2. Allow accessibility access. On Android 13 or newer, if the switch is greyed out for an APK you installed yourself: App info > three-dot menu > Allow restricted settings, then try again.
3. Press Start with **Practice run** selected. It plays a built-in practice screen: starts a level, waits for loading, dismisses a pop-up, collects three coins, and checks the result.
4. To automate an app: Workflows > New workflow > choose the app > Add step > **Pick on screen**. Open the right screen, press Capture, and touch the element.

For something drawn in a game, choose **Image** and drag a box around it (two fingers zoom in). Everything it finds on that screen is numbered straight away. Choose **Same symbol, any box** when the symbol is the same but the shape or color behind it differs.

Run settings has **Wait before every step** for a fixed delay between all steps.

Stop a run with Volume down, the floating Stop button, the notification, or Stop in the app.

## How it works

Each step is observe, act, verify, continue.

| Concern | What happens |
|---|---|
| Finding things | Accessibility tree first, then OCR. Pictures are matched whole with OpenCV, or by the outline and colors of just their symbol |
| Moving elements | Must be in the same place twice in a row before a tap. With many matches, it stays with the one it saw first |
| Own controls | The floating strip moves aside when something is not found, in case it is covering it |
| Duplicate taps | Minimum interval per spot. Before a retry, AutoPilot first checks whether the earlier tap worked late |
| Low confidence | If the best match falls just short of the threshold, the run stops instead of guessing |
| Pop-ups | Interruption rules are checked before every action |
| Wrong app in front | Waits briefly, presses Back, then reopens the target app, up to a limit |
| Always stops for | Permission prompts, installs, Play Store purchases, the lock screen, password fields |
| Waits during | Phone calls, and while AutoPilot itself is open |

## Code

- `core/`: workflow model, engine, and element location. Plain Kotlin with no Android code, so it is tested without a device.
- `app/platform/`: accessibility service, screen capture, foreground services, floating controls.
- `app/vision/`: OpenCV matching and ML Kit text recognition.
- `app/run/`: connects the engine to the device; element picker.
- `app/ui/`: Compose screens.

Tests: `./gradlew :core:test :app:testDebugUnitTest`. On a connected device or emulator: `./gradlew :app:connectedDebugAndroidTest`.

## Limits

- OCR reads Latin letters only. Cyrillic and other scripts work through the accessibility tree, so they work in ordinary apps but not for text drawn inside games. Use image matching there.
- Apps that block screenshots appear black, so image matching and OCR cannot see them.
- Android asks for screen capture permission each time capture starts. Apps cannot skip that.
- The preview shows the automated app as last seen, because opening AutoPilot pauses the run.
- Google Play restricts apps that use accessibility for automation. Publishing there needs a declaration and may be refused; installing the APK directly does not.
- Many games and apps forbid automation and may suspend accounts. Check their rules first.
- The app has no internet permission. Workflows, images and logs stay on the device.
