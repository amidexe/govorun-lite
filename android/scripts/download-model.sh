#!/usr/bin/env bash
# Downloads GigaAM v4 ONNX model files into app/src/main/assets/models/gigaam-v4/.
# Total ~248 MB, gitignored — too large for regular git but served via GitHub Release.
# Files are verified by SHA-256 so a truncated or tampered download fails loud.
set -euo pipefail

RELEASE_TAG="model-gigaam-v4-rnnt-int8-pc-r3"
BASE_URL="${GOVORUN_MODEL_BASE_URL:-https://github.com/amidexe/govorun-lite/releases/download/${RELEASE_TAG}}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST_DIR="${SCRIPT_DIR}/../app/src/main/assets/models/gigaam-v4"
STOCK_DECODER_SHA="db691eda65d762e8aeab25b58ccbc6d23d535ff584823b25b8de59d4441df26c"
DECODER_SHA="$STOCK_DECODER_SHA"
if [[ "${1:-}" == --desktop ]]; then
  DECODER_SHA="e92cd311b5a941d2f2e7cc1864548faa8318dc4d87613c262cedb5094afaad4b"
fi

mkdir -p "${DEST_DIR}"

# Pinned package hashes. Only the decoder is patched after download.
FILES=(
  "encoder.int8.onnx|1af20471da2556a18af2438b0729c62a020475f72b2f4fce5e01b6fc8f4357c3"
  "decoder.onnx|${DECODER_SHA}"
  "tokens.txt|612c6364586d5f263bff74576767e4282729f1bc7ff89d112ac2300cead6f0d9"
)

check_hash() {
  local file="$1" expected="$2"
  local actual
  actual="$(sha256_file "${file}")"
  [[ "${actual}" == "${expected}" ]]
}

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

# The delta adds +4 to blank in the last two encoder frames before any token.
# Keep the upstream release immutable and verify the input and output separately.
patch_decoder() (
  local file="$1" work
  work="$(mktemp -d "${DEST_DIR}/.decoder.XXXXXX")"
  trap 'rm -rf -- "$work"' EXIT
  cp -- "$file" "$work/decoder.onnx"
  git -C "$work" init --quiet --template=""
  git -C "$work" -c apply.whitespace=nowarn apply "$SCRIPT_DIR/gigaam-v4-blank-tail.patch"
  mv -f -- "$work/decoder.onnx" "$file"
)

for entry in "${FILES[@]}"; do
  filename="${entry%%|*}"
  expected="${entry#*|}"
  dest="${DEST_DIR}/${filename}"

  if [[ -f "${dest}" ]] && check_hash "${dest}" "${expected}"; then
    echo "OK     ${filename}"
    continue
  fi

  temporary="$(mktemp "${DEST_DIR}/.${filename}.download.XXXXXX")"
  trap '[[ -z "${temporary:-}" ]] || rm -f -- "${temporary}"' EXIT
  if [[ "$filename" == decoder.onnx && -f "$dest" ]] && check_hash "$dest" "$STOCK_DECODER_SHA"; then
    cp -- "$dest" "$temporary"
  else
    echo "Fetch  ${filename}"
    if [[ -n "${GOVORUN_MODEL_BASE_URL:-}" ]]; then
      curl --fail --location --proto '=https' --tlsv1.2 --silent --show-error --output "$temporary" "$BASE_URL/$filename"
    elif command -v gh >/dev/null && gh release download "$RELEASE_TAG" --pattern "$filename" --output - > "$temporary" 2>/dev/null; then
      :
    else
      curl --fail --location --proto '=https' --tlsv1.2 --silent --show-error --output "$temporary" "$BASE_URL/$filename"
    fi
  fi
  if [[ "$filename" == decoder.onnx && "$expected" != "$STOCK_DECODER_SHA" ]] && check_hash "$temporary" "$STOCK_DECODER_SHA"; then
    patch_decoder "$temporary"
  fi

  if ! check_hash "${temporary}" "${expected}"; then
    actual="$(sha256_file "${temporary}")"
    echo "SHA-256 mismatch for ${filename}" >&2
    echo "  expected ${expected}" >&2
    echo "  got      ${actual}" >&2
    exit 1
  fi
  mv -f -- "${temporary}" "${dest}"
  temporary=""
  trap - EXIT
  echo "OK     ${filename}"
done

# Optional GigaAM-Dev decoder: same encoder/tokenizer, only the decoder graph differs.
DEV_DECODER_SOURCE="${SCRIPT_DIR}/gigaam-dev/decoder.onnx"
DEV_DECODER_DEST="${DEST_DIR}/decoder.dev.onnx"
DEV_DECODER_SHA="646c3bc98d319e1b3df7d04aefe29441c6c108d1b5aa9a5eeeb06a583335a29c"
if [[ -f "${DEV_DECODER_SOURCE}" ]]; then
  if ! check_hash "${DEV_DECODER_SOURCE}" "${DEV_DECODER_SHA}"; then
    echo "SHA-256 mismatch for bundled GigaAM-Dev decoder" >&2
    exit 1
  fi
  cp -- "${DEV_DECODER_SOURCE}" "${DEV_DECODER_DEST}"
  echo "OK     decoder.dev.onnx"
fi

echo "Model ready in ${DEST_DIR}"
"$(dirname "${BASH_SOURCE[0]}")/download-runtime-assets.sh"
