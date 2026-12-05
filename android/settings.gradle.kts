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
rootProject.name = "SmartChannel"
include(":app")
include(":remote")   // the phone companion app
include(":desktop")  // the computer version (Windows, Mac, Linux, Steam Deck)
