import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signing inputs stay outside source for private delivery. Source builds may
// omit them and produce an unsigned release, while an explicit path must exist.
val externalSigningProperties = providers.environmentVariable("GOVORUN_SIGNING_PROPERTIES_FILE").orNull
val signingPropertiesFile = externalSigningProperties?.let { file(it) }
    ?: rootProject.file("keystore.properties")
require(externalSigningProperties == null || signingPropertiesFile.isFile) {
    "Explicit release signing properties are unavailable"
}
val keystoreProps = Properties().apply {
    if (signingPropertiesFile.isFile) signingPropertiesFile.inputStream().use { load(it) }
}

// Optional machine-local settings for closed test builds. local.properties
// is gitignored and contains only public Govorun service origins. Explicit
// -P values still take precedence.
val localBuildProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) load(f.inputStream())
}

// Public origins for the account/statistics service and the isolated official
// styles service. These are routing configuration, not secrets. Empty values
// keep source builds fully local and hide account-only UI until a closed-test
// build explicitly supplies the endpoints.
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
val keyboardTestVersionCode = providers.gradleProperty("govorunKeyboardTestVersionCode").orNull?.let { raw ->
    requireNotNull(raw.toIntOrNull()?.takeIf { it in 1..2_100_000_000 }) {
        "Invalid keyboard-test version code"
    }
}

val keyboardTestFeed = providers.gradleProperty("govorunKeyboardTestFeed")
    .orElse(providers.environmentVariable("GOVORUN_KEYBOARD_TEST_UPDATE_FEED")).orNull?.trim().orEmpty()
val keyboardBetaFeed = providers.gradleProperty("govorunKeyboardBetaUpdateFeed").orNull?.trim().orEmpty()
listOf(keyboardTestFeed, keyboardBetaFeed).filter(String::isNotEmpty).forEach { feed ->
    val uri = URI(feed)
    require(uri.scheme == "https" && uri.rawAuthority == "govorun.club" &&
        !uri.rawPath.isNullOrEmpty() && uri.rawFragment == null && uri.rawQuery == null) {
        "Keyboard-test feed must be HTTPS on govorun.club"
    }
}
require(keyboardBetaFeed.isEmpty() ||
    Regex("https://govorun\\.club/_updates/[0-9a-f]+/android/index\\.html").matches(keyboardBetaFeed)) {
    "The beta feed must be the private Android download page"
}

require(Regex("^[0-9]{8}\\.[0-9]{4}Z$").matches(buildId)) {
    "GOVORUN_BUILD_ID must use the UTC format yyyyMMdd.HHmmZ"
}

val publicReleaseRequested = gradle.startParameter.taskNames.any {
    it.substringAfterLast(':').let { task -> task == "assembleRelease" || task == "bundleRelease" }
}
require(!publicReleaseRequested || (keyboardTestVersionCode == null && keyboardTestFeed.isEmpty()))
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
        versionCode = 511
        keyboardTestVersionCode?.let { versionCode = it }
        versionName = "2.2.57"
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
            if (keyboardTestFeed.isNotEmpty()) {
                buildConfigField("String", "KEYBOARD_TEST_UPDATE_FEED", "\"$keyboardTestFeed\"")
            }
            // Default Android debug signing.
            buildConfigField("boolean", "FORCE_ACCESSIBILITY_FALLBACK", "false")
        }

        release {
            if (keyboardBetaFeed.isNotEmpty()) {
                buildConfigField("String", "KEYBOARD_TEST_UPDATE_FEED", "\"$keyboardBetaFeed\"")
            }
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
    androidResources {
        noCompress += listOf("onnx", "rup")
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

// Optional build customization supplied explicitly by the caller.
providers.gradleProperty("govorunBuildExtension").orNull?.let { apply(from = it) }
val appSource = project.buildFile.canonicalFile.parentFile.resolve("src")
val updateSources = providers.gradleProperty("govorunUpdateSources").orNull?.let { file(it) }
android.buildTypes.configureEach {
    val includesUpdater = (name == "debug" && keyboardTestFeed.isNotEmpty()) ||
        (name == "release" && keyboardBetaFeed.isNotEmpty())
    val sources = android.sourceSets.getByName(name)
    sources.java.srcDir(appSource.resolve("microphone/java"))
    if (includesUpdater) {
        val updates = requireNotNull(updateSources) { "Set govorunUpdateSources for this distribution" }
        sources.java.srcDir(updates.resolve("java"))
        sources.res.srcDir(updates.resolve("res"))
        sources.manifest.srcFile(updates.resolve("AndroidManifest.xml"))
    } else {
        sources.java.srcDir(appSource.resolve("standardUpdates/java"))
    }
}
apply(from = rootProject.file("settings.gradle.kts").canonicalFile.parentFile.resolve("app/firebase.gradle"))
apply(from = rootProject.file("settings.gradle.kts").canonicalFile.parentFile.resolve("app/shared-business.gradle"))
