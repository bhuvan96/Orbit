plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

val orbitVersionCode = (
    (findProperty("orbitVersionCode") as String?) ?: System.getenv("ORBIT_VERSION_CODE")
    )?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 1
val orbitVersionName = (
    (findProperty("orbitVersionName") as String?) ?: System.getenv("ORBIT_VERSION_NAME")
    )?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.0"

val releaseKeystorePath = (
    (findProperty("orbitKeystorePath") as String?) ?: System.getenv("ORBIT_KEYSTORE_PATH")
    )?.trim()?.takeIf { it.isNotEmpty() }
val releaseKeystorePassword = (
    (findProperty("orbitKeystorePassword") as String?) ?: System.getenv("ORBIT_KEYSTORE_PASSWORD")
    )?.takeIf { it.isNotEmpty() }
val releaseKeyAlias = (
    (findProperty("orbitKeyAlias") as String?) ?: System.getenv("ORBIT_KEY_ALIAS")
    )?.trim()?.takeIf { it.isNotEmpty() }
val releaseKeyPassword = (
    (findProperty("orbitKeyPassword") as String?) ?: System.getenv("ORBIT_KEY_PASSWORD")
    )?.takeIf { it.isNotEmpty() }
val hasReleaseSigning = releaseKeystorePath != null &&
    releaseKeystorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "com.orbit.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.orbit.launcher"
        minSdk = 33
        targetSdk = 35
        versionCode = orbitVersionCode
        versionName = orbitVersionName
        buildConfigField("String", "ORBIT_UPDATE_REPO", "\"bhuvan96/Orbit\"")
    }

    buildFeatures {
        buildConfig = true
    }

    androidResources {
        localeFilters += setOf("en")
    }

    packaging {
        resources {
            excludes += listOf("DebugProbesKt.bin", "META-INF/*.kotlin_module")
        }
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.dynamicanimation)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
