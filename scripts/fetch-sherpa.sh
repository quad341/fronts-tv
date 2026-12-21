#!/usr/bin/env bash
# sherpa-onnx 1.13.x is the last line that bundles espeak-ng (needed by Piper voices).
set -euo pipefail
cd "$(dirname "$0")/.."
V=1.13.8
[ -f sherpa-onnx/sherpa-onnx-$V.aar ] || curl -sfL -o sherpa-onnx/sherpa-onnx-$V.aar \
  "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$V/sherpa-onnx-static-link-onnxruntime-$V.aar"
ls -la sherpa-onnx
