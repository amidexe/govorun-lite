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

# Restore the keyboard resources bundled with this release.
python3 - "$ROOT" <<'PY'
from pathlib import Path
import hashlib
import os
import shutil
import sys
import tempfile
import urllib.request
import zipfile

root = Path(sys.argv[1]).resolve()
url = "https://github.com/amidexe/govorun-lite/releases/download/v2.3.2/Govorun-Android-2.3.2.apk"
resources = """
5e7d8ea0e6fe7085bda2567f6b5184ecb455b88a56811de65c5e76c751071758  app/src/main/assets/keyboard/russian-context-ranker.ctxrank
f7fba4387cb6f862206fdcf0fc9998490a7979bebbd2b669bae54d813f933b8e  app/src/main/assets/keyboard/russian-first-letter-count-promotion.bin
259250fe456a4fd97da65b0658136a2f041acdadaf576b7933f184657fea42b5  app/src/main/assets/keyboard/russian-first-letter-retrieval.bin
1a5a6c8ddda4b3bc8955b1e8a3f0e999b63fbb70872c4dfa451b6defa28dbbb4  app/src/main/assets/keyboard/russian-first-prefix-tree.bin
c0915edfb36979613e1dbe7173328c7cb82c9742fcf6bfc1cc410c516c64cf54  app/src/main/assets/keyboard/russian-next-word-count-promotion.bin
92747b0a4962da800871a00e2dc89f169a82758b6e57a58dab5210aad9d96ce1  app/src/main/assets/keyboard/russian-prefix-fusion.bin
d9c0ef0c842571ae7533f4d7eecb903c0eae5f54b5606b9fcb7af6fc725ccfa2  app/src/main/assets/keyboard/russian-second-prefix-tree.bin
b0b75638e178a983b7ed51c9fe8556493fece0904cadbf9d7837855319410def  app/src/main/assets/keyboard/russian-third-prefix-tree.bin
44bc3de2b6a48140a054818e0e0a8974d1e52ce5fa0b94965194a30299ead7a9  embedded-keyboard/src/main/assets/keyboard/english-swipe-repeat-words.txt
e7bef9bfa782e6939f76087d0cda7b85a25b97e731a23d8b0582122beb64d686  embedded-keyboard/src/main/assets/keyboard/russian-aosp-compounds.tsv
df32be72132328116764cba996d405015eb6e44c16f454213aa082d145332cf1  embedded-keyboard/src/main/assets/keyboard/russian-boundary-grammar.bin
a65b98acaaf6cbff5671338f4ab23781e61e2164871e2c6b427d6aa0bec83d7b  embedded-keyboard/src/main/assets/keyboard/russian-patronymics.tsv
b08c243a44b068842d289343f027ea4b516e20486fdc4986ffc67a0068005dea  embedded-keyboard/src/main/assets/keyboard/russian-popular-patronymics.tsv
d7f91f5fb5b995a7156d2401ef1ed0e8a883052b864753a9bf06f3e2fa48e5ba  embedded-keyboard/src/main/assets/keyboard/russian-popular-surnames.tsv
d5158dbe96af9423c82a1747c1462f706ee2fe026eaad1f8cd076e3628a6af14  embedded-keyboard/src/main/assets/keyboard/russian-preposition-pairs.tsv
fb4c41ffed6445faef5caf3e55282ff0e3d373c0fad63db9b211c1d192fa6248  embedded-keyboard/src/main/assets/keyboard/russian-salutation-names.tsv
380aad69f43db2d026d9304a750212e01dd6f3795b405a2e658b2700a2d7f57a  embedded-keyboard/src/main/assets/keyboard/russian-short-usage.bin
fa599b92931e905c4391d9a195f21dcba787b5b474f674fb6889848e8c50aab1  embedded-keyboard/src/main/assets/keyboard/russian-surnames.tsv
be0f727ccaa4a8ca7a2ba9a8e5e641726edd2d15b6378c30b966db8996b3cd26  embedded-keyboard/src/main/assets/keyboard/russian-swipe-evidence.bin
2d5e0a0eb69669b32e1be71018f3e8bb964caf6bc092ecbb7c93ffdae6348d41  embedded-keyboard/src/main/assets/keyboard/russian-swipe-exclusions.bin
8e7e0dd3dae98ed59044f178a946519ae8040bade8fa799d5ef57d381e93f3e3  embedded-keyboard/src/main/assets/keyboard/russian-yo-spellings.bin
a21a0bb28444c6cc3dd899346f4658b2b81b61fcb81ab64408aef5c135dc5bab  embedded-keyboard/src/main/assets/prefix-ranker/govorun-ru-s2-q8/catalogue-v2.bin
854b1c41252e898b49d622b6a50d608d8d0c42841ffea99886df186d0a93b590  embedded-keyboard/src/main/assets/prefix-ranker/govorun-ru-s2-q8/model.gguf
375e171c945dc3d6f3734a7c3d905b5280e47c4762852dd9e21be0f6c0cce29f  embedded-keyboard/src/main/assets/prefix-ranker/govorun-ru-s2-q8/tokenizer.model
f5ab87955f3b6b9d7d20df71f1fc7e46daa6ca85b7578300698c27955a581c86  embedded-keyboard/src/main/jniLibs/arm64-v8a/libggml-base.so
0cec8745a6bac48bb38fd35e48da7d0a2cec07d0e604f055aad5048bc0d6fe1c  embedded-keyboard/src/main/jniLibs/arm64-v8a/libggml-cpu-android_armv8.0_1.so
02e7814da870230ad8c638e9388bd029081bc8d3d7c2d09cef5d54facb4915b8  embedded-keyboard/src/main/jniLibs/arm64-v8a/libggml-cpu-android_armv8.2_1.so
80edc666985fe4a28f18188b22b72382d679d7824735be125961ef4ba6ed879b  embedded-keyboard/src/main/jniLibs/arm64-v8a/libggml.so
4fbb54ec45883306be5263b14f57fa6f7af736b55b9fc82fdb72e8d38b60f12a  embedded-keyboard/src/main/jniLibs/arm64-v8a/libgovorun_prefix_lab.so
361d41583a5cf296b9d83e0d3aed206ce735c4ec24bc382fa76eb6c7ad88003b  embedded-keyboard/src/main/jniLibs/arm64-v8a/libllama.so
"""

