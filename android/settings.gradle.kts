pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { maven { url = uri("https://dl.frostwire.com/maven") } }
            filter { includeModule("com.frostwire", "jlibtorrent-android") }
        }
    }
}
rootProject.name = "ReiVexNative"
include(":app")

include(":browser-filter")
