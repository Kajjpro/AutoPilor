#!/usr/bin/env bash
# Builds a debug APK on macOS or Linux, fetching the Android SDK into this project if you do not have one.
set -euo pipefail
cd "$(dirname "$0")/.."

find_java() {
  for d in "${JAVA_HOME:-}" \
    "/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
    "$HOME"/android-tools/jdk-17*/Contents/Home "$HOME"/android-tools/jdk-17* \
    "$(/usr/libexec/java_home -v 17+ 2>/dev/null || true)"; do
    [ -n "$d" ] && [ -x "$d/bin/javac" ] || continue
    v=$("$d/bin/javac" -version 2>&1 | sed -E 's/javac ([0-9]+).*/\1/')
    if [ "$v" -ge 17 ] && [ "$v" -le 23 ]; then echo "$d"; return; fi
  done
}
JAVA_HOME="$(find_java)"
[ -n "$JAVA_HOME" ] || { echo "JDK 17 to 23 is needed. Get one from https://adoptium.net and run this again."; exit 1; }
export JAVA_HOME
echo "Using Java at $JAVA_HOME"

if [ -z "${ANDROID_HOME:-}" ]; then
  for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$PWD/.android-sdk"; do
    if [ -d "$d" ]; then ANDROID_HOME="$d"; break; fi
  done
fi
export ANDROID_HOME="${ANDROID_HOME:-$PWD/.android-sdk}"

if [ ! -d "$ANDROID_HOME/platforms/android-35" ]; then
  tools="$ANDROID_HOME/cmdline-tools/latest"
  if [ ! -x "$tools/bin/sdkmanager" ]; then
    case "$(uname -s)" in Darwin) os=mac ;; *) os=linux ;; esac
    tmp="$(mktemp -d)"
    echo "Downloading the Android command-line tools"
    curl -fL -o "$tmp/tools.zip" "https://dl.google.com/android/repository/commandlinetools-${os}-11076708_latest.zip"
    unzip -q "$tmp/tools.zip" -d "$tmp"
    mkdir -p "$ANDROID_HOME/cmdline-tools"
    mv "$tmp/cmdline-tools" "$tools"
  fi
  echo "Google will ask you to accept the Android SDK licenses."
  "$tools/bin/sdkmanager" --sdk_root="$ANDROID_HOME" "platform-tools" "platforms;android-35" "build-tools;35.0.0"
fi

./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
echo
echo "Done. Install this one on any phone:"
ls "$PWD"/app/build/outputs/apk/debug/app-universal-debug.apk
echo "With USB debugging on:  $ANDROID_HOME/platform-tools/adb install -r app/build/outputs/apk/debug/app-universal-debug.apk"
