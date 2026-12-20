# ReiVex

ReiVex is an Android browser with an integrated, advanced download manager. It is a separate app from ReiAnix: it has its own Android application ID (`com.reivex.browser`), private download database, preferences, and release signing configuration.

## What it does

- **Browser** — full-screen browser with multiple tabs, tab overview, and URL entry; balanced and advanced ad filtering (verification and anti-bot pages are allowed to load); smart download offers for media detected by the browser, with link, filename, size, and session information before a transfer starts. HTTP/HTTPS links can open directly in ReiVex, and shared links from other apps can be sent to the browser or the download queue.
- **Downloads** — persistent queue with pause, resume, retry, and restart; direct files, HLS, and DASH; configurable Wi-Fi use, concurrent transfers, connection parts, and buffer size. Per-link cookies and authentication details are stored encrypted with an Android Keystore key. Downloads are saved to `Download/ReiVex` by default and can use an Android folder grant when selected.
- **Torrent** — magnet/torrent downloads through the embedded libtorrent engine (jlibtorrent), integrated with the same queue.
- **Media library and player** — local media browsing and playback (Media3), including downloaded audio/video.
- **Files and remote storage** — file hub with local browsing and remote access (for example WebDAV/SFTP, read-oriented where noted in the app).
- **Nearby transfer** — send/receive files between devices on the local network.
- **Offline pages** — save pages for offline reading.
- **Backup/portability** — export and restore app data such as favorites and settings.

ReiVex does not include an online media catalog, an anime account, or the ReiAnix library or scanner. Downloaded media is kept in ReiVex's own queue and Android's Downloads storage.

Some older "workspace" surfaces (Projects, GitHub, Updates) are retired: their routes redirect to Downloads and they are not part of the current product, even though some of their code/data handling remains for compatibility. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Build

The standalone Android project is in `android/`. It uses JDK 17, Android SDK Platform 36, and Gradle 8.11.1 (there is no Gradle Wrapper in the repository yet, so use that Gradle version). Build a debug APK with:

```bash
gradle -p android --no-daemon :app:assembleDebug
```

Release signing is configured separately for ReiVex. The `REIVEX_ANDROID_*` secrets and expected certificate fingerprint belong to this repository and must be set from a ReiVex-owned signing key. ReiAnix signing secrets and key material are not used.

## CI and releases

**GitHub Actions is the canonical CI.** The workflow `.github/workflows/build_apk.yml` ("Build ReiVex Android APK") runs on pull requests, pushes to `main`, `vX.Y.Z` tags, and manual dispatch. The GitLab CI (`.gitlab-ci.yml`, `ci/gitlab/`) and CircleCI (`.circleci/`, disabled) configurations are legacy leftovers from before the migration to GitHub; they are not authoritative and must not be used to judge whether a change is validated. See [docs/CI-E-RELEASE.md](docs/CI-E-RELEASE.md) for the full policy, including the repository settings only the owner can change (branch protection/required checks).

The workflow runs the JS capture tests, the offline/smart-player/nearby script tests, the native torrent smoke suite (on every run — it fails the job if it is skipped), and the complete JVM unit-test suite before building the APK. There are currently no instrumented/UI tests, so a green PR proves compilation and JVM-level behavior, not on-device behavior; test the PR APK on a real device.

Artifact names identify the signing mode:

- **`ReiVex-pr_preview-APK-<run>`** — PR builds: release variant signed with a temporary debug key, for testing only. It does not install over a production-signed build.
- **`ReiVex-release-APK-<run>`** — `main`/tag/manual runs with all ReiVex release-signing values configured. The signing certificate SHA-256 is verified before upload, and a `SHA256SUMS.txt` is included.
- **`ReiVex-debug_preview-APK-<run>`** — only from a manual run explicitly dispatched with `allow_debug_preview=true`. Debug-signed; the key may change between runs, so in-place upgrades are not guaranteed.

**A push to `main` or a release tag without the signing values fails the workflow.** It never silently produces a debug APK. Partially configured signing and a wrong certificate fingerprint are also errors.

Pushing a `vX.Y.Z` tag additionally publishes a GitHub Release with the signed APK and `SHA256SUMS.txt`, so delivered versions remain downloadable after Actions artifacts expire. Record user-visible changes in [CHANGELOG.md](CHANGELOG.md) when tagging.

To enable stable release APKs, configure these secrets in **ReiVex → Settings → Secrets and variables → Actions → Repository secrets**:

1. `REIVEX_ANDROID_KEYSTORE_B64` — base64 of a dedicated ReiVex release keystore file.
2. `REIVEX_ANDROID_KEYSTORE_PASSWORD` — keystore password.
3. `REIVEX_ANDROID_KEY_PASSWORD` — key password.
4. `REIVEX_ANDROID_KEY_ALIAS` — alias in that keystore.

Set the repository **variable** `REIVEX_ANDROID_EXPECTED_CERT_SHA256` to the SHA-256 certificate fingerprint for the same alias. Protect and back up the keystore and passwords; the original signing key is needed for future updates. Do not commit secrets or private keystores. ReiVex must use its own signing configuration, independent of ReiAnix.

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — current architecture (kept up to date).
- [docs/CI-E-RELEASE.md](docs/CI-E-RELEASE.md) — CI/release policy and owner-only GitHub settings.
- [docs/README.md](docs/README.md) — index separating current docs from historical records (`docs/qa/` and older plans are historical; do not treat them as proof of current behavior).
- [CHANGELOG.md](CHANGELOG.md) — release history.

Repository history note: history before the GitHub migration (PR #48, December 2026) was imported from the previous hosting/product line; commit messages and PR numbers from that period do not describe decisions of the current ReiVex line.

## License

ReiVex uses the Apache License 2.0. See [LICENSE](LICENSE). Third-party components and their licenses are listed in [NOTICE](NOTICE).
