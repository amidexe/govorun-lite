import com.android.build.api.dsl.AndroidSourceSet

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keyboardAssets = file("swipe/data")
val importedAssets = layout.buildDirectory.dir("imported/keyboard/assets")
val localAssets = file("src/main/assets")
val importKeyboardAssets by tasks.registering(Sync::class) {
    duplicatesStrategy = DuplicatesStrategy.FAIL
    val swipeDictionaryCredit = file("swipe/dictionary-attribution.txt")
    inputs.file(swipeDictionaryCredit)
    from(keyboardAssets) {
        exclude("licenses/swipe-ru/DECODER-MIT-LICENSE", "licenses/swipe-ru/DECODER-LICENSE.txt")
    }
    from(localAssets.resolve("licenses/russian-suggestions/NOTICE.txt")) {
        into("keyboard")
        rename { "russian-suggestions-NOTICE.txt" }
    }
    from(swipeDictionaryCredit) {
        into("swipe-ru")
        rename { "ATTRIBUTION.txt" }
    }
    from(localAssets) {
        filteringCharset = "UTF-8"
        filesMatching("licenses/swipe-ru/NOTICE.txt") {
            filter(mapOf("prepend" to swipeDictionaryCredit), org.apache.tools.ant.filters.ConcatFilter::class.java)
        }
    }
    into(importedAssets)
}

android {
    namespace = "ru.govorun.keyboard"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 31
        consumerProguardFiles("jni-rules.pro")
        buildConfigField("boolean", "EMBEDDED", "true")
    }
    buildFeatures { buildConfig = true; compose = true }
    val androidSources: NamedDomainObjectContainer<out AndroidSourceSet> = sourceSets
    androidSources.getByName("main").apply {
        assets.setSrcDirs(listOf(importedAssets.get().asFile))
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named("preBuild") {
    dependsOn(importKeyboardAssets)
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(project(":product-ui"))
    implementation("com.adamglin:phosphor-icon:1.0.0")
    implementation(project(":swipe-core-android"))
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("androidx.recyclerview:recyclerview:1.1.0") {
        exclude(group = "androidx.customview", module = "customview")
    }
    implementation("androidx.customview:customview:1.1.0")
    implementation(platform("androidx.compose:compose-bom:${providers.gradleProperty("govorunComposeBom").get()}"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
}
