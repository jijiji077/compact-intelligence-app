# Compact Intelligence

Compact ships as two Android apps from one codebase:

| Variant | App name | Application ID | Web output |
| --- | --- | --- | --- |
| Advanced | Compact | `in.compactintelligence.app` | `dist` |
| Export | Compact | `in.compactintelligence.app.decluttered` | `dist-simple` |

## Web development

```bash
npm run dev           # Advanced development server
npm run dev:simple    # Simple development server
npm run build         # Advanced web build -> dist
npm run build:simple  # Simple web build -> dist-simple
```

Simple builds set `VITE_APP_VARIANT=simple`. Capacitor uses this to select the export app ID and web directory. Both variants use the original Compact UI and runtime, including Android TTS/STT; the export removes MCP. Sync and Android builds are sequential per variant. To use a different OpenAI-compatible model endpoint during development, set `VITE_RUNTIME_URL` to its `/v1/chat/completions` URL.

## AWS-only Android builds

The standard build uses a remote Linux AWS VM. A headless local build is also supported as described below. The VM needs:

- Node 24, Java 21, npm, Bash, Python 3, and rsync.
- `ANDROID_HOME` set to an Android SDK containing platform `android-36`, build-tools `36.0.0`, NDK `29.0.14206865`, and CMake `4.1.2`.
- SSH access through a configured alias. The local machine needs `ssh`, `rsync`, and `scp`.

From the repository root:

```bash
bash scripts/build-android-aws.sh <ssh-alias> advanced
bash scripts/build-android-aws.sh <ssh-alias> simple
bash scripts/build-android-aws.sh <ssh-alias> all

# AWS_VM can replace the positional alias; omitting --variant builds all.
AWS_VM=<ssh-alias> bash scripts/build-android-aws.sh --variant simple
```

The remote directory defaults to `/home/ubuntu/ci-app-build`; override it with `AWS_REMOTE_DIR`. The script installs npm dependencies, lints, syncs Capacitor, runs matching unit tests and Android lint, assembles debug APKs, and verifies their signatures, application IDs, and native library.

Artifacts download to `artifacts/aws/`:

- `compact-advanced-aws-debug.apk`
- `compact-simple-aws-debug.apk`
- Matching `.apk.sha256` checksum files

Only debug APKs are produced. Release signing is not configured.

## Native phone benchmarks

Build the ARM64 `llama-bench`, backend correctness, and quantization test bundle on an AWS VM. Nothing is compiled locally; `--deploy` only copies the AWS-built bundle and the installed Q4_0 model into `/data/local/tmp/compact-bench` on the connected phone.

```bash
bash scripts/build-native-bench-aws.sh <ssh-alias>
bash scripts/build-native-bench-aws.sh <ssh-alias> --deploy
```

The remote directory defaults to `/home/ubuntu/ci-native-bench`; override it with `AWS_REMOTE_DIR`. The VM needs the same NDK and CMake versions as the APK build.

## Terminus 1 production APKs

The production catalog offers Q4, Q4M and Q8 from the same identity-repaired
AntiDoom checkpoint (`900899e5cdd8`). Q4M is the default. Downloads use an
AWS S3 origin through a permanent HTTPS download endpoint, with resumable parallel
requests and exact file-size/SHA-256 verification before installation. The
supplied Compact Intelligence emblem is used in the app and launcher.

On the approved Ubuntu 24.04 AWS **CPU** VM, provision the pinned SDK and tools:

```bash
sudo bash scripts/bootstrap-aws-apk.sh
```

Install the production PKCS12 and `release-signing.properties` securely under
`~/.config/compactintelligence/android-signing/`, outside this checkout. Preserve
that signing key for future Android updates. Then run:

```bash
VITE_MODEL_CDN_BASE_URL=https://YOUR-CDN/formats bash scripts/build-release-on-aws.sh
```

The script verifies the permanent model endpoints, builds both flavors, runs
release unit tests and Android lint, verifies signing and 16 KB ZIP alignment,
and checks the APK's logo, model catalog and ARM64 native backends. Outputs are
`artifacts/aws/compact-{advanced,simple}-1.0.1.apk`, with SHA-256 and signature
receipts. Native llama.cpp is pinned to commit
`5fdfa6282936576d2f352d4b97f397a109f207a6`. A physical-device installation check
remains separate from these build checks. The older AWS driver above continues
to produce development debug APKs.

## Low-memory Mac build

When explicitly using the 8 GB Mac, reuse the installed Java 21 and pinned SDK,
NDK and CMake; do not run Android Studio or an emulator. The local script uses
a 1 GiB Gradle heap, one Gradle worker and one shared Ninja compile/link job
pool. It builds the Advanced production APK with the same model catalog,
signing and artifact checks:

```bash
VITE_MODEL_CDN_BASE_URL=https://YOUR-AWS-ENDPOINT/formats bash scripts/build-release-local.sh
```

Allow sufficient disk headroom for native objects and macOS swap. Model weights
are downloaded by the app after installation and are not part of the build.
