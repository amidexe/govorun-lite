#!/usr/bin/env bash
# Restore the bundled benchmark audio and pinned 16 kHz speech detector.
set -euo pipefail
SCRIPT_PATH="$(realpath "${BASH_SOURCE[0]}")"
ROOT="$(cd "$(dirname "$SCRIPT_PATH")/.." && pwd)"
DEST="$ROOT/app/src/main/assets"
BASE="https://raw.githubusercontent.com/amidexe/govorun-lite/91444be6316a17a05054cd3f815ae15a02e2dda8/app/src/main/assets"
mkdir -p "$DEST"
hash_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}
for entry in \
  'benchmark.wav|d8aaaa18a5098d7c6de0595ae7ac1e64cacd0d4022af3595213bdaf23be77e69' \
  'benchmark_long.wav|1868ece0195dfa9fc2394be24865d1133c8452a8292a397db45ba8c3ed9e01e3' \
  'silero_vad.onnx|59892301a48e373121ff29ef512598b4e5ff7ebba1a461e05d490fb3c21b354b'; do
  name="${entry%%|*}"
  expected="${entry#*|}"
  if [[ -f "$DEST/$name" && "$(hash_file "$DEST/$name")" == "$expected" ]]; then
    printf 'OK %s\n' "$name"
    continue
  fi
  url="$BASE/$name"
  if [[ "$name" == silero_vad.onnx ]]; then
    url="https://raw.githubusercontent.com/snakers4/silero-vad/v6.3/src/silero_vad/data/silero_vad_16k_op15.onnx"
  fi
  temporary="$(mktemp "$DEST/.runtime-download.XXXXXX")"
  trap 'rm -f -- "${temporary:-}"' EXIT
  curl --fail --location --proto '=https' --tlsv1.2 --silent --show-error \
    --output "$temporary" "$url"
  [[ "$(hash_file "$temporary")" == "$expected" ]] || {
    printf 'Runtime asset hash mismatch: %s\n' "$name" >&2
    exit 1
  }
  mv -f "$temporary" "$DEST/$name"
  trap - EXIT
  printf 'OK %s\n' "$name"
done
