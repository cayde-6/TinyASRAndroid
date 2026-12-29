#!/usr/bin/env bash
# Bootstraps official SDK command line tools if a hosted runner omits Android.
set -euo pipefail
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
mkdir -p "$SDK"
SDK=$(cd "$SDK" && pwd)
MANAGER=""
if [[ -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]]; then
  MANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
elif command -v sdkmanager >/dev/null; then
  MANAGER=$(command -v sdkmanager)
else
  MANAGER=$(find "$SDK/cmdline-tools" -name sdkmanager -type f 2>/dev/null | head -n 1 || true)
fi
if [[ -z "$MANAGER" ]]; then
  [[ "$(uname -s)" = Linux ]] || { echo "Install Android command-line tools for this platform first." >&2; exit 1; }
  TEMP=$(mktemp -d)
  trap 'rm -rf "$TEMP"' EXIT
  # Official Linux SDK command-line-tools 24.0; digest from Google's repository metadata.
  curl -fL --retry 3 --retry-delay 2 \
    https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip \
    -o "$TEMP/tools.zip"
  echo '004febf4fc1c08a429c3a8bb9811ce5b48c69652  tools.zip' | (cd "$TEMP" && sha1sum -c -)
  unzip -q "$TEMP/tools.zip" -d "$TEMP"
  mkdir -p "$SDK/cmdline-tools"
  mv "$TEMP/cmdline-tools" "$SDK/cmdline-tools/latest"
  MANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
fi
export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"
# Runner may already have Android SDK licenses and packages installed. Use standard
# SDK manager license setup for the ephemeral CI workspace; never store credentials.
( set +o pipefail; yes | "$MANAGER" --sdk_root="$SDK" --licenses >/dev/null )
"$MANAGER" --sdk_root="$SDK" \
  "platforms;android-37.0" "build-tools;37.0.0" "ndk;28.2.13676358"
test -f "$SDK/platforms/android-37.0/android.jar"
test -d "$SDK/ndk/28.2.13676358/toolchains/llvm/prebuilt"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$SDK" "$SDK" >> "$GITHUB_ENV"
fi
if [[ -n "${GITHUB_PATH:-}" ]]; then
  printf '%s\n' "$(dirname "$MANAGER")" "$SDK/platform-tools" >> "$GITHUB_PATH"
fi
