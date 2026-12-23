plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

val orbitEdition = (findProperty("orbitEdition") as String?)
    ?.trim()
    ?.lowercase()
    ?: "full"
require(orbitEdition == "full" || orbitEdition == "play") {
    "Invalid orbitEdition='$orbitEdition'. Expected 'full' or 'play'."
}
val isPlayEdition = orbitEdition == "play"

android {
    namespace = "com.orbit.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.orbit.launcher"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        buildConfigField("String", "ORBIT_EDITION", "\"$orbitEdition\"")
        buildConfigField("boolean", "ENABLE_SIDELOAD_FEATURES", "${!isPlayEdition}")
    }

    buildFeatures {
        buildConfig = true
    }

    if (isPlayEdition) {
        sourceSets.getByName("debug").manifest.srcFile("src/play/AndroidManifest.xml")
        sourceSets.getByName("release").manifest.srcFile("src/play/AndroidManifest.xml")
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    // implementation(libs.androidx.constraintlayout) // Unused: UI is 100% programmatic Views
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.dynamicanimation)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.play.billing.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
