#!/usr/bin/env bash
set -Eeuo pipefail

usage() {
    printf '%s\n' \
        'Usage: bash scripts/build-native-bench-aws.sh <ssh-alias> [--deploy]' \
        '       AWS_VM=<ssh-alias> bash scripts/build-native-bench-aws.sh [--deploy]' \
        'Environment: AWS_REMOTE_DIR overrides /home/ubuntu/ci-native-bench.'
}

fail() {
    printf 'Error: %s\n' "$*" >&2
    exit 1
}

if [[ ${1:-} == '-h' || ${1:-} == '--help' ]]; then
    usage
    exit 0
fi

host=''
deploy=0
if (($# > 0)) && [[ $1 != --* ]]; then
    host=$1
    shift
fi
while (($# > 0)); do
    case $1 in
        --deploy) deploy=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) fail "Unknown argument: $1" ;;
    esac
done

host=${host:-${AWS_VM:-}}
remote_dir=${AWS_REMOTE_DIR:-/home/ubuntu/ci-native-bench}
[[ -n $host ]] || fail 'Missing SSH host. Pass an SSH alias first or set AWS_VM.'
[[ $host =~ ^[A-Za-z0-9][A-Za-z0-9._@%+=,-]*$ ]] || fail 'Use a simple SSH alias without whitespace or shell characters.'
[[ $remote_dir =~ ^/[A-Za-z0-9._/-]+$ ]] || fail 'AWS_REMOTE_DIR must be an absolute path without spaces or shell characters.'
[[ $remote_dir != '/' && $remote_dir != *'..'* ]] || fail 'Suspicious AWS_REMOTE_DIR.'
for cmd in ssh rsync scp tar; do
    command -v "$cmd" >/dev/null 2>&1 || fail "Required local command not found: $cmd"
done
if ((deploy)); then
    command -v adb >/dev/null 2>&1 || fail 'ADB is required for --deploy.'
    [[ $(adb devices | awk 'NR > 1 && $2 == "device" { count++ } END { print count + 0 }') == 1 ]] || fail 'Connect exactly one authorized ADB device for --deploy.'
fi

script_path=${BASH_SOURCE[0]}
script_dir=${script_path%/*}
if [[ $script_dir == "$script_path" ]]; then script_dir='.'; fi
project_root=$(cd -- "$script_dir/.." && pwd) || fail 'Could not determine the project root.'
local_artifacts="$project_root/artifacts/aws"
archive_name='compact-native-bench-arm64.tar.gz'

ssh "$host" mkdir -p -- "$remote_dir"
rsync -az \
    --exclude='.git' \
    --exclude='node_modules/' \
    --exclude='dist*/' \
    --exclude='build/' \
    --exclude='build-native-*/' \
    --exclude='.gradle/' \
    --exclude='.cxx/' \
    --exclude='artifacts/' \
    --exclude='.ci-tmp/' \
    --exclude='local.properties' \
    --exclude='.env*' \
    --exclude='.ssh/' \
    --exclude='keys/' \
    --exclude='secrets/' \
    --exclude='*secret*' \
    --exclude='*.key' \
    --exclude='*.keystore' \
    --exclude='*.jks' \
    --exclude='*.pem' \
    --exclude='*.p12' \
    --exclude='*.pfx' \
    --exclude='id_rsa*' \
    --exclude='id_ed25519*' \
    --exclude='signing.properties' \
    --exclude='keystore.properties' \
    --exclude='google-services.json' \
    "$project_root/" "${host}:${remote_dir}/"

ssh "$host" bash -s -- "$remote_dir" "$archive_name" <<'REMOTE_BUILD'
set -Eeuo pipefail
fail() { printf 'Remote error: %s\n' "$*" >&2; exit 1; }
remote_dir=$1
archive_name=$2
[[ $(uname -s) == 'Linux' ]] || fail 'Native Android builds require Linux.'
export ANDROID_HOME=${ANDROID_HOME:-/home/ubuntu/android-sdk}
[[ -n $ANDROID_HOME ]] || fail 'ANDROID_HOME is not set.'
export ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-$ANDROID_HOME}
ndk_dir="$ANDROID_HOME/ndk/29.0.14206865"
cmake_bin="$ANDROID_HOME/cmake/4.1.2/bin/cmake"
ninja_bin="$ANDROID_HOME/cmake/4.1.2/bin/ninja"
[[ -f $ndk_dir/build/cmake/android.toolchain.cmake ]] || fail 'NDK 29.0.14206865 is not installed.'
[[ -x $cmake_bin ]] || fail 'CMake 4.1.2 is not installed.'
[[ -x $ninja_bin ]] || fail 'The Android CMake Ninja executable is missing.'
cd -- "$remote_dir"
[[ -f android/llama.cpp/CMakeLists.txt && -f android/llama.cpp/src/llama.cpp ]] || fail 'The llama.cpp source is missing.'

configure_build() {
    local build_dir=$1
    local shared=$2
    local dynamic=$3
    local tools=$4
    local arch=$5
    "$cmake_bin" --fresh -S android/llama.cpp -B "$build_dir" -G Ninja \
        -DCMAKE_MAKE_PROGRAM="$ninja_bin" \
        -DCMAKE_TOOLCHAIN_FILE="$ndk_dir/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI=arm64-v8a \
        -DANDROID_PLATFORM=android-28 \
        -DCMAKE_BUILD_TYPE=Release \
        -DBUILD_SHARED_LIBS="$shared" \
        -DLLAMA_BUILD_COMMON=ON \
        -DLLAMA_BUILD_TOOLS="$tools" \
        -DLLAMA_BUILD_TESTS=ON \
        -DLLAMA_BUILD_SERVER=OFF \
        -DLLAMA_BUILD_EXAMPLES=OFF \
        -DLLAMA_BUILD_APP=OFF \
        -DLLAMA_BUILD_UI=OFF \
        -DLLAMA_OPENSSL=OFF \
        -DLLAMA_SUBPROCESS=OFF \
        -DGGML_NATIVE=OFF \
        -DGGML_BACKEND_DL="$dynamic" \
        -DGGML_CPU_ALL_VARIANTS="$dynamic" \
        -DGGML_CPU_ARM_ARCH="$arch" \
        -DGGML_CPU_REPACK=ON \
        -DGGML_CPU_KLEIDIAI=ON \
        -DGGML_LLAMAFILE=OFF \
        -DGGML_OPENMP=OFF
}

configure_build build-native-bench ON ON ON ''
"$cmake_bin" --build build-native-bench --target llama-bench test-backend-ops --parallel 4
configure_build build-native-quant OFF OFF OFF 'armv8.2-a+dotprod+fp16'
"$cmake_bin" --build build-native-quant --target test-quantize-fns --parallel 4

package_dir="$remote_dir/native-bench-package"
mkdir -p -- "$package_dir"
cp -a build-native-bench/bin/. "$package_dir/"
cp -a build-native-quant/bin/test-quantize-fns "$package_dir/"
for binary in llama-bench test-backend-ops test-quantize-fns; do
    [[ -x $package_dir/$binary ]] || fail "Missing benchmark binary: $binary"
done
[[ -f $package_dir/libggml-cpu-android_armv8.2_2.so ]] || fail 'The ARMv8.2 dot-product backend is missing.'
remote_artifacts="$remote_dir/artifacts/aws"
mkdir -p -- "$remote_artifacts"
tar -C "$package_dir" -czf "$remote_artifacts/$archive_name" .
(
    cd -- "$remote_artifacts"
    sha256sum -- "$archive_name" > "$archive_name.sha256"
    sha256sum --check "$archive_name.sha256"
)
REMOTE_BUILD

mkdir -p -- "$local_artifacts"
scp -- "${host}:${remote_dir}/artifacts/aws/$archive_name" "${host}:${remote_dir}/artifacts/aws/$archive_name.sha256" "$local_artifacts/"

if ((deploy)); then
    device_dir='/data/local/tmp/compact-bench'
    adb shell mkdir -p "$device_dir"
    adb push "$local_artifacts/$archive_name" "$device_dir/$archive_name"
    adb shell "cd $device_dir && tar -xzf $archive_name && chmod 755 llama-bench test-backend-ops test-quantize-fns"
    adb shell "run-as in.compactintelligence.app cat files/models/opd-dense-v16-q4_0.gguf > $device_dir/terminus-q4_0.gguf && chmod 644 $device_dir/terminus-q4_0.gguf"
    printf 'Benchmark tools and Q4_0 model deployed to %s\n' "$device_dir"
fi

printf 'AWS-built benchmark archive downloaded to %s\n' "$local_artifacts/$archive_name"
