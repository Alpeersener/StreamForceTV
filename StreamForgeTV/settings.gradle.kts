pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "StreamForgeTV"
include(":app")
include(":core:domain")
include(":core:player")
include(":core:network")
include(":core:security")
include(":data:db")
include(":data:parser")
include(":data:tmdb")
include(":feature:live")
include(":feature:epg")
include(":feature:vod")
include(":feature:dvr")
