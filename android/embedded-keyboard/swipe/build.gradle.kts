import com.android.build.api.dsl.AndroidSourceSet
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

val ndkRevision = "28.2.13676358"

val decoderAssetsDirectory = layout.buildDirectory.dir("generated/decoder-license/assets")
val decoderLicenseAssets = tasks.register<Sync>("prepareDecoderLicenseAssets") {
    from("native/LICENSE") {
        into("licenses/swipe-ru")
        rename { "DECODER-LICENSE.txt" }
    }
    into(decoderAssetsDirectory)
}

android {
    val androidSources: NamedDomainObjectContainer<out AndroidSourceSet> = sourceSets
    androidSources.getByName("main").assets.srcDir(decoderAssetsDirectory)
    namespace = "ru.govorun.swipecore"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += "arm64-v8a" }
    }
    ndkVersion = ndkRevision
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named("preBuild") { dependsOn(decoderLicenseAssets) }

abstract class BuildSwipeDecoder @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:Internal
    abstract val source: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rustFiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val builder: RegularFileProperty

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val sdk: DirectoryProperty

    @get:LocalState
    abstract val cargoTarget: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        execOperations.exec {
            commandLine(
                "python3", builder.get().asFile, "--source", source.get().asFile,
                "--sdk", sdk.get().asFile, "--ndk", ndkVersion.get(),
                "--target-dir", cargoTarget.get().asFile, "--output", output.get().asFile,
            )
        }
    }
}

val buildSwipeDecoder by tasks.registering(BuildSwipeDecoder::class) {
    source.set(layout.projectDirectory.dir("native"))
    rustFiles.from(fileTree("native") { include("Cargo.toml", "Cargo.lock", "LICENSE", "src/**/*.rs") })
    rustFiles.from("data/swipe-ru/words.dat", "data/swipe-ru/beam.dat", "data/swipe-ru/context-neural.dat")
    builder.set(layout.projectDirectory.file("build_native.py"))
    sdk.set(androidComponents.sdkComponents.sdkDirectory)
    ndkVersion.set(ndkRevision)
    cargoTarget.set(layout.buildDirectory.dir("cargo"))
    output.set(layout.buildDirectory.dir("generated/swipe/jniLibs"))
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildSwipeDecoder, BuildSwipeDecoder::output)
}

val execuTorchArchive: File by rootProject.extra

dependencies {
    implementation(project(":swipe-executorch-binding"))
    compileOnly(files(execuTorchArchive))
    implementation("com.facebook.fbjni:fbjni:0.7.0")
    implementation("com.facebook.soloader:nativeloader:0.10.5")
    implementation("androidx.core:core-ktx:1.13.1")
}
