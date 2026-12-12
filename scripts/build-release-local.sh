#!/usr/bin/env bash
# User-authorized headless build for an 8 GB Apple Silicon Mac.
set -Eeuo pipefail
[[ $(uname -s) == Darwin ]] || { echo 'Use the AWS script on Linux.' >&2; exit 1; }
cd "$(dirname "$0")/.."
: "${VITE_MODEL_CDN_BASE_URL:?Set the verified AWS model endpoint}"
export VITE_MODEL_CDN_BASE_URL
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
export CMAKE_BUILD_PARALLEL_LEVEL=1
readonly PIN=5fdfa6282936576d2f352d4b97f397a109f207a6
[[ $(git -C android/llama.cpp rev-parse HEAD) == "$PIN" ]]
[[ -z $(git -C android/llama.cpp status --porcelain) ]]
[[ -f $HOME/.config/compactintelligence/android-signing/release-signing.properties ]]
python3 scripts/verify-model-downloads.py "$VITE_MODEL_CDN_BASE_URL"
mkdir -p public/licenses artifacts/local
cp android/llama.cpp/LICENSE public/licenses/llama.cpp.txt
cp public/TERMINUS_MODEL_LICENSE.txt public/licenses/Terminus-Model-License.txt
npm run android:sync
(
    cd android
    ./gradlew --no-daemon --no-parallel --max-workers=1 \
        '-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=384m -XX:+UseSerialGC' \
        -PciNativeJobs=1 \
        :app:testAdvancedReleaseUnitTest :app:lintAdvancedRelease :app:assembleAdvancedRelease
)
apk=android/app/build/outputs/apk/advanced/release/app-advanced-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$apk" > artifacts/local/advanced-signature.txt
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 "$apk"
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$apk" > artifacts/local/advanced-badging.txt
grep -Fq "package: name='in.compactintelligence.app'" artifacts/local/advanced-badging.txt
python3 scripts/verify-apk-contents.py "$apk"
cp "$apk" artifacts/local/compact-advanced-1.0.1.apk
( cd artifacts/local; shasum -a 256 compact-advanced-1.0.1.apk > compact-advanced-1.0.1.apk.sha256 )
printf 'Production APK verified: artifacts/local/compact-advanced-1.0.1.apk\n'
