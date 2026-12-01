"""Prepare ExecuTorch Android from the pinned upstream AAR used by the swipe keyboard."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent


def checked(data, expected, label):
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"SHA-256 mismatch for {label}")
    return data


def android_arm64(upstream, native, lock):
    output = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(upstream)) as source, zipfile.ZipFile(output, "w") as archive:
        for entry in source.infolist():
            if entry.filename.startswith("jni/x86_64/"):
                continue
            data = source.read(entry)
            if entry.filename == "classes.jar":
                # Tensor.kt and the BOOL adapter compile together for access to its internal constructor.
                classes = io.BytesIO()
                with zipfile.ZipFile(io.BytesIO(data)) as original, zipfile.ZipFile(classes, "w") as jar:
                    removed = set(lock["removed_classes"])
                    if not removed.issubset(original.namelist()):
                        raise ValueError("Unexpected Tensor inventory")
                    for member in original.infolist():
                        if member.filename not in removed:
                            jar.writestr(member, original.read(member))
                data = classes.getvalue()
            elif entry.filename == "jni/arm64-v8a/libexecutorch.so":
                data = checked(native, lock["arm64_runtime_sha256"], entry.filename)
            archive.writestr(entry, data)
    return output.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream-aar", type=Path)
    parser.add_argument("--minimal-runtime", required=True, type=Path)
    parser.add_argument("--output", type=Path, default=ROOT / "executorch-android-arm64.aar")
    args = parser.parse_args()
    lock = json.loads((ROOT / "runtime-provenance.json").read_text())
    if args.upstream_aar:
        upstream = args.upstream_aar.read_bytes()
    else:
        with urllib.request.urlopen(lock["upstream"], timeout=60) as response:
            upstream = response.read()
    checked(upstream, lock["upstream_sha256"], "official Android AAR")
    checked((ROOT / lock["tensor_source"]).read_bytes(), lock["tensor_sha256"], "upstream Tensor.kt")
    result = android_arm64(upstream, args.minimal_runtime.read_bytes(), lock)
    args.output.write_bytes(checked(result, lock["modified_aar_sha256"], "prepared Android AAR"))


if __name__ == "__main__":
    main()
