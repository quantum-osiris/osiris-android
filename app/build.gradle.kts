plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "org.osiris.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "org.osiris.android"
        minSdk = 33
        targetSdk = 37
        versionCode = 4
        versionName = "3.1.0-nexus"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // ACT-07: the compatible development signer is environment-provided so the same
    // checkout builds on Node Beta (OSIRIS_DEV_KEYSTORE=/mnt/c/.../debug.keystore)
    // and Node Alpha (default ~/.android/debug.keystore) without hard-coded paths.
    // Applied ONLY when the keystore file exists, so CI runners (no keystore) fall
    // back to the standard debug signer instead of failing validateSigningDebug.
    val osirisDevKeystore = file(
        System.getenv("OSIRIS_DEV_KEYSTORE")
            ?: "${System.getProperty("user.home")}/.android/debug.keystore"
    )
    signingConfigs {
        create("osirisDev") {
            if (osirisDevKeystore.isFile) {
                storeFile = osirisDevKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            if (osirisDevKeystore.isFile) {
                signingConfig = signingConfigs.getByName("osirisDev")
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
      compose = true
      aidl = false
      buildConfig = false
      shaders = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    sourceSets {
        getByName("main") {
            kotlin.srcDirs("src/main/java", "src/main/kotlin", "adaptive", "journal", "evidence", "approvals")
        }
        getByName("test") {
            kotlin.srcDirs("src/test/java", "src/test/kotlin")
        }
    }

    packaging {
      resources {
        excludes += "/META-INF/{AL2.0,LGPL2.1}"
      }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
  implementation(project(":sdk"))
  implementation(project(":dnalang-adapter"))
  implementation(project(":governance"))
  implementation(project(":evidence"))
  implementation(project(":evaluation"))
  implementation(project(":runtime-bridge"))
  implementation(project(":execution"))
  implementation(project(":ime-contract"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android & WindowManager for Pixel Fold posture
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.window)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // NEXUS IME v2 (org.osiris.android.ime.*): prefs, clipboard vault, signing, local LLM
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.savedstate.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.litertlm.android)
  implementation(libs.bouncycastle.bcprov)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  debugImplementation(libs.androidx.compose.ui.tooling)
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
  androidTestImplementation(libs.androidx.test.uiautomator)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)
}
