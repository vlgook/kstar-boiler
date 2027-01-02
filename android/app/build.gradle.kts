plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Підпис релізу: ключ android/release.p12, пароль – із секрету BOILER_KEY_PASS у GitHub Actions
val keyFile = rootProject.file("release.p12")
val keyPass: String? = System.getenv("BOILER_KEY_PASS")

// versionCode з android/VERSION: 2.7.2 → 20702. Він росте разом з версією і не залежить від лічильника
// запусків GitHub Actions, який почнеться з 1, якщо workflow перейменувати чи створити заново.
val appVersion = rootProject.file("VERSION").readText().trim()
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { p ->
    require(p.size in 1..3) { "android/VERSION має бути у форматі X.Y.Z: $appVersion" }
    val (major, minor, patch) = (p + listOf(0, 0, 0)).take(3)
    require(minor < 100 && patch < 100) { "android/VERSION: друге й третє число мають бути до 99: $appVersion" }
    major * 10000 + minor * 100 + patch
}

android {
    namespace = "io.github.vlgook.kstarboiler"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.vlgook.kstarboiler"
        minSdk = 26
        targetSdk = 35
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
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0") // 1.17+ вимагає compileSdk 36+, 1.20 – ще й AGP 9.1
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    testImplementation("junit:junit:4.13.2")
}
