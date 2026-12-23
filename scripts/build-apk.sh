#!/usr/bin/env bash
# Builds flash-tv.apk on this computer: installs what it needs the first time (a JDK 17, Gradle, Android's
# command-line SDK tools, the Android 34 platform), then builds. Mac (with Homebrew) or Linux.
set -euo pipefail
cd "$(dirname "$0")/.."

say() { printf '\033[1m%s\033[0m\n' "$*"; }
trap 'echo "Stopped at line $LINENO: $BASH_COMMAND" >&2' ERR

if [[ "$(uname)" == "Darwin" ]]; then
  command -v brew >/dev/null || { echo "Install Homebrew first: https://brew.sh"; exit 1; }
  /usr/libexec/java_home -v 17 >/dev/null 2>&1 || { say "Installing a JDK 17"; brew install --cask temurin@17; }
  export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
  command -v gradle >/dev/null || { say "Installing Gradle"; brew install gradle; }
  [[ -d "$(brew --prefix)/share/android-commandlinetools" ]] || { say "Installing Android's command-line tools"; brew install --cask android-commandlinetools; }
  export ANDROID_HOME="${ANDROID_HOME:-$(brew --prefix)/share/android-commandlinetools}"
else
  command -v java >/dev/null || { echo "Install a JDK 17 first (sudo apt install openjdk-17-jdk)"; exit 1; }
  command -v gradle >/dev/null || { echo "Install Gradle 8.7 or later first (https://gradle.org/install)"; exit 1; }
  export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
  if [[ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]]; then
    say "Installing Android's command-line tools into $ANDROID_HOME"
    mkdir -p "$ANDROID_HOME/cmdline-tools"
    tmp="$(mktemp -d)"
    curl -fsSL -o "$tmp/tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
    unzip -q "$tmp/tools.zip" -d "$tmp"
    mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  fi
  export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
fi

SDKMANAGER="$(command -v sdkmanager || echo "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager")"
if [[ ! -d "$ANDROID_HOME/platforms/android-34" ]]; then
  say "Fetching the Android 34 platform"
  # "yes" is cut off once the licences are accepted; with pipefail that broken pipe would stop the script
  (yes 2>/dev/null || true) | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null 2>&1 || true
  "$SDKMANAGER" --sdk_root="$ANDROID_HOME" "platforms;android-34" "build-tools;34.0.0" "platform-tools"
fi

say "Building"
gradle --no-daemon assembleRelease
cp app/build/outputs/apk/release/app-release.apk flash-tv.apk
say "Built: $(pwd)/flash-tv.apk"
echo "Install it on the TV:  adb install -r flash-tv.apk"
