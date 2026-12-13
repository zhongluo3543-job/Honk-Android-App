plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

android {
    namespace = "com.honk.color"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.honk.color"
        minSdk = 26
        targetSdk = 36
        // CI supplies a monotonically increasing versionCode so each APK
        // can be installed as an in-place update over the previous release.
        versionCode = providers.gradleProperty("honkVersionCode").orNull?.toIntOrNull() ?: 100
        versionName = providers.gradleProperty("honkVersionName").orNull ?: "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        create("ciShared") {
            storeFile = System.getenv("HONK_KEYSTORE_PATH")?.let { file(it) }
            storePassword = System.getenv("HONK_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("HONK_KEY_ALIAS")
            keyPassword = System.getenv("HONK_KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("debug") {
            // CI uses the same protected keystore on every runner. Local builds
            // without these environment variables keep the standard debug key.
            if (!System.getenv("HONK_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("ciShared")
            }
        }

        getByName("release") {
            // CI release APKs use the same protected keystore as previous builds.
            // Local release builds fall back to the standard debug key.
            isMinifyEnabled = false
            signingConfig = if (!System.getenv("HONK_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfigs.getByName("ciShared")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    buildFeatures { compose = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
