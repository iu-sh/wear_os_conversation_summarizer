plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.iush.cadence"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.iush.cadence"
        minSdk = 31
        targetSdk = 36
        versionCode = 3
        versionName = "0.2.0-alpha"
    }
    sourceSets["main"].java.srcDir("../shared/src/main/java")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
    implementation("com.google.android.gms:play-services-auth:21.5.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

// Opt-in JVM rendering of documentation screens from fictional, test-only data.
// No gallery fixture, activity or renderer dependency in normal APK builds.
if (providers.gradleProperty("cadenceGallery").isPresent) {
    android {
        sourceSets["test"].java.srcDir("src/galleryTest/java")
        testOptions.unitTests.isIncludeAndroidResources = true
    }
    dependencies {
        testImplementation("org.robolectric:robolectric:4.16.1")
        testImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
        testImplementation("androidx.compose.ui:ui-test-junit4")
        debugImplementation("androidx.compose.ui:ui-test-manifest")
    }
}
