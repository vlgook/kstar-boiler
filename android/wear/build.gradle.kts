plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Той самий ключ і той самий applicationId, що й у телефонного застосунку:
// інакше годинник і телефон не бачитимуть одне одного через Wear OS Data Layer.
val keyFile = rootProject.file("release.p12")
val keyPass: String? = System.getenv("BOILER_KEY_PASS")

val appVersion = rootProject.file("VERSION").readText().trim()
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { p ->
    val (major, minor, patch) = (p + listOf(0, 0, 0)).take(3)
    major * 10000 + minor * 100 + patch
}

android {
    namespace = "io.github.vlgook.kstarboiler.wear"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.vlgook.kstarboiler"
        minSdk = 30
        targetSdk = 34
        versionCode = System.getenv("BOILER_VERSION_CODE")?.toInt() ?: appVersionCode
        versionName = System.getenv("BOILER_VERSION_NAME") ?: appVersion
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

    androidResources {
        localeFilters += listOf("uk", "en")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0") // 1.17+ вимагає compileSdk 36+, 1.20 – ще й AGP 9.1
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("androidx.wear.protolayout:protolayout-material:1.4.2")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    testImplementation("junit:junit:4.13.2")
}
