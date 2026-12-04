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
