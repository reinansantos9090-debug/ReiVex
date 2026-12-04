pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // This JVM-only artifact received repeat HTTP 429 responses in Actions.
        // Use the byte-identical Central mirror for this exact artifact only.
        exclusiveContent {
            forRepository { maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") } }
            filter { includeVersion("org.robolectric", "nativeruntime-dist-compat", "1.0.16") }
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
