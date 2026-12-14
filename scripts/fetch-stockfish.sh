#!/usr/bin/env bash
# Downloads the official Stockfish Android ARMv8 build from GitHub releases and
# places it where Android extracts native libraries (so it can be executed).
# Stockfish is GPLv3: if you distribute the APK, the app must be GPLv3 too.
set -euo pipefail

TAG="${STOCKFISH_TAG:-sf_18}"
REPO="official-stockfish/Stockfish"
DEST="app/src/main/jniLibs/arm64-v8a"
WORK="$(mktemp -d)"

ASSET="$(gh release view "$TAG" --repo "$REPO" --json assets \
  --jq '[.assets[].name | select(test("android-armv8") and (test("dotprod") | not))][0] // empty')"
if [ -z "$ASSET" ]; then
  ASSET="$(gh release view "$TAG" --repo "$REPO" --json assets \
    --jq '[.assets[].name | select(test("android-armv8"))][0] // empty')"
fi
if [ -z "$ASSET" ]; then
  echo "::warning::No Android ARMv8 asset found in Stockfish $TAG; the app will use its built-in engine."
  exit 0
fi

echo "Downloading $ASSET from $REPO@$TAG"
gh release download "$TAG" --repo "$REPO" --pattern "$ASSET" --dir "$WORK"

mkdir -p "$WORK/x"
case "$ASSET" in
  *.tar)          tar -xf  "$WORK/$ASSET" -C "$WORK/x" ;;
  *.tar.gz|*.tgz) tar -xzf "$WORK/$ASSET" -C "$WORK/x" ;;
  *.zip)          unzip -q "$WORK/$ASSET" -d "$WORK/x" ;;
  *)              cp "$WORK/$ASSET" "$WORK/x/" ;;
esac

# The engine binary is the largest file whose name starts with "stockfish".
BIN="$(find "$WORK/x" -type f -iname 'stockfish*' ! -iname '*.md' ! -iname '*.txt' -size +1M -printf '%s %p\n' \
  | sort -nr | head -n1 | cut -d' ' -f2-)"
if [ -z "$BIN" ]; then
  echo "::warning::Could not find the Stockfish binary inside $ASSET; the app will use its built-in engine."
  exit 0
fi
if ! file "$BIN" | grep -qi 'aarch64\|ARM aarch64'; then
  echo "::warning::$(file "$BIN")"
fi

mkdir -p "$DEST"
cp "$BIN" "$DEST/libstockfish.so"
chmod 755 "$DEST/libstockfish.so"
ls -l "$DEST/libstockfish.so"
