#!/usr/bin/env bash
# Baut die beiden Rechenbibliotheken der iPhone-App auf einem Mac (GitHub-Runner reicht):
#   ios/vendor/sherpa-onnx.xcframework + onnxruntime.xcframework  (Spracherkennung, Sprechererkennung)
#   ios/vendor/llama.xcframework                                   (Sprachmodell, gleicher Stand wie in der Android-App)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
VENDOR="$ROOT/ios/vendor"
SHERPA_VERSION="${SHERPA_VERSION:-2.0.3}"
WORK="${RUNNER_TEMP:-/tmp}/pk-ios-libs"
mkdir -p "$VENDOR" "$WORK"

command -v wget >/dev/null || brew install wget
command -v cmake >/dev/null || brew install cmake

if [ ! -d "$VENDOR/sherpa-onnx.xcframework" ]; then
  echo "== sherpa-onnx v$SHERPA_VERSION (fertige Pakete der Projektseite, sonst selbst bauen)"
  ORT_VERSION="${ORT_VERSION:-1.28.2}"
  S_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/xcframework/sherpa-onnx-v$SHERPA_VERSION-ios-static.xcframework.zip"
  O_URL="https://github.com/csukuangfj/onnxruntime-libs/releases/download/v$ORT_VERSION/onnxruntime-ios-static-xcframework-$ORT_VERSION.xcframework.zip"
  if curl -fsSL --retry 3 -o "$WORK/sherpa.zip" "$S_URL" && curl -fsSL --retry 3 -o "$WORK/ort.zip" "$O_URL"; then
    (cd "$VENDOR" && unzip -q -o "$WORK/sherpa.zip" && unzip -q -o "$WORK/ort.zip")
  else
    rm -rf "$WORK/sherpa-onnx"
    git clone --depth 1 -b "v$SHERPA_VERSION" https://github.com/k2-fsa/sherpa-onnx "$WORK/sherpa-onnx"
    (cd "$WORK/sherpa-onnx" && ./build-ios.sh > "$WORK/sherpa-build.log" 2>&1) || { tail -80 "$WORK/sherpa-build.log"; exit 1; }
    cp -R "$WORK/sherpa-onnx/build-ios/sherpa-onnx.xcframework" "$VENDOR/"
    cp -RL "$WORK/sherpa-onnx/build-ios/ios-onnxruntime/onnxruntime.xcframework" "$VENDOR/"
  fi
fi

if [ ! -d "$VENDOR/llama.xcframework" ]; then
  echo "== llama.cpp (Submodul der Android-App)"
  LL="$ROOT/app/src/main/cpp/llama.cpp"
  [ -f "$LL/CMakeLists.txt" ] || git -C "$ROOT" submodule update --init --depth 1 app/src/main/cpp/llama.cpp
  (cd "$LL" && ./build-xcframework.sh ios-sim ios-device > "$WORK/llama-build.log" 2>&1) || { tail -80 "$WORK/llama-build.log"; exit 1; }
  cp -R "$LL/build-apple/llama.xcframework" "$VENDOR/"
fi
ls -la "$VENDOR"
