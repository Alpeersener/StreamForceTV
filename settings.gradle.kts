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
include(":app", ":core:domain", ":core:player", ":core:network", ":core:security",
        ":data:db", ":data:parser", ":data:tmdb",
        ":feature:live", ":feature:epg", ":feature:vod", ":feature:dvr")
