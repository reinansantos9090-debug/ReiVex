#!/usr/bin/env bash
set -euo pipefail
: "${CI_PROJECT_DIR:?}" "${ANDROID_HOME:?}" "${GRADLE_USER_HOME:?}" "${CI_COMMIT_SHA:?}"
cd "$CI_PROJECT_DIR"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
[[ "$(uname -m)" == x86_64 ]] || { echo "Use um runner Linux x86_64 para o NDK."; exit 1; }
tools="$CI_PROJECT_DIR/.ci/tools"
sdkmanager="$ANDROID_HOME/cmdline-tools/ci-15859902/bin/sdkmanager"
gradle="$tools/gradle-8.11.1/bin/gradle"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends ca-certificates curl unzip python3 git
mkdir -p "$ANDROID_HOME/cmdline-tools" "$tools" "$GRADLE_USER_HOME"
fetch_checked() {
    curl --fail --location --retry 3 --max-time 600 "$1" -o "$2"
    printf "%s  %s\n" "$3" "$2" | sha256sum -c -
}
if [[ ! -x "$sdkmanager" ]]; then
    fetch_checked https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip "$tmp/sdk.zip" 4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583
    unzip -q "$tmp/sdk.zip" -d "$tmp/sdk"
    rm -rf "$ANDROID_HOME/cmdline-tools/ci-15859902"
    mv "$tmp/sdk/cmdline-tools" "$ANDROID_HOME/cmdline-tools/ci-15859902"
fi
if [[ ! -x "$gradle" ]]; then
    fetch_checked https://downloads.gradle.org/distributions/gradle-8.11.1-bin.zip "$tmp/gradle.zip" f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6
    unzip -q "$tmp/gradle.zip" -d "$tmp/gradle"
    rm -rf "$tools/gradle-8.11.1"
    mv "$tmp/gradle/gradle-8.11.1" "$tools/"
fi
# O sdkmanager pode encerrar a entrada antes de yes; preservar seu código de saída.
set +o pipefail
yes | "$sdkmanager" --sdk_root="$ANDROID_HOME" --licenses >/dev/null
set -o pipefail
"$sdkmanager" --sdk_root="$ANDROID_HOME" "platform-tools" "platforms;android-36" "build-tools;35.0.0" "build-tools;36.0.0" "ndk;28.0.13004108" "cmake;3.22.1"
# Não usar segredos de assinatura de produção no build de teste.
unset REIVEX_ANDROID_KEYSTORE_PATH REIVEX_ANDROID_KEYSTORE_B64 REIVEX_ANDROID_KEYSTORE_PASSWORD REIVEX_ANDROID_KEY_ALIAS REIVEX_ANDROID_KEY_PASSWORD REIVEX_ALLOW_DEBUG_RELEASE_FOR_PR
bash scripts/verify_reivex_identity.sh
# Limitar concorrência para o runner compartilhado e manter as otimizações do APK original.
"$gradle" -p android --no-daemon --console=plain --build-cache --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process -PreivexCompactDebug=true -PreivexCompactNativeApk=true :app:assembleDebug
apk=android/app/build/outputs/apk/debug/app-debug.apk
test -s "$apk"
mkdir -p ci-output
cp "$apk" ci-output/ReiVex-debug.apk
output=ci-output/ReiVex-debug.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$output" > ci-output/apk-signing.txt
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$output" > ci-output/apk-metadata.txt
grep -Fq "package: name='com.reivex.browser'" ci-output/apk-metadata.txt
grep -Fq "application-label:'ReiVex'" ci-output/apk-metadata.txt
"$ANDROID_HOME/cmdline-tools/ci-15859902/bin/apkanalyzer" manifest print "$output" > "$tmp/manifest.xml"
bash scripts/verify_reivex_identity.sh "$tmp/manifest.xml"
unzip -Z1 "$output" > "$tmp/apk-files.txt"
grep -Fxq "lib/arm64-v8a/libreivex_fastio.so" "$tmp/apk-files.txt"
grep -Fxq "lib/arm64-v8a/libjlibtorrent.so" "$tmp/apk-files.txt"
if grep -Eq "^lib/(armeabi-v7a|x86|x86_64)/" "$tmp/apk-files.txt"; then echo "ABI inesperada no APK compacto"; exit 1; fi
printf "%s\n" "$CI_COMMIT_SHA" > ci-output/commit.txt
(cd ci-output && sha256sum ReiVex-debug.apk > SHA256SUMS.txt)
ls -lh "$output"
