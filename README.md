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

APK builds run only on a remote Linux AWS VM; the local driver never builds an APK. The VM needs:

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
