#!/bin/bash
# Build the ARM64 JNI target with a map of linked object files.
set -euo pipefail

stage=$(cd "${1:?build workspace}" && pwd)
codegen=${2:?Python environment with torch and torchgen}
model=${3:?pinned FUTO model file}
src="$stage/executorch"
out="$stage/build-minimal"
ndk="$stage/android-ndk-r28c"
export PATH="$stage/tools/bin:$stage/host-flatc:$stage/packages/unzip/usr/bin:$PATH"

[[ $(git -C "$src" rev-parse HEAD) == 4776f71b6f0daa5dfc7d758d5836fc1cc0d40154 ]]
grep -q '^Pkg.Revision = 28.2.13676358$' "$ndk/source.properties"
"$codegen" -c 'import torch, torchgen, yaml'
printf '%s  %s\n' 725242bab5d14345e96ff214e8de2bfbc1f962c232d320df9c24cb82ffd1fbaf "$model" | sha256sum --check

fbjni="$out/extension/android/third-party/fbjni/fbjni.aar"
mkdir -p "$(dirname "$fbjni")"
if [[ ! -s "$fbjni" ]]; then
    curl -fLsS --max-time 60 https://repo.maven.apache.org/maven2/com/facebook/fbjni/fbjni/0.7.0/fbjni-0.7.0.aar -o "$fbjni.tmp"
    mv "$fbjni.tmp" "$fbjni"
fi
printf '%s  %s\n' 7e319ae110ac5e5ef18904170aea5c3e753e915d196699d7fd39d36c8e1dfe36 "$fbjni" | sha256sum --check

# XNNPACK pins this KleidiAI commit. Its GitHub mirror provides the same git object.
kleidi=b87ef9c94f45f11c81a6b1fdaed1b2b45ea58c0c
if [[ ! -d "$stage/kleidiai/.git" ]]; then
    git init --quiet "$stage/kleidiai"
    git -C "$stage/kleidiai" fetch --quiet --depth 1 https://github.com/ARM-software/kleidiai.git "$kleidi"
    git -C "$stage/kleidiai" checkout --quiet --detach FETCH_HEAD
fi
[[ $(git -C "$stage/kleidiai" rev-parse HEAD) == "$kleidi" ]]
cd "$src"
# The swipe encoder uses the Android XNNPACK backend with portable fallback kernels.
cmake --preset android-arm64-v8a -B "$out" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DKLEIDIAI_SOURCE_DIR="$stage/kleidiai" \
    -DANDROID_PLATFORM=android-26 \
    -DCMAKE_BUILD_TYPE=Release \
    -DPYTHON_EXECUTABLE="$codegen" \
    -DEXECUTORCH_BUILD_EXTENSION_LLM=OFF \
    -DEXECUTORCH_BUILD_EXTENSION_LLM_RUNNER=OFF \
    -DEXECUTORCH_BUILD_EXTENSION_ASR_RUNNER=OFF \
    -DEXECUTORCH_BUILD_EXTENSION_TRAINING=OFF \
    -DEXECUTORCH_BUILD_KERNELS_LLM=OFF \
    -DEXECUTORCH_BUILD_LLAMA_JNI=OFF \
    -DEXECUTORCH_ANDROID_PROFILING=OFF \
    -DEXECUTORCH_ENABLE_EVENT_TRACER=OFF \
    -DEXECUTORCH_BUILD_DEVTOOLS=OFF \
    -DEXECUTORCH_BUILD_EXTENSION_IMAGE=OFF \
    -DEXECUTORCH_SELECT_OPS_MODEL= \
    -DSUPPORT_REGEX_LOOKAHEAD=OFF \
    -DFLATCC_ALLOW_WERROR=OFF \
    -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-Map,$stage/android-link.map"

cmake --build "$out" --target executorch_jni --parallel 6
test -s "$stage/android-link.map"
lib="$out/extension/android/libexecutorch_jni.so"
test -s "$lib"
llvm="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
mkdir -p "$stage/outputs"
cp "$lib" "$stage/outputs/libexecutorch.so"
"$llvm/llvm-strip" "$stage/outputs/libexecutorch.so"
"$llvm/llvm-readelf" --notes --dynamic --wide "$stage/outputs/libexecutorch.so" >"$stage/outputs/native-elf.txt"
"$llvm/llvm-nm" --dynamic --defined-only "$stage/outputs/libexecutorch.so" >"$stage/outputs/native-exports.txt"
sha256sum "$stage/outputs/libexecutorch.so" "$stage/android-link.map"
printf 'PASS native build %s bytes\n' "$(wc -c < "$stage/outputs/libexecutorch.so")"
