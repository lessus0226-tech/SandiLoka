plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.sandiloka.sandbox"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sandiloka.sandbox"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-fase0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
}
