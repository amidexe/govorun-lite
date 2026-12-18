import com.android.build.api.artifact.SingleArtifact
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Without a signing file, release builds are unsigned.
val externalSigningProperties = providers.environmentVariable("GOVORUN_SIGNING_PROPERTIES_FILE").orNull
val signingPropertiesFile = externalSigningProperties?.let { file(it) }
    ?: rootProject.file("keystore.properties")
require(externalSigningProperties == null || signingPropertiesFile.isFile) {
    "Explicit release signing properties are unavailable"
}
val keystoreProps = Properties().apply {
    if (signingPropertiesFile.isFile) signingPropertiesFile.inputStream().use { load(it) }
}

val localBuildProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) load(f.inputStream())
}

// Service URLs are optional for a local build.
fun publicBuildUrl(name: String): String = providers.gradleProperty(name)
    .orElse(localBuildProps.getProperty(name, ""))
    .get()
    .trim()
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

val accountApiUrl = publicBuildUrl("GOVORUN_ACCOUNT_API_URL")
val notificationsApiUrl = publicBuildUrl("GOVORUN_NOTIFICATIONS_API_URL").ifBlank { accountApiUrl }
val officialStylesApiUrl = publicBuildUrl("GOVORUN_OFFICIAL_STYLES_API_URL")
val billingDemoEnabled = providers.gradleProperty("GOVORUN_BILLING_DEMO_ENABLED")
    .orElse(localBuildProps.getProperty("GOVORUN_BILLING_DEMO_ENABLED", "false"))
    .get().toBooleanStrictOrNull() ?: false
val buildId = providers.gradleProperty("GOVORUN_BUILD_ID")
    .orElse(providers.environmentVariable("GOVORUN_BUILD_ID"))
    .orNull
    ?.trim()
    ?.takeIf(String::isNotEmpty)
    ?: DateTimeFormatter.ofPattern("yyyyMMdd.HHmm'Z'")
        .withZone(ZoneOffset.UTC)
        .format(Instant.now())
require(Regex("^[0-9]{8}\\.[0-9]{4}Z$").matches(buildId)) {
    "GOVORUN_BUILD_ID must use the UTC format yyyyMMdd.HHmmZ"
}

val publicReleaseRequested = gradle.startParameter.taskNames.any {
    it.substringAfterLast(':').let { task -> task == "assembleRelease" || task == "bundleRelease" }
}
require(!(billingDemoEnabled && publicReleaseRequested)) {
    "The local billing demo must be disabled in a public release build"
}

android {
    sourceSets.getByName("main").java.srcDir(project.buildFile.canonicalFile.parentFile.resolve("../../shared/schema/kotlin"))
    namespace = "com.govorun.lite"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }


    defaultConfig {
        applicationId = "com.govorun.lite"
        minSdk = 31
        targetSdk = 35
        versionCode = 566
        versionName = "2.2.112"
        buildConfigField("String", "BUILD_ID", "\"$buildId\"")
        buildConfigField("String", "ACCOUNT_API_URL", "\"$accountApiUrl\"")
        buildConfigField("String", "NOTIFICATIONS_API_URL", "\"$notificationsApiUrl\"")
        buildConfigField("String", "TBANK_RETURN_SCHEME", "\"govorun\"")
        buildConfigField("String", "ACCOUNT_RETURN_SCHEME", "\"govorun\"")
        buildConfigField("String", "BILLING_BROWSER_PACKAGE", "\"\"")
        buildConfigField("String", "OFFICIAL_STYLES_API_URL", "\"$officialStylesApiUrl\"")
        buildConfigField("boolean", "BILLING_DEMO_ENABLED", billingDemoEnabled.toString())
        buildConfigField("String", "KEYBOARD_TEST_UPDATE_FEED", "\"\"")
        manifestPlaceholders["govorunApplicationClass"] = "com.govorun.lite.keyboard.EmbeddedKeyboardApp"
        manifestPlaceholders["govorunAppLabel"] = "@string/app_name"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            // Default Android debug signing.
            buildConfigField("boolean", "FORCE_ACCESSIBILITY_FALLBACK", "false")
        }

        release {
            buildConfigField("boolean", "FORCE_ACCESSIBILITY_FALLBACK", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }

    }

    buildFeatures {
        buildConfig = true
        aidl = true
        compose = true
    }

    // Bundled GigaAM .onnx files are already highly-compressed tensor data;
    // compressing them in the APK adds ~5% at best and forces a full unpack
    // to /data/app_extracted on install. Skipping compression lets the PM
    // store them uncompressed and means our filesDir copy can use plain
    // buffered IO without extra decompression.
    // Both pinned AARs ship the identical ARM64 ONNX Runtime (verified by the downloader).
    packaging.jniLibs.pickFirsts += "lib/arm64-v8a/libonnxruntime.so"
    // The local prefix model selects its CPU backend from nativeLibraryDir.
    packaging.jniLibs.useLegacyPackaging = true
    androidResources {
        noCompress += listOf("onnx", "rup", "ctxrank", "cws")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}


kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

val execuTorchArchive: File by rootProject.extra

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(project(":embedded-keyboard"))
    implementation(files(execuTorchArchive))
    implementation(platform("com.google.firebase:firebase-bom:34.18.0"))
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation(project(":product-ui"))
    implementation(platform("androidx.compose:compose-bom:${providers.gradleProperty("govorunComposeBom").get()}"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("com.adamglin:phosphor-icon:1.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    // sherpa-onnx v2.0.3: Silero VAD, sharing ONNX Runtime 1.28.2 with GigaAM v4.
    // AAR must be present at app/libs/sherpa-onnx.aar — see scripts/download-sherpa-onnx.sh.
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
}

val appSource = project.buildFile.canonicalFile.parentFile.resolve("src")
val bundledVoiceAssets = listOf(
    "silero_vad.onnx",
    "models/gigaam-v4/encoder.int8.onnx",
    "models/gigaam-v4/decoder.onnx",
    "models/gigaam-v4/tokens.txt",
).associateWith { appSource.resolve("main/assets/$it") }
val checkVoiceAssets by tasks.registering {
    doLast {
        val missing = bundledVoiceAssets.filterValues { !it.isFile || it.length() == 0L }.keys
        check(missing.isEmpty()) {
            "Missing bundled voice assets: ${missing.joinToString()}. Run android/scripts/download-model.sh."
        }
    }
}
tasks.named("preBuild") { dependsOn(checkVoiceAssets) }
androidComponents.onVariants { variant ->
    val variantName = variant.name.replaceFirstChar(Char::uppercaseChar)
    val apkDirectory = variant.artifacts.get(SingleArtifact.APK)
    val verifyVoiceApk = tasks.register("verify${variantName}VoiceApk") {
        inputs.dir(apkDirectory)
        inputs.files(bundledVoiceAssets.values)
        doLast {
            val apks = apkDirectory.get().asFile.listFiles { file -> file.extension == "apk" }.orEmpty()
            check(apks.isNotEmpty()) { "No APK available to verify for $variantName" }
            apks.forEach { apk ->
                ZipFile(apk).use { archive ->
                    val invalid = bundledVoiceAssets.filter { (path, source) ->
                        val packaged = archive.getEntry("assets/$path")
                        packaged == null || packaged.size == 0L || packaged.size != source.length()
                    }.keys
                    check(invalid.isEmpty()) {
                        "${apk.name} has missing or incomplete dictation assets: ${invalid.joinToString()}"
                    }
                }
            }
        }
    }
    tasks.matching { it.name == "assemble$variantName" }.configureEach { dependsOn(verifyVoiceApk) }
}

// Optional build customization supplied explicitly by the caller.
providers.gradleProperty("govorunBuildExtension").orNull?.let { apply(from = it) }
android.buildTypes.configureEach {
    val sources = android.sourceSets.getByName(name)
    sources.java.srcDir(appSource.resolve("microphone/java"))
    sources.java.srcDir(appSource.resolve("standardUpdates/java"))
}
apply(from = rootProject.file("settings.gradle.kts").canonicalFile.parentFile.resolve("app/firebase.gradle"))
apply(from = rootProject.file("settings.gradle.kts").canonicalFile.parentFile.resolve("app/shared-business.gradle"))
