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
    versionCode = 88
    versionName = "14.3"

    if (enableNativeKernel) {
      ndk {
        // Cover 100% of ARM Android phones; x86_64 emulators seamlessly use the pure-Kotlin fallback.
        abiFilters += listOf("arm64-v8a", "armeabi-v7a")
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

  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      vcsInfo.include = false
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
        "/META-INF/CHANGES",
        "/META-INF/README*",
        "/META-INF/LICENSE*",
        "/META-INF/NOTICE*",
        "/META-INF/services/**",
        "/META-INF/com/android/build/gradle/**",
        "/META-INF/*.version",
        "/META-INF/*.kotlin_module",
        "**/*.kotlin_builtins",
        "**/*.kotlin_metadata",
        "DebugProbesKt.bin",
        "kotlin-tooling-metadata.json",
      )
    }
  }
}

kotlin {
  jvmToolchain(17)
  compilerOptions {
    freeCompilerArgs.addAll(
      "-Xno-param-assertions",
      "-Xno-call-assertions",
      "-Xno-receiver-assertions",
    )
  }
}

dependencies {
  // Zero runtime dependencies — built 100% on Android OS + Kotlin stdlib + tiny C11 NEON kernel.
  testImplementation(libs.junit)
  testImplementation(libs.kxml2)
}
