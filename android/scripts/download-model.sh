#!/usr/bin/env bash
# Downloads GigaAM v4 ONNX model files into app/src/main/assets/models/gigaam-v4/.
# Total ~248 MB, gitignored — too large for regular git but served via GitHub Release.
# Files are verified by SHA-256 so a truncated or tampered download fails loud.
set -euo pipefail

RELEASE_TAG="model-gigaam-v4-rnnt-int8-pc-r3"
BASE_URL="${GOVORUN_MODEL_BASE_URL:-https://github.com/amidexe/govorun-lite/releases/download/${RELEASE_TAG}}"
DEST_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/app/src/main/assets/models/gigaam-v4"

mkdir -p "${DEST_DIR}"

# Pinned SHA-256 hashes — must match the files published under the release tag above.
FILES=(
  "encoder.int8.onnx|1af20471da2556a18af2438b0729c62a020475f72b2f4fce5e01b6fc8f4357c3"
  "decoder.onnx|db691eda65d762e8aeab25b58ccbc6d23d535ff584823b25b8de59d4441df26c"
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

for entry in "${FILES[@]}"; do
  filename="${entry%%|*}"
  expected="${entry#*|}"
  dest="${DEST_DIR}/${filename}"

  if [[ -f "${dest}" ]] && check_hash "${dest}" "${expected}"; then
    echo "OK     ${filename}"
    continue
  fi

  echo "Fetch  ${filename}"
  temporary="$(mktemp "${DEST_DIR}/.${filename}.download.XXXXXX")"
  trap '[[ -z "${temporary:-}" ]] || rm -f -- "${temporary}"' EXIT
  if [[ -n "${GOVORUN_MODEL_BASE_URL:-}" ]]; then
    curl --fail --location --proto '=https' --tlsv1.2 --silent --show-error --output "$temporary" "$BASE_URL/$filename"
  elif command -v gh >/dev/null && gh release download "$RELEASE_TAG" --pattern "$filename" --output - > "$temporary" 2>/dev/null; then
    :
  else
    curl --fail --location --proto '=https' --tlsv1.2 --silent --show-error --output "$temporary" "$BASE_URL/$filename"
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

echo "Model ready in ${DEST_DIR}"
"$(dirname "${BASH_SOURCE[0]}")/download-runtime-assets.sh"
