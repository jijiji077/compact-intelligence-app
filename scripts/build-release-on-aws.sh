#!/usr/bin/env bash
set -Eeuo pipefail
# Run on the authorized AWS Linux build VM after bootstrap.
[[ $(uname -s) == Linux ]] || { echo 'APK compilation requires the AWS Linux VM.' >&2; exit 1; }
: "${VITE_MODEL_CDN_BASE_URL:?Set the permanent HTTPS model-download base URL}"
[[ $VITE_MODEL_CDN_BASE_URL == https://* && $VITE_MODEL_CDN_BASE_URL != *'?'* ]] || { echo 'Use a permanent HTTPS URL, without expiring query parameters.' >&2; exit 1; }
cd "$(dirname "$0")/.."
export ANDROID_HOME=${ANDROID_HOME:-/home/ubuntu/android-sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export PATH="/home/ubuntu/tools/node/bin:$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
export VITE_MODEL_CDN_BASE_URL
readonly PIN=5fdfa6282936576d2f352d4b97f397a109f207a6
if [[ ! -f android/llama.cpp/CMakeLists.txt ]]; then
    git clone --filter=blob:none --no-checkout https://github.com/ggml-org/llama.cpp.git android/llama.cpp
    git -C android/llama.cpp fetch --depth 1 origin "$PIN"
    git -C android/llama.cpp checkout --detach "$PIN"
fi
[[ $(git -C android/llama.cpp rev-parse HEAD) == "$PIN" ]]
[[ -z $(git -C android/llama.cpp status --porcelain) ]]
[[ -f $HOME/.config/compactintelligence/android-signing/release-signing.properties ]]
python3 scripts/verify-model-downloads.py "$VITE_MODEL_CDN_BASE_URL"
npm ci
npm run lint
mkdir -p public/licenses artifacts/aws
cp android/llama.cpp/LICENSE public/licenses/llama.cpp.txt
cp public/TERMINUS_MODEL_LICENSE.txt public/licenses/Terminus-Model-License.txt
for variant in advanced simple; do
    if [[ $variant == simple ]]; then
        VITE_APP_VARIANT=simple npm run android:sync
        flavor=Simple
        expected_id=in.compactintelligence.app.decluttered
    else
        npm run android:sync
        flavor=Advanced
        expected_id=in.compactintelligence.app
    fi
    (
        cd android
        ./gradlew --no-daemon --max-workers=4 \
            ":app:test${flavor}ReleaseUnitTest" \
            ":app:lint${flavor}Release" \
            ":app:assemble${flavor}Release"
    )
    apk="android/app/build/outputs/apk/$variant/release/app-$variant-release.apk"
    "$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$apk" > "artifacts/aws/$variant-signature.txt"
    "$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 "$apk"
    "$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$apk" > "artifacts/aws/$variant-badging.txt"
    grep -Fq "package: name='$expected_id'" "artifacts/aws/$variant-badging.txt"
    python3 scripts/verify-apk-contents.py "$apk"
    cp "$apk" "artifacts/aws/compact-$variant-1.0.1.apk"
    ( cd artifacts/aws; sha256sum "compact-$variant-1.0.1.apk" > "compact-$variant-1.0.1.apk.sha256" )
done
printf 'Verified production APKs are in artifacts/aws.\n'
