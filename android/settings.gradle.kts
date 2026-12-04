pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // The test artifacts returned HTTP 429 from Maven Central in Actions.
        // Use its documented mirror for these test groups. Other groups
        // keep their original repositories and all versions remain pinned.
        exclusiveContent {
            forRepository { maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") } }
            filter {
                includeGroup("junit")
                includeGroup("org.hamcrest")
                includeGroup("org.robolectric")
                // Pin the archive containing the local TLS certificate builder to the same mirror.
                includeVersion("com.squareup.okhttp3", "okhttp-tls", "4.12.0")
                // Robolectric's pinned transitive modules also returned 429.
                includeVersion("org.bouncycastle", "bcprov-jdk18on", "1.78.1")
                includeVersion("com.google.auto.value", "auto-value-annotations", "1.11.0")
                includeVersion("com.almworks.sqlite4java", "sqlite4java", "1.0.392")
                includeVersion("com.ibm.icu", "icu4j", "75.1")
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
