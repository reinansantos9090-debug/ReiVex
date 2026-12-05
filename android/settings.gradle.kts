pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Route selected artifacts affected by Maven Central HTTP 429 in Actions
        // through the documented mirror. Keep other repositories and versions unchanged.
        exclusiveContent {
            forRepository { maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") } }
            filter {
                includeGroup("junit")
                includeGroup("org.hamcrest")
                includeGroup("org.robolectric")
                // Pin the archive containing the local TLS certificate builder to the same mirror.
                includeVersion("com.squareup.okhttp3", "okhttp-tls", "4.12.0")
                // ZXing core resolves its matching parent POM during dependency resolution.
                includeVersion("com.google.zxing", "core", "3.5.4")
                includeVersion("com.google.zxing", "zxing-parent", "3.5.4")
                // Robolectric's pinned transitive modules also returned 429.
                includeVersion("org.bouncycastle", "bcprov-jdk18on", "1.78.1")
                includeVersion("com.google.auto.value", "auto-value-annotations", "1.11.0")
                includeVersion("com.almworks.sqlite4java", "sqlite4java", "1.0.392")
                includeVersion("com.ibm.icu", "icu4j", "75.1")
                // Parent POMs must use the same mirror, otherwise Gradle still contacts
                // Maven Central and fails with HTTP 429 while parsing these modules.
                includeVersion("com.google.auto.value", "auto-value-parent", "1.11.0")
                includeVersion("org.sonatype.oss", "oss-parent", "4")
                includeVersion("com.ibm.icu", "icu4j-root", "75.1")
            }
        }
        exclusiveContent {
            forRepository { maven { url = uri("https://dl.frostwire.com/maven") } }
            filter { includeModule("com.frostwire", "jlibtorrent-android") }
        }
    }
}
rootProject.name = "ReiVexNative"
include(":app")

include(":browser-filter")
