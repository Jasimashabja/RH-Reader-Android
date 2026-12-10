import java.io.StringReader
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction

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
    versionCode = 103
    versionName = "18.8"

    if (enableNativeKernel) {
      ndk {
        // Cover ARM64/ARMv7 phones plus x86_64 tablets, Chromebooks, and emulators cleanly.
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

  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }

  val keystorePropsText = providers.fileContents(
    rootProject.layout.projectDirectory.file("keystore.properties"),
  ).asText.orNull
  val keystoreProps = Properties().apply {
    if (!keystorePropsText.isNullOrBlank()) {
      load(StringReader(keystorePropsText))
    }
  }
  val ksPath = keystoreProps.getProperty("storeFile")?.trim()?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("RH_KEYSTORE_FILE").orNull?.trim()?.takeIf { it.isNotBlank() }
  val ksStorePass = keystoreProps.getProperty("storePassword")?.trim()?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("RH_KEYSTORE_PASSWORD").orNull?.trim()?.takeIf { it.isNotBlank() }
  val ksAlias = keystoreProps.getProperty("keyAlias")?.trim()?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("RH_KEY_ALIAS").orNull?.trim()?.takeIf { it.isNotBlank() }
    ?: "rhreader"
  val ksKeyPass = keystoreProps.getProperty("keyPassword")?.trim()?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("RH_KEY_PASSWORD").orNull?.trim()?.takeIf { it.isNotBlank() }
    ?: ksStorePass
  val ksRegFile = ksPath?.let { rootProject.layout.projectDirectory.file(it) }
  val ksBytesPresent = ksRegFile?.let { providers.fileContents(it).asBytes.isPresent } ?: false
  val ksFile = ksRegFile?.asFile
  val hasReleaseKeystore = ksFile != null && ksBytesPresent && !ksStorePass.isNullOrBlank() && !ksKeyPass.isNullOrBlank()

  signingConfigs {
    if (hasReleaseKeystore) {
      create("release") {
        storeFile = ksFile
        storePassword = ksStorePass
        keyAlias = ksAlias
        keyPassword = ksKeyPass
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      vcsInfo.include = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = if (hasReleaseKeystore) {
        signingConfigs.getByName("release")
      } else {
        signingConfigs.getByName("debug")
      }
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

abstract class VerifyReleaseSigningTask : DefaultTask() {
  @get:Input
  abstract val releaseSigned: Property<Boolean>

  @get:Input
  abstract val allowDebugRelease: Property<Boolean>

  @TaskAction
  fun verify() {
    if (!releaseSigned.get() && !allowDebugRelease.get()) {
      throw GradleException(
        "Refusing to build an unsigned/debug-signed Release APK (would break in-place updates). " +
          "Place rh-reader-release.jks + keystore.properties in the project root, set RH_KEYSTORE_* env vars, " +
          "or pass -PallowDebugRelease=true for non-release CI checks.",
      )
    }
  }
}

val verifyReleaseSigning = tasks.register<VerifyReleaseSigningTask>("verifyReleaseSigning") {
  releaseSigned.set(android.signingConfigs.findByName("release") != null)
  allowDebugRelease.set(providers.gradleProperty("allowDebugRelease").map { it == "true" }.orElse(false))
}

tasks.matching { it.name == "assembleRelease" || it.name == "packageRelease" }.configureEach {
  dependsOn(verifyReleaseSigning)
}
