@file:OptIn(ExperimentalRoborazziApi::class)

import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import java.util.Properties


plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.aboutlibraries.android)
}

// The licenses of every library in the app, as res/raw/aboutlibraries (ADR-0033). The build fetches the SPDX texts
// of those licenses; the app itself fetches nothing.
aboutLibraries {
    offlineMode = false
    collect {
        // Texts SPDX does not have, such as the Bouncy Castle licence the library asks to ship along.
        configPath = file("aboutlibraries")
    }
}

// Each cloud service's OAuth client ID, from local.properties so it stays out of the repository (ADR-0035).
// A service without one is left out of the app; docs/android/CLOUD_APP_REGISTRATION.md says how to get them.
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}
fun cloudClientId(name: String) = "\"" + localProperties.getProperty("irohaco.cloud.$name.clientId", "") + "\""

android {
    namespace = "dev.irohaco"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.irohaco"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "PCLOUD_CLIENT_ID", cloudClientId("pcloud"))
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", cloudClientId("googleDrive"))
        buildConfigField("String", "DROPBOX_CLIENT_ID", cloudClientId("dropbox"))
        buildConfigField("String", "ONEDRIVE_CLIENT_ID", cloudClientId("onedrive"))
    }
    buildTypes {
        // For judging speed on a device: Compose runs several times slower in a debuggable build (M1-34).
        // Same id and key as debug, so it installs over it and keeps the data.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isDebuggable = false
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Lists the app under the system's per-app language settings (values = en, values-ja = ja).
    androidResources {
        generateLocaleConfig = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperties["robolectric.pixelCopyRenderMode"] = "hardware" }
        }
        // ARCHITECTURE §13.0 L2: the minimum and the latest API on emulators (Gradle Managed Devices).
        // "Medium Phone" is the generic phone profile; the ci group runs as ciGroupDebugAndroidTest.
        managedDevices {
            localDevices {
                create("api33") {
                    device = "Medium Phone"
                    apiLevel = 33
                    systemImageSource = "aosp-atd"
                }
                create("api37") {
                    device = "Medium Phone"
                    apiLevel = 37
                    systemImageSource = "google"
                }
            }
            groups {
                create("ci") {
                    targetDevices.add(localDevices["api33"])
                    targetDevices.add(localDevices["api37"])
                }
            }
        }
    }
}

// DESIGN.md §8: main screens get screenshot tests from their previews, like core:designsystem.
roborazzi {
    outputDir.set(file("src/test/screenshots"))
    generateComposePreviewRobolectricTests {
        enable = true
        packages = listOf("dev.irohaco.ui")
        includePrivatePreviews = true
    }
}

dependencies {
    implementation(project(":core:application"))
    implementation(project(":core:database"))
    implementation(project(":core:designsystem"))
    implementation(project(":infrastructure:android-media"))
    implementation(project(":feature:timeline"))
    implementation(project(":feature:settings"))
    implementation(project(":infrastructure:preferences"))
    implementation(project(":infrastructure:local-ai"))
    implementation(project(":infrastructure:remote-ai"))
    implementation(project(":infrastructure:backup"))
    implementation(project(":infrastructure:cloud"))
    implementation(libs.androidx.browser)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.navigation.suite)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.espresso.core)
    testImplementation(libs.roborazzi.compose.preview.scanner.support)
    testImplementation(libs.composable.preview.scanner)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.litertlm.android) // Spike A only (AI_SEARCH_SPIKE)
}
