plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.reivex.browser"
    compileSdk = 36
    // Match the native ad blocker module so AGP can strip non-runtime DWARF
    // debug symbols from packaged .so files, instead of copying them intact.
    ndkVersion = "28.0.13004108"

    buildFeatures {
        buildConfig = true
        compose = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    // GitHub-distributed APKs opt into ZIP-compressed native libraries to
    // minimize download size. Local builds and future app bundles retain the
    // default direct-load packaging (smaller installed storage footprint).
    // Android extracts these libraries at install time; codecs are unchanged.
    packaging {
        // Desktop OSGi metadata from JSch and jspecify is not used by Android.
        // Their license assets and versioned classes are preserved.
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        jniLibs {
            useLegacyPackaging = providers.gradleProperty("reivexCompactNativeApk")
                .orNull == "true"
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    defaultConfig {
        // Only a public GitHub App Client ID may be included in the APK.
        val githubClientId = providers.gradleProperty("reivexGithubAppClientId")
            .orElse(providers.environmentVariable("REIVEX_GITHUB_APP_CLIENT_ID"))
            .orNull.orEmpty().trim()
        require(githubClientId.isEmpty() || (
            githubClientId.length in 4..128 &&
                githubClientId.matches(Regex("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)?")) &&
                !githubClientId.matches(Regex("(?i)(?:gh[pousr]_|github_pat_).*|[0-9a-f]{40}"))
            )) { "Configure apenas o Client ID público da GitHub App. Não forneça tokens nem segredos." }
        buildConfigField("String", "REIVEX_GITHUB_APP_CLIENT_ID", "\"$githubClientId\"")
        val diagnosticCommit = providers.environmentVariable("CI_COMMIT_SHA")
            .orElse(providers.environmentVariable("GITHUB_SHA"))
            .orNull?.takeIf { it.matches(Regex("[0-9a-fA-F]{40}")) } ?: "unknown"
        buildConfigField("String", "REIVEX_BUILD_COMMIT", "\"$diagnosticCommit\"")
        applicationId = "com.reivex.browser"
        minSdk = 24
        targetSdk = 36
        versionCode = providers.gradleProperty("reivexBuildNumber").orNull?.toIntOrNull()?.takeIf { it >= 2 } ?: 2
        versionName = providers.gradleProperty("reivexBuildVersion").orNull?.takeIf { it.isNotBlank() } ?: "0.2.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        create("ciRelease") {
            val keystorePath = System.getenv("REIVEX_ANDROID_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("REIVEX_ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("REIVEX_ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("REIVEX_ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Emulator-only smoke build; ordinary Debug and every Release stay arm64.
            ndk {
                abiFilters += if (providers.gradleProperty("reivexQaX86").orNull == "true") "x86_64" else "arm64-v8a"
            }
            // Compact GitHub preview, while retaining an unminified local
            // Android Studio debug build for readable stack traces.
            if (providers.gradleProperty("reivexCompactDebug").orNull == "true") {
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro",
                    "sftp-proguard-rules.pro"
                )
            }
        }
        getByName("release") {
            ndk { abiFilters += "arm64-v8a" }
            // R8 removes unreachable Compose/AndroidX code and app resources.
            // Native FFmpeg and browser filtering are retained.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "sftp-proguard-rules.pro"
            )
            // Release APKs must never silently inherit a changing debug key.
            // Only PR preview artifacts opt in to debug signing explicitly.
            signingConfig = when {
                !System.getenv("REIVEX_ANDROID_KEYSTORE_PATH").isNullOrBlank() ->
                    signingConfigs.getByName("ciRelease")
                System.getenv("REIVEX_ALLOW_DEBUG_RELEASE_FOR_PR") == "true" &&
                    System.getenv("GITHUB_EVENT_NAME") == "pull_request" ->
                    signingConfigs.getByName("debug")
                else -> null // Local release without a key remains unsigned, not debug-signed.
            }
        }
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":browser-filter"))
    implementation("com.frostwire:jlibtorrent-android:2.1.3.0@aar")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.webkit:webkit:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    // Match the version already used by the downloader and its remux pipeline.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-transformer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-effect:1.11.1")
    // Native FFmpeg/JNI for copy-only remux, using the minimal LGPL variant.
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-min:8.1.9")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    // Maintained SSH client for explicitly pinned, read-only SFTP.
    implementation("com.github.mwiede:jsch:2.28.9")
    implementation("org.apache.commons:commons-compress:1.28.0")
    // Pure-Java brotli decoder: some CDNs send Content-Encoding: br for
    // HLS segments despite Accept-Encoding: identity.
    implementation("org.brotli:dec:0.1.2")
    implementation("com.google.zxing:core:3.5.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

// Host libtorrent cannot be loaded by plain JVM tests and Robolectric's sandbox
// in the same JVM. GitLab partitions only the two suites that use both.
val nativeTestPartition = providers.gradleProperty("reivexNativeTestPartition").orNull
val nativeRobolectricSuites = listOf(
    "com.reivex.browser.torrent.TorrentMagnetSelectionQueueTest",
    "com.reivex.browser.torrent.TorrentPreviewCacheQueueTest",
)
require(nativeTestPartition == null || nativeTestPartition in setOf("regular", "robolectric"))

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    if (name == "testDebugUnitTest") {
        when (nativeTestPartition) {
            "regular" -> filter { nativeRobolectricSuites.forEach { excludeTestsMatching(it) } }
            "robolectric" -> {
                filter { nativeRobolectricSuites.forEach { includeTestsMatching(it) } }
                forkEvery = 1L
            }
        }
    }
}

// Keep the failing assertion and stack trace in CI, not just the test name.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    // Fetch instrumented test SDKs from Apache Maven's documented Central endpoint.
    // Robolectric resolves its Android SDK test fixtures separately from Gradle.
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
