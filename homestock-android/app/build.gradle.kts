plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.kapt)
    alias(libs.plugins.hilt)
}

// ---- Optional explicit signing keystore (see ../KEYSTORE.md) ----
// When HOMESTOCK_KEYSTORE (Gradle property, e.g. in ~/.gradle/gradle.properties,
// or environment variable) points to an existing keystore file, debug builds
// are signed with it. Otherwise nothing changes: AGP signs debug builds with
// ~/.android/debug.keystore exactly as before.
val homestockSetting: (String) -> String? = { name ->
    (findProperty(name)?.toString() ?: System.getenv(name))?.trim()?.takeIf { it.isNotEmpty() }
}
val homestockKeystoreFile: java.io.File? = homestockSetting("HOMESTOCK_KEYSTORE")?.let { path ->
    val candidate = file(path)
    if (candidate.isFile) {
        candidate
    } else {
        logger.warn("HOMESTOCK_KEYSTORE=$path : fichier introuvable, signature debug par défaut.")
        null
    }
}

android {
    namespace = "com.homestock"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.homestock"
        minSdk = 30
        targetSdk = 34
        // Bump versionCode on every release that ships an APK so the
        // in-app updater picks it up. versionName is purely cosmetic.
        versionCode = 25
        versionName = "1.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (homestockKeystoreFile != null) {
            create("homestock") {
                storeFile = homestockKeystoreFile
                // Defaults = Android debug keystore conventions.
                storePassword = homestockSetting("HOMESTOCK_KEYSTORE_PASSWORD") ?: "android"
                keyAlias = homestockSetting("HOMESTOCK_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = homestockSetting("HOMESTOCK_KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (homestockKeystoreFile != null) {
                signingConfig = signingConfigs.getByName("homestock")
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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
    buildFeatures {
        compose = true
        // Required so the updater can read BuildConfig.VERSION_CODE / NAME.
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = libs.versions.composeCompiler.get()
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Room exports its schema JSON here (commit app/schemas/): every future
// database version bump needs a Migration written against it.
kapt {
    arguments {
        arg("room.schemaLocation", "$projectDir/schemas")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.navigation.compose)

    implementation(libs.hilt.android)
    kapt(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.hilt.work)
    kapt(libs.hilt.work.compiler)
    implementation(libs.work.runtime.ktx)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    kapt(libs.room.compiler)

    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.gson)

    implementation(libs.coil.compose)

    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)

    implementation(libs.datastore.preferences)
    implementation(libs.accompanist.permissions)
    implementation(libs.exifinterface)
}
