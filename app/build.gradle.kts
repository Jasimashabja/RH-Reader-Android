plugins {
  alias(libs.plugins.android.application)
}

val enableNativeKernel = providers.gradleProperty("skipNative").orNull != "true"

android {
  namespace = "com.rhreader.app"
  compileSdk = 36
  defaultConfig {
    applicationId = "com.rhreader.app"
    minSdk = 26
    targetSdk = 36
    versionCode = 30
    versionName = "6.4"

    if (enableNativeKernel) {
      ndk {
        abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
      }
    }
  }

  if (enableNativeKernel) {
    externalNativeBuild {
      cmake {
        path = file("src/main/cpp/CMakeLists.txt")
      }
    }
  }

  androidResources {
    localeFilters += listOf("en")
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("debug")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  testOptions {
    unitTests.isReturnDefaultValues = true
  }

  buildFeatures {
    aidl = false
    buildConfig = false
    resValues = false
    shaders = false
  }

  packaging {
    jniLibs {
      useLegacyPackaging = false
    }
    resources {
      excludes += setOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "/META-INF/*.version",
        "/META-INF/*.kotlin_module",
        "kotlin/**/*.kotlin_builtins",
        "DebugProbesKt.bin",
        "kotlin-tooling-metadata.json",
      )
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  // Zero runtime dependencies — built 100% on Android OS + Kotlin stdlib + tiny C11 NEON kernel.
  testImplementation(libs.junit)
  testImplementation(libs.kxml2)
}
