plugins {
    id("com.android.application") version "9.3.1" apply false
    id("com.android.library") version "9.3.1" apply false
    id("com.android.test") version "9.3.1" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

findProject(":swipe-core-android")?.layout?.buildDirectory?.set(
    layout.buildDirectory.dir("embedded-swipe-core"),
)

// Android libraries compile against this archive. The application packages it once.
findProject(":swipe-executorch-binding")?.let { binding ->
    extra["execuTorchArchive"] = binding.file("executorch-android-arm64.aar")
}
