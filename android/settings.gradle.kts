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

rootProject.name = "govorun-lite"
include(":app", ":product-ui", ":embedded-keyboard", ":swipe-core-android", ":swipe-executorch-binding")
val androidSource = settingsDir.resolve("settings.gradle.kts").canonicalFile.parentFile
project(":embedded-keyboard").projectDir = androidSource.resolve("embedded-keyboard")
project(":swipe-core-android").projectDir = androidSource.resolve("embedded-keyboard/swipe")
project(":swipe-executorch-binding").projectDir = androidSource.resolve("embedded-keyboard/swipe/runtime")
providers.gradleProperty("govorunSettingsExtension").orNull?.let { apply(from = it) }
