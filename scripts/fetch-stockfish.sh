#!/usr/bin/env bash
# Puts Stockfish (Android ARMv8) at app/src/main/jniLibs/arm64-v8a/libstockfish.so,
# where Android installs native libraries and allows them to run.
#   1) Try the official prebuilt release binary.
#   2) Otherwise build it from source with the Android NDK on the CI runner.
# Stockfish is GPLv3: if you distribute the APK, the app must be GPLv3 too.
set -uo pipefail

TAG="${STOCKFISH_TAG:-sf_18}"
REPO="official-stockfish/Stockfish"
DEST="app/src/main/jniLibs/arm64-v8a"
WORK="$(mktemp -d)"
mkdir -p "$DEST"

install_bin() {
  cp "$1" "$DEST/libstockfish.so" && chmod 755 "$DEST/libstockfish.so"
  echo "Installed Stockfish: $(file -b "$DEST/libstockfish.so" | cut -c1-80)"
  echo "✅ Stockfish $TAG bundled ($2)" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
}

try_release() {
  command -v gh >/dev/null || return 1
  local asset
  asset="$(gh release view "$TAG" --repo "$REPO" --json assets \
    --jq '[.assets[].name | select(test("android-armv8") and (test("dotprod") | not))][0] // empty' 2>/dev/null)"
  [ -n "$asset" ] || asset="$(gh release view "$TAG" --repo "$REPO" --json assets \
    --jq '[.assets[].name | select(test("android-armv8"))][0] // empty' 2>/dev/null)"
  [ -n "$asset" ] || return 1
  echo "Downloading $asset"
  gh release download "$TAG" --repo "$REPO" --pattern "$asset" --dir "$WORK" || return 1
  mkdir -p "$WORK/x"
  case "$asset" in
    *.tar)          tar -xf  "$WORK/$asset" -C "$WORK/x" ;;
    *.tar.gz|*.tgz) tar -xzf "$WORK/$asset" -C "$WORK/x" ;;
    *.zip)          unzip -q "$WORK/$asset" -d "$WORK/x" ;;
    *)              cp "$WORK/$asset" "$WORK/x/" ;;
  esac
  local bin
  bin="$(find "$WORK/x" -type f -iname 'stockfish*' ! -iname '*.md' ! -iname '*.txt' -size +1M -printf '%s %p\n' | sort -nr | head -n1 | cut -d' ' -f2-)"
  [ -n "$bin" ] || return 1
  file -b "$bin" | grep -qi 'aarch64' || { echo "Not an ARM64 binary: $(file -b "$bin")"; return 1; }
  install_bin "$bin" "official release binary"
}

try_source_build() {
  local ndk="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}"
  [ -n "$ndk" ] && [ -d "$ndk" ] || { echo "No Android NDK found on this machine"; return 1; }
  echo "Building Stockfish $TAG from source with NDK at $ndk"
  export PATH="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
  git clone --depth 1 --branch "$TAG" "https://github.com/$REPO.git" "$WORK/sf" || return 1
  ( cd "$WORK/sf/src" && make -j"$(nproc)" build ARCH=armv8 COMP=ndk && make strip ARCH=armv8 COMP=ndk ) || return 1
  install_bin "$WORK/sf/src/stockfish" "built from source"
}

try_release || try_source_build || {
  echo "::warning::Stockfish could not be added; the app will use its weaker built-in engine."
  echo "⚠️ Stockfish NOT bundled: Best move uses the weak built-in engine" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
}
exit 0
