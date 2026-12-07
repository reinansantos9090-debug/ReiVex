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
missing=()
for cmd in curl unzip python3 git; do
    command -v "$cmd" >/dev/null || missing+=("$cmd")
done
if ! test -s /etc/ssl/certs/ca-certificates.crt; then missing+=(ca-certificates); fi
if (( ${#missing[@]} )); then
    apt=()
    (( EUID == 0 )) || apt=(sudo)
    "${apt[@]}" apt-get update -qq
    "${apt[@]}" env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "${missing[@]}"
fi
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
tasks=()
if [[ "${REIVEX_CI_TEST:-0}" == 1 ]]; then
    node --test android/app/src/test/js/*.test.cjs
    node scripts/test-offline-local-link-reread.mjs
    node scripts/test-smart-player-capture.mjs
    PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p test_reivex_nearby.py
    # Match the native host library used by the existing GitHub PR checks.
    fetch_checked 'https://dl.frostwire.com/maven/com/frostwire/jlibtorrent-linux-x86_64/2.1.3.0/jlibtorrent-linux-x86_64-2.1.3.0.jar' \
        "$tmp/torrent.jar" dfda2239ce76fea8aa9eb3bc7e8574b9dceef9d4f573e3f08b50dec2fd50d094
    unzip -jo "$tmp/torrent.jar" lib/x86_64/libjlibtorrent.so -d "$tmp"
    export LD_LIBRARY_PATH="$tmp${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
    # Some hosts return zero from ldd even when a dependency/version is missing.
    if ! native_links="$(ldd "$tmp/libjlibtorrent.so" 2>&1)" || grep -Fq 'not found' <<< "$native_links"; then
        printf 'Dependências incompatíveis no jlibtorrent Linux de teste (%s):\n%s\n' \
            "$(getconf GNU_LIBC_VERSION)" "$native_links" >&2
        exit 1
    fi
    export REIVEX_TORRENT_SMOKE=1 REIVEX_TORRENT_LOOPBACK=1
    tasks+=(:app:testDebugUnitTest)
fi
# Limitar concorrência para o runner compartilhado e manter as otimizações do APK original.
"$gradle" -p android --no-daemon --console=plain --build-cache --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process -PreivexCompactDebug=true -PreivexCompactNativeApk=true :app:assembleDebug "${tasks[@]}"
if [[ "${REIVEX_CI_TEST:-0}" == 1 ]]; then
    python3 - <<'PYTEST'
from pathlib import Path
from xml.etree import ElementTree

reports = Path("android/app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")
tests = skipped = failures = errors = 0
for report in reports:
    suite = ElementTree.parse(report).getroot()
    tests += int(suite.get("tests", "0"))
    skipped += int(suite.get("skipped", "0"))
    failures += int(suite.get("failures", "0"))
    errors += int(suite.get("errors", "0"))
if tests <= skipped or failures or errors:
    raise SystemExit(f"Relatório JVM inválido: {tests=} {skipped=} {failures=} {errors=}")
print(f"JVM: {tests - skipped} passaram; {skipped} ignorados.")
PYTEST
fi
apk=android/app/build/outputs/apk/debug/app-debug.apk
test -s "$apk"
stage="$tmp/validated-apk"
mkdir "$stage"
output="$stage/ReiVex-debug.apk"
cp "$apk" "$output"
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$output" > "$stage"/apk-signing.txt
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$output" > "$stage"/apk-metadata.txt
grep -Fq "package: name='com.reivex.browser'" "$stage/apk-metadata.txt"
grep -Fq "application-label:'ReiVex'" "$stage/apk-metadata.txt"
"$ANDROID_HOME/cmdline-tools/ci-15859902/bin/apkanalyzer" manifest print "$output" > "$tmp/manifest.xml"
bash scripts/verify_reivex_identity.sh "$tmp/manifest.xml"
unzip -Z1 "$output" > "$tmp/apk-files.txt"
for lib in libreivex_fastio.so libjlibtorrent.so libadblock-client.so libffmpegkit.so libffmpegkit_abidetect.so libavcodec.so libavdevice.so libavfilter.so libavformat.so libavutil.so libswresample.so libswscale.so libc++_shared.so; do
    grep -Fxq "lib/arm64-v8a/$lib" "$tmp/apk-files.txt" || { echo "Biblioteca ARM64 ausente: $lib"; exit 1; }
done
if grep -Eq "^lib/(armeabi-v7a|x86|x86_64)/" "$tmp/apk-files.txt"; then echo "ABI inesperada no APK compacto"; exit 1; fi
printf "%s\n" "$CI_COMMIT_SHA" > "$stage"/commit.txt
(cd "$stage" && sha256sum ReiVex-debug.apk > SHA256SUMS.txt)
mkdir -p ci-output
mv "$stage"/* ci-output/
ls -lh ci-output/ReiVex-debug.apk
