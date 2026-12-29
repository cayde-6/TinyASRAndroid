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
rootProject.name = "TinyASRAndroid"
include(":tinyasr")

// Benchmark is opt-in and never changes the library's normal release or test build.
if (providers.gradleProperty("benchmarkEnabled").isPresent) {
    include(":benchmark")
}