def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

pending = {}
for line in resources.strip().splitlines():
    expected, relative = line.split()
    dest = root / relative
    if dest.resolve() != dest or (dest.exists() and not dest.is_file()):
        sys.exit(f"Invalid output path: {relative}")
    if not dest.exists() or digest(dest) != expected:
        name = relative.split("/src/main/")[1].replace("jniLibs/", "lib/")
        pending[name] = (dest, expected)

if pending:
    with tempfile.TemporaryDirectory() as work:
        local = os.environ.get("GOVORUN_ANDROID_APK")
        package = Path(local) if local else Path(work) / "keyboard.apk"
        if not local:
            with urllib.request.urlopen(url, timeout=90) as response, package.open("xb") as output:
                shutil.copyfileobj(response, output)
        if digest(package) != "42a9c5cb4d8e0dfa3ec1d90484642654999106bbc46f65a56b6b74677d5a0697":
            sys.exit("Android release checksum mismatch")
        with zipfile.ZipFile(package) as archive:
            for name, (dest, expected) in pending.items():
                dest.parent.mkdir(parents=True, exist_ok=True)
                with tempfile.TemporaryDirectory(dir=dest.parent) as stage:
                    temp = Path(stage) / "resource"
                    with archive.open(name) as source, temp.open("xb") as output:
                        shutil.copyfileobj(source, output)
                    if digest(temp) != expected:
                        sys.exit(f"Resource checksum mismatch: {name}")
                    temp.replace(dest)
                print("OK", name)
PY
