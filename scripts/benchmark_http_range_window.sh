#!/usr/bin/env bash
# Run the real Kotlin range readers and schedulers in JVM tests on loopback.
# Uses the repository's usual JDK 17, Android SDK 36, and Gradle 8.11.1 setup.
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
REIVEX_HTTP_RANGE_BENCHMARK=1 "${GRADLE:-gradle}" -p "$root/android" --no-daemon \
    :app:testDebugUnitTest --rerun --info \
    --tests 'com.reivex.browser.downloads.DownloadRangeWindowTest.benchmarkLoopback'
