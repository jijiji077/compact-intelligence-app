#!/usr/bin/env bash
set -Eeuo pipefail

usage() {
    printf '%s\n' \
        'Usage: bash scripts/build-android-aws.sh <ssh-alias> [advanced|simple|all]' \
        '       AWS_VM=<ssh-alias> bash scripts/build-android-aws.sh [--variant advanced|simple|all]' \
        'Environment: AWS_REMOTE_DIR overrides /home/ubuntu/ci-app-build.'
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
variant='all'

if (($# > 0)) && [[ $1 != --* ]]; then
    host=$1
    shift
fi

if (($# > 0)) && [[ $1 != --* ]]; then
    variant=$1
    shift
fi

while (($# > 0)); do
    case $1 in
        --variant)
            (($# >= 2)) || fail '--variant requires advanced, simple, or all.'
            variant=$2
            shift 2
            ;;
        --variant=*)
            variant=${1#*=}
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            fail "Unknown argument: $1"
            ;;
    esac
done

host=${host:-${AWS_VM:-}}
remote_dir=${AWS_REMOTE_DIR:-/home/ubuntu/ci-app-build}

[[ -n $host ]] || fail 'Missing SSH host. Pass an SSH alias first or set AWS_VM.'
[[ $host =~ ^[A-Za-z0-9][A-Za-z0-9._@%+=,-]*$ ]] || fail 'Suspicious SSH host; use a simple SSH alias without whitespace or shell characters.'
[[ $remote_dir =~ ^/[A-Za-z0-9._/-]+$ ]] || fail 'AWS_REMOTE_DIR must be an absolute path without spaces or shell characters.'
[[ $remote_dir != '/' && $remote_dir != *'..'* ]] || fail 'Suspicious AWS_REMOTE_DIR.'

case $variant in
    advanced|simple|all) ;;
    *) fail 'Variant must be advanced, simple, or all.' ;;
esac

for cmd in ssh rsync scp; do
    command -v "$cmd" >/dev/null 2>&1 || fail "Required local command not found: $cmd"
done

script_path=${BASH_SOURCE[0]}
script_dir=${script_path%/*}
if [[ $script_dir == "$script_path" ]]; then
    script_dir='.'
fi
if ! project_root=$(cd -- "$script_dir/.." && pwd); then
    fail 'Could not determine the project root.'
fi
local_artifacts="$project_root/artifacts/aws"

printf 'Uploading source to %s:%s\n' "$host" "$remote_dir"
ssh "$host" mkdir -p -- "$remote_dir"
rsync -az \
    --exclude='.git' \
    --exclude='node_modules/' \
    --exclude='dist*/' \
    --exclude='build/' \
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

ssh "$host" bash -s -- "$remote_dir" "$variant" <<'REMOTE_BUILD'
set -Eeuo pipefail

fail() {
    printf 'Remote error: %s\n' "$*" >&2
    exit 1
}

remote_dir=$1
requested_variant=$2

[[ $remote_dir =~ ^/[A-Za-z0-9._/-]+$ ]] || fail 'Invalid remote directory.'
[[ $remote_dir != '/' && $remote_dir != *'..'* ]] || fail 'Suspicious remote directory.'
case $requested_variant in
    advanced|simple|all) ;;
    *) fail 'Invalid variant.' ;;
esac

[[ $(uname -s) == 'Linux' ]] || fail 'APK builds require Linux.'
if [[ -d /home/ubuntu/tools/node/bin && -d /home/ubuntu/tools/jdk/bin ]]; then
    export PATH="/home/ubuntu/tools/node/bin:/home/ubuntu/tools/jdk/bin:$PATH"
fi
export ANDROID_HOME=${ANDROID_HOME:-/home/ubuntu/android-sdk}
for cmd in node npm java python3 sha256sum; do
    command -v "$cmd" >/dev/null 2>&1 || fail "Required command not found: $cmd"
done

node_version=$(node --version) || fail 'Could not read the Node version.'
[[ $node_version == v24.* ]] || fail "Node 24 is required; found $node_version."
java_version=$(java -version 2>&1) || fail 'Could not read the Java version.'
[[ $java_version == *'version "21.'* || $java_version == *'version "21"'* ]] || fail 'Java 21 is required.'

[[ -n ${ANDROID_HOME:-} ]] || fail 'ANDROID_HOME is not set.'
[[ -d $ANDROID_HOME ]] || fail "ANDROID_HOME does not exist: $ANDROID_HOME"
export ANDROID_HOME
export ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-$ANDROID_HOME}

platform_dir="$ANDROID_HOME/platforms/android-36"
build_tools_dir="$ANDROID_HOME/build-tools/36.0.0"
ndk_dir="$ANDROID_HOME/ndk/29.0.14206865"
cmake_dir="$ANDROID_HOME/cmake/4.1.2"
apksigner="$build_tools_dir/apksigner"
aapt2="$build_tools_dir/aapt2"
cmake_bin="$cmake_dir/bin/cmake"

[[ -f $platform_dir/android.jar ]] || fail 'Android platform android-36 is not installed.'
[[ -x $apksigner && -x $aapt2 ]] || fail 'Android build-tools 36.0.0 are not installed.'
[[ -f $ndk_dir/source.properties ]] || fail 'NDK 29.0.14206865 is not installed.'
ndk_properties=$(<"$ndk_dir/source.properties")
[[ $ndk_properties == *'Pkg.Revision = 29.0.14206865'* ]] || fail 'The installed NDK version does not match 29.0.14206865.'
[[ -x $cmake_bin ]] || fail 'CMake 4.1.2 is not installed.'
cmake_version=$("$cmake_bin" --version) || fail 'Could not read the CMake version.'
[[ $cmake_version == 'cmake version 4.1.2'* ]] || fail 'CMake 4.1.2 is required.'

cd -- "$remote_dir"
[[ -f android/llama.cpp/CMakeLists.txt && -f android/llama.cpp/src/llama.cpp ]] || fail 'The llama.cpp source is missing.'
[[ -x android/gradlew ]] || fail 'The Gradle wrapper is missing or not executable.'

npm ci
npm run lint

case $requested_variant in
    advanced) variants=(advanced) ;;
    simple) variants=(simple) ;;
    all) variants=(advanced simple) ;;
esac

remote_artifacts="$remote_dir/artifacts/aws"
mkdir -p -- "$remote_artifacts"

for variant in "${variants[@]}"; do
    printf '\n==> Syncing and building %s\n' "$variant"
    if [[ $variant == 'simple' ]]; then
        VITE_APP_VARIANT=simple npm run android:sync
        expected_id='in.compactintelligence.app.decluttered'
        expected_label='Compact'
        flavor='Simple'
    else
        npm run android:sync
        expected_id='in.compactintelligence.app'
        expected_label='Compact'
        flavor='Advanced'
    fi

    (
        cd -- android
        ./gradlew --no-daemon --max-workers=4 \
            ":app:test${flavor}DebugUnitTest" \
            ":app:lint${flavor}Debug" \
            ":app:assemble${flavor}Debug"
    )

    apk="$remote_dir/android/app/build/outputs/apk/$variant/debug/app-$variant-debug.apk"
    [[ -f $apk ]] || fail "Expected APK not found: $apk"

    "$apksigner" verify --verbose "$apk"
    badging=$("$aapt2" dump badging "$apk") || fail 'aapt2 could not inspect the APK.'
    [[ $badging == *"package: name='${expected_id}'"* ]] || fail "APK application ID does not match $expected_id."
    [[ $badging == *"application-label:'${expected_label}'"* ]] || fail "APK label does not match $expected_label."
    apk_contents=$(python3 -m zipfile -l "$apk") || fail 'Python could not inspect the APK.'
    [[ $apk_contents == *'lib/arm64-v8a/libcompact_llm.so'* ]] || fail 'The arm64-v8a compact_llm native library is missing.'
    for backend in android_armv8.0_1 android_armv8.2_1 android_armv8.2_2 android_armv8.6_1 android_armv9.0_1 android_armv9.2_1 android_armv9.2_2; do
        [[ $apk_contents == *"lib/arm64-v8a/libggml-cpu-${backend}.so"* ]] || fail "Missing ARM backend: $backend"
    done

    artifact_name="compact-$variant-aws-debug.apk"
    cp -- "$apk" "$remote_artifacts/$artifact_name"
    (
        cd -- "$remote_artifacts"
        sha256sum -- "$artifact_name" > "$artifact_name.sha256"
        sha256sum --check "$artifact_name.sha256"
    )
    printf 'Verified %s (%s)\n' "$artifact_name" "$expected_id"
done
REMOTE_BUILD

case $variant in
    advanced) variants=(advanced) ;;
    simple) variants=(simple) ;;
    all) variants=(advanced simple) ;;
esac

mkdir -p -- "$local_artifacts"
for variant in "${variants[@]}"; do
    artifact_name="compact-$variant-aws-debug.apk"
    scp -- \
        "${host}:${remote_dir}/artifacts/aws/$artifact_name" \
        "${host}:${remote_dir}/artifacts/aws/$artifact_name.sha256" \
        "$local_artifacts/"
done

printf 'Artifacts downloaded to %s\n' "$local_artifacts"
