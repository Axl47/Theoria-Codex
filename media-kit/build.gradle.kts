import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
}

extensions.configure<LibraryExtension> {
    namespace = "com.theoriacodex.mediakit"
    compileSdk = libs.versions.androidCompileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.androidMinSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // Moved debug-only code reads BuildConfig.DEBUG, which follows the variant :app selects.
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // Test fixtures that :app's device tests and :feature-viewer's host tests share.
    testFixtures {
        enable = true
    }

    // The stream fixture and its loopback server serve both the host tests and the device playback test.
    sourceSets {
        listOf("test", "androidTest").forEach { name ->
            getByName(name).kotlin.directories.add("src/sharedTest/kotlin")
            getByName(name).assets.directories.add("src/sharedTest/assets")
        }
    }
}

dependencies {
    implementation(project(":app-logic"))
    implementation(project(":core-domain"))
    implementation(project(":core-data"))
    implementation(project(":core-sources"))
    implementation(project(":ui-kit"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.vectordrawable.animated)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.coil.svg)
    implementation(libs.android.animation.webp) {
        exclude(group = "androidx.appcompat", module = "appcompat")
    }
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(project(":core-stubs"))
    testImplementation(testFixtures(project(":core-domain")))
    testImplementation(testFixtures(project(":core-data")))
    testImplementation(testFixtures(project(":ui-kit")))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)

    testFixturesImplementation(libs.junit)
    testFixturesImplementation(libs.androidx.media3.datasource.okhttp)
    testFixturesImplementation(libs.okhttp)
    testFixturesImplementation(libs.kotlinx.coroutines.core)
    // The Compose compiler plugin also runs on test fixtures and refuses a classpath without the runtime.
    testFixturesImplementation(platform(libs.androidx.compose.bom))
    testFixturesImplementation(libs.androidx.compose.ui)
}

tasks.withType<Test>().configureEach {
    // DurationRouteAcquisitionTest reads this from :app.
    inputs.file(rootProject.layout.projectDirectory.file("app/src/benchmarkRelease/res/raw/benchmark_loop.mp4"))
        .withPropertyName("benchmarkLoop")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Host tests also read the device tests' clips.
    inputs.dir("src/androidTest/assets").withPropertyName("deviceTestAssets").withPathSensitivity(PathSensitivity.RELATIVE)
}
