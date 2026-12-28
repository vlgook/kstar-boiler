plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Підпис релізу: ключ android/release.p12, пароль – із секрету BOILER_KEY_PASS у GitHub Actions
val keyFile = rootProject.file("release.p12")
val keyPass: String? = System.getenv("BOILER_KEY_PASS")

android {
    namespace = "io.github.vlgook.kstarboiler"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.vlgook.kstarboiler"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("BOILER_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("BOILER_VERSION_NAME") ?: "1.0.0"
    }

    signingConfigs {
        if (keyFile.exists() && !keyPass.isNullOrEmpty()) {
            create("release") {
                storeFile = keyFile
                storePassword = keyPass
                keyAlias = "boiler"
                keyPassword = keyPass
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    testImplementation("junit:junit:4.13.2")
}
