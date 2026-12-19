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

rootProject.name = "Irohaco"

include(":app")
include(":benchmark")
include(":core:domain")
include(":core:contracts")
include(":core:application")
include(":core:database")
include(":core:designsystem")
include(":feature:timeline")
include(":infrastructure:android-media")
include(":infrastructure:preferences")
include(":infrastructure:local-ai")
include(":infrastructure:remote-ai")
include(":infrastructure:backup")
include(":infrastructure:cloud")
include(":feature:settings")

// Every module lives under src/. The parents (:core, :feature, ...) need it too, or Gradle looks for them in the root.
fun ProjectDescriptor.placeUnder(directory: File) {
    projectDir = directory.resolve(name)
    children.forEach { it.placeUnder(projectDir) }
}
rootProject.children.forEach { it.placeUnder(file("src")) }
