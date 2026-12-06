#!/usr/bin/env python3
"""Build standard Tauri app/DMG locally; never install or publish."""
import argparse
import json
import os
from pathlib import Path
import plistlib
import shutil
import subprocess
import sys


def run(command, cwd, env):
    subprocess.run(command, cwd=cwd, env=env, check=True)


def v4_model_resources(root, target, env):
    desktop = root / "desktop"
    run(["bash", "scripts/download-model.sh", "--desktop"], root / "android", env)
    run(["bash", "scripts/download-runtime-assets.sh"], root / "android", env)
    assets = root / "android/app/src/main/assets"
    prepare = [sys.executable, str(desktop / "scripts/prepare-v4-coreml.py"), "--model",
               str(assets / "models/gigaam-v4/encoder.int8.onnx"), "--cache", str(target / "coreml")]
    if env.get("GOVORUN_V4_COREML_PYTHON"):
        prepare += ["--python", env["GOVORUN_V4_COREML_PYTHON"]]
    gpu_assets = subprocess.check_output(prepare, cwd=desktop, env=env, text=True).strip()
    return {
        str(assets / "models/gigaam-v4"): "Model/",
        str(assets / "silero_vad.onnx"): "Model/silero_vad.onnx",
        str(assets / "third_party_licenses.txt"): "MODEL_THIRD_PARTY_LICENSES.txt",
        gpu_assets: "GigaAM-GPU/",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gigaam-v4", action="store_true", help="build with the pinned bilingual model and 16 kHz Silero VAD")
    parser.add_argument("--app-only", action="store_true", help="build the app bundle without a disk image")
    options = parser.parse_args()
    if sys.platform != "darwin":
        raise SystemExit("This build requires macOS on Apple Silicon.")
    root = Path(__file__).resolve().parents[2]
    desktop = root / "desktop"
    env = dict(os.environ)
    sdk = Path(env.get("GOVORUN_SHERPA_RUNTIME", root / "macos/Frameworks")).resolve()
    if not sdk.is_dir():
        run(["make", "setup-sherpa" if options.gigaam_v4 else "setup"], root / "macos", env)
    target = Path(env.get("CARGO_TARGET_DIR", desktop / "target")).resolve()
    features = "custom-protocol"
    if options.gigaam_v4:
        assets = root / "android/app/src/main/assets"
        model_resources = v4_model_resources(root, target, env)
        model_resources.update({
            str(assets / "benchmark.wav"): "Benchmark/benchmark.wav",
            str(assets / "benchmark_long.wav"): "Benchmark/benchmark_long.wav",
        })
        features += ",gigaam-v4"
    else:
        features += ",gigaam-v3"
        run(["bash", "scripts/verify-bundled-models.sh"], root / "macos", env)
        model_resources = {str(root / "macos/Govorun/Resources/Model"): "Model/"}
    target.mkdir(parents=True, exist_ok=True)
    info_plist = desktop / "src-tauri/Info.plist"
    if options.gigaam_v4:
        # Repeated ONNX session loads leave hundreds of MiB in libmalloc's large-block cache.
        info = plistlib.loads(info_plist.read_bytes())
        info.setdefault("LSEnvironment", {})["MallocLargeCache"] = "0"
        info_plist = target / "gigaam-v4-Info.plist"
        info_plist.write_bytes(plistlib.dumps(info))
    env.update(CARGO_TARGET_DIR=str(target), GOVORUN_SHERPA_RUNTIME=str(sdk))
    env.setdefault("GOVORUN_UPDATE_FEED_URL", "https://govorun.club/updates/tauri/test.json")
    for key in ("GOVORUN_ACCOUNT_ORIGIN", "GOVORUN_AUTH_SCHEME"):
        env.pop(key, None)
    onnx = sdk / "libonnxruntime.1.24.4.dylib"
    if not onnx.is_file():
        raise SystemExit(f"Missing ONNX Runtime library: {onnx}")
    libraries = {f"Frameworks/{onnx.name}": str(onnx)}
    if not options.gigaam_v4:
        framework = sdk / "TranscribeCpp.xcframework/macos-arm64_x86_64/CTranscribe.framework"
        if not framework.is_dir():
            raise SystemExit(f"Missing GigaAM v3 runtime: {framework}")
        libraries[f"Frameworks/{framework.name}"] = str(framework)
    key = json.loads((desktop / "src-tauri/update-public-keys.json").read_text())["ordinary"]
    config = {"identifier": "com.govorun.app", "productName": "Говорун",
        "plugins": {"updater": {"pubkey": key}},
        "bundle": {"targets": ["app"] if options.app_only else ["app", "dmg"], "createUpdaterArtifacts": False,
            "resources": {
                **model_resources,
                str(root / "macos/LICENSES"): "LICENSES/",
                str(root / "macos/THIRD_PARTY_LICENSES.txt"): "THIRD_PARTY_LICENSES.txt",
                str(desktop / "THIRD_PARTY_LICENSES.txt"): "DESKTOP_THIRD_PARTY_LICENSES.txt"},
            "macOS": {"signingIdentity": "-", "hardenedRuntime": False,
                "infoPlist": str(info_plist),
                "entitlements": str(root / "macos/Govorun/Govorun.entitlements"),
                "files": libraries}}}
    config_path = target / "local-tauri-bundle.json"
    config_path.write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n")
    run(["npm", "ci"], desktop, env)
    run(["npm", "run", "check"], desktop, env)
    run(["npm", "exec", "--", "tauri", "build", "--ci", "--features", features,
         "--config", str(config_path), "--", "--no-default-features"], desktop, env)
    print(f"PASS standard Tauri packages: {target / 'release/bundle'}")


if __name__ == "__main__":
    main()
