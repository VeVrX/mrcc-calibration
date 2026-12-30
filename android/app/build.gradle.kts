import com.github.triplet.gradle.androidpublisher.ReleaseStatus
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.play.publisher)
}

// Play upload key: android/keystore.properties (never committed). Without it a release build is unsigned.
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "org.obdrift.garage.radar"
    // As OBDrift: 37 to compile, 36 is what the app targets.
    compileSdk = 37

    defaultConfig {
        // Permanent once on Play.
        applicationId = "org.obdrift.garage.radar"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
    }
    signingConfigs {
        if (keystoreProps.isNotEmpty()) create("upload") {
            storeFile = file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { signingConfig = signingConfigs.findByName("upload") }
    }
    // Android's own "App language" setting offers every values-* folder.
    androidResources { generateLocaleConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
}

// Play, as OBDrift: the owner's own Google sign-in acts as the service account named in keystore.properties.
// Internal test only: a public release is made by hand in Play Console.
val playServiceAccount = keystoreProps.getProperty("playServiceAccount")?.trim()?.takeIf { it.isNotEmpty() }
play {
    if (playServiceAccount != null) {
        useApplicationDefaultCredentials.set(true)
        impersonateServiceAccount.set(playServiceAccount)
    }
    track.set("internal")
    releaseStatus.set(ReleaseStatus.COMPLETED)
    defaultToAppBundles.set(true)
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines.android)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // USB cables: FTDI, CH340, CP210x and PL2303 chips (MIT).
    implementation(libs.usb.serial)
    testImplementation(libs.junit)
}
