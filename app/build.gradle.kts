plugins {
    id("com.android.application")
}

android {
    namespace = "com.desktoppet"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.desktoppet"
        minSdk = 27 // Moto G5: Android 8.1
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Assinado com a chave de debug para instalar direto via adb.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
