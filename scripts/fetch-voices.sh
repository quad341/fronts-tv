#!/usr/bin/env bash
# Downloads the bundled reading voices (Piper, fp32 — int8 is ~5x slower on 32-bit ARM TVs)
# from the sherpa-onnx model releases into app/src/main/assets.
set -euo pipefail
cd "$(dirname "$0")/.."
A=tts-piper/src/main/assets
VOICES=(vits-piper-en_US-lessac-medium vits-piper-en_US-ryan-medium)
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
mkdir -p "$A/voices"
for v in "${VOICES[@]}"; do
  [ -f "$A/voices/$v/tokens.txt" ] && { echo "have $v"; continue; }
  echo "fetching $v"
  curl -sfL "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$v.tar.bz2" | tar xj -C "$TMP"
  mkdir -p "$A/voices/$v"
  cp "$TMP/$v"/*.onnx "$TMP/$v"/*.onnx.json "$TMP/$v/tokens.txt" "$TMP/$v/MODEL_CARD" "$A/voices/$v/"
  [ -d "$A/espeak-ng-data" ] || cp -r "$TMP/$v/espeak-ng-data" "$A/espeak-ng-data"
done
du -sh "$A"
