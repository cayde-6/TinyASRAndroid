#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"
REV=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
TOOLCHAIN=1.101.0
NDK_VERSION=28.2.13676358
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}"
case "$(uname -s)" in
  Darwin) HOST=darwin-x86_64 ;;
  Linux) HOST=linux-x86_64 ;;
  *) echo "Build requires macOS or Linux." >&2; exit 1 ;;
esac
CLANG="$NDK/toolchains/llvm/prebuilt/$HOST/bin/clang"
if [[ ! -x "$CLANG" ]]; then
  echo "Android NDK $NDK_VERSION not found: $NDK. Install with sdkmanager 'ndk;$NDK_VERSION'." >&2
  exit 1
fi
export PATH="$HOME/.cargo/bin:$PATH"
export RUSTUP_TOOLCHAIN="$TOOLCHAIN"
rustup toolchain install "$TOOLCHAIN" --profile minimal
UP="$ROOT/.native/upstream"
OUT="$ROOT/.native"
mkdir -p "$OUT"
if [[ ! -d "$UP/.git" ]]; then
  git clone --filter=blob:none --no-checkout https://github.com/dkaraush/tinyasr.git "$UP"
  git -C "$UP" sparse-checkout init --cone
  git -C "$UP" sparse-checkout set src include
fi
if ! git -C "$UP" cat-file -e "$REV^{commit}" 2>/dev/null; then
  git -C "$UP" fetch --depth 1 origin "$REV"
fi
git -C "$UP" checkout --detach "$REV"
PATCH="$ROOT/ThirdParty/TinyASR/explicit-context-phrases.patch"
if git -C "$UP" apply --check "$PATCH"; then
  git -C "$UP" apply "$PATCH"
else
  git -C "$UP" apply --reverse --check "$PATCH"
fi
STAGE=$(mktemp -d "$OUT/.jni.XXXXXX")
trap 'rm -rf "$STAGE"' EXIT
for abi in arm64-v8a x86_64; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android; triple=aarch64-linux-android23 ;;
    x86_64) target=x86_64-linux-android; triple=x86_64-linux-android23 ;;
  esac
  rustup target add "$target"
  CARGO_TARGET_DIR="$OUT/target" cargo build --manifest-path "$UP/Cargo.toml" --release --features c-api --target "$target"
  mkdir "$STAGE/$abi"
  "$CLANG" --target="$triple" -std=c11 -O2 -fPIC -Wall -Wextra -Werror \
    -fvisibility=hidden -shared -I"$UP/include" "$ROOT/tinyasr/src/main/c/tinyasr_jni.c" \
    "$OUT/target/$target/release/libtinyasr.a" \
    -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
    -ldl -lm -llog -o "$STAGE/$abi/libtinyasr_jni.so"
done
# Keep the last successful build intact until both ABIs complete.
rm -rf "$OUT/jniLibs"
mv "$STAGE" "$OUT/jniLibs"
