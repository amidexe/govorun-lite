#!/usr/bin/env python3
"""Build the Govorun swipe decoder for Android ARM64 and stage its JNI library."""

import argparse
import os
import platform
from pathlib import Path
import shutil
import subprocess
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "sdk", "target-dir", "output"):
        parser.add_argument(f"--{name}", type=Path, required=True)
    parser.add_argument("--ndk", required=True)
    args = parser.parse_args()

    windows = os.name == "nt"
    cargo_bin = "cargo.exe" if windows else "cargo"
    cargo_home = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
    cargo = shutil.which(cargo_bin) or cargo_home / "bin" / cargo_bin
    host = {"Darwin": "darwin-x86_64", "Linux": "linux-x86_64", "Windows": "windows-x86_64"}
    tools = args.sdk / "ndk" / args.ndk / "toolchains/llvm/prebuilt" / host[platform.system()] / "bin"
    linker = tools / ("aarch64-linux-android26-clang.cmd" if windows else "aarch64-linux-android26-clang")
    if not linker.is_file():
        parser.error(f"Install Android NDK {args.ndk} in {args.sdk}")

    env = os.environ.copy()
    env["CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"] = str(linker)
    env["CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS"] = (
        f"-C link-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix={Path.home()}=~"
    )
    target = "aarch64-linux-android"
    command = [
        str(cargo), "build", "--locked", "--release", "--features", "android-jni",
        "--target", target, "--target-dir", str(args.target_dir),
        "--manifest-path", str(args.source / "Cargo.toml"),
    ]
    args.target_dir.mkdir(parents=True, exist_ok=True)
    log = args.target_dir / "android-build.log"
    started = time.monotonic()
    with log.open("w") as stream:
        result = subprocess.run(command, env=env, stdout=stream, stderr=subprocess.STDOUT)
    if result.returncode:
        print(f"FAIL swipe decoder build, log: {log}")
        print("\n".join(log.read_text().splitlines()[-16:]))
        return result.returncode

    destination = args.output / "arm64-v8a/libgovorunbeam.so"
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(args.target_dir / target / "release/libgovorunbeam.so", destination)
    print(f"PASS swipe decoder ARM64 in {time.monotonic() - started:.2f}s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
