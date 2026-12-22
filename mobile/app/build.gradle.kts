plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services) apply false
}

// Firebase is optional for local builds and CI. Keep the project configuration outside Git.
val firebaseFiles = listOf(file("google-services.local.json"), file("google-services.json"))
if (firebaseFiles.any { it.isFile }) {
    apply(plugin = "com.google.gms.google-services")
    // The plugin sets its default paths during variant registration. Override them afterwards.
    androidComponents.onVariants { variant ->
        val variantName = variant.name.replaceFirstChar { it.uppercase() }
        tasks.named<com.google.gms.googleservices.GoogleServicesTask>("process${variantName}GoogleServices") {
            googleServicesJsonFiles.set(firebaseFiles)
        }
    }
}

android {
    namespace = "com.example.chatapp"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.chatapp"
        // Voice messages use RecognizerIntent.EXTRA_AUDIO_SOURCE and segmented results.
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    implementation(libs.okhttp)
    implementation(libs.webrtc)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}
