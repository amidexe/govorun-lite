#!/usr/bin/env bash
# Restore the two Android bridges. Their ARM64 native runtime must be identical.
set -euo pipefail
dest="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/app/libs"
mkdir -p "$dest"
digest() { shasum -a 256 | awk '{print $1}'; }
fetch() {
  local file="$dest/$1" hash="$2" url="$3"
  if [[ ! -f "$file" ]] || [[ "$(digest < "$file")" != "$hash" ]]; then
    temporary="$(mktemp "$dest/.runtime-download.XXXXXX")"
    trap 'rm -f -- "$temporary"' EXIT
    curl --fail --location --proto '=https' --tlsv1.2 --silent --show-error --output "$temporary" "$url"
    [[ "$(digest < "$temporary")" == "$hash" ]] || { echo "Hash mismatch: $1" >&2; exit 1; }
    mv -f "$temporary" "$file"
    trap - EXIT
  fi
  [[ "$(unzip -p "$file" jni/arm64-v8a/libonnxruntime.so | digest)" == "33847ad43bffe204699fd4a27f7f3603452a8cdaf2f9a44983a0bc31ffcf2da1" ]] || {
    echo "Incompatible ARM64 ONNX Runtime: $1" >&2; exit 1;
  }
  echo "Verified $1"
}
fetch sherpa-onnx.aar 4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50 \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar
fetch onnxruntime-android.aar 01518867f78241138b6aa25925802e843a4fa9085af8d303d49e35bbb52aff4d \
  https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip
