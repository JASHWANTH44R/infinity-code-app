import java.security.MessageDigest

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

// Public Supabase backend config (project URL + publishable/anon key). These are safe to ship
// in the APK by design; the service-role key and all real provider keys live ONLY in the
// Supabase Edge Functions environment / secret table. Override with -PsupabaseUrl=... and
// -PsupabasePublishableKey=... (or SUPABASE_URL / SUPABASE_PUBLISHABLE_KEY env vars).
fun buildConfigString(value: String): String =
  "\"" + value.trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Defaults point at the Infinity Code Supabase project (public URL + publishable key).
// Both are safe to ship in the APK; real provider keys stay server-side in Edge Functions.
val supabaseUrlValue: String = providers.gradleProperty("supabaseUrl")
  .orElse(providers.environmentVariable("SUPABASE_URL"))
  .orElse("https://ocqxiinuczgyjinjdmfk.supabase.co")
  .get()
val supabasePublishableKeyValue: String = providers.gradleProperty("supabasePublishableKey")
  .orElse(providers.environmentVariable("SUPABASE_PUBLISHABLE_KEY"))
  .orElse("sb_publishable_sq5h6apZOs0PXKNz6FWFiw_Kf_AxB4V")
  .get()

android {
  namespace = "com.infinitycode"
  // Sora Editor 0.24.7 (the attached source drop) is published against API 37.
  compileSdk { version = release(37) }

  defaultConfig {
    applicationId = "com.infinitycode"
    minSdk = 24
    targetSdk = 36
    versionCode = 42
    versionName = "1.0.42"

    buildConfigField("String", "FIRESTORE_PROJECT_ID", "\"infinitycode-30a61\"")
    buildConfigField("String", "SUPABASE_URL", buildConfigString(supabaseUrlValue))
    buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", buildConfigString(supabasePublishableKeyValue))
    buildConfigField("boolean", "PUSH_FCM_SUPPORTED", "true")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Per-ABI release APKs plus a universal APK when requested (-PabiSplits=true); the default
  // debug/release build stays universal so emulator, single-file testing and 32/64-bit update
  // downloads all use one APK containing both ARM architectures.
  splits {
    abi {
      isEnable = project.findProperty("abiSplits") == "true"
      reset()
      include("arm64-v8a", "armeabi-v7a")
      isUniversalApk = true
    }
  }

  // Optional F-Droid (zero Google libraries) vs Play (optional FCM topic push) flavors when
  // building multi-flavor release artifacts with `-PenableFlavors=true`, while keeping the default
  // build output paths (`app-debug.apk` / `app-release.apk`) standard and 100% free of Google SDKs.
  if (project.findProperty("enableFlavors") == "true") {
    flavorDimensions += "distribution"
    productFlavors {
      create("fdroid") {
        dimension = "distribution"
        buildConfigField("boolean", "PUSH_FCM_SUPPORTED", "false")
      }
      create("play") {
        dimension = "distribution"
        buildConfigField("boolean", "PUSH_FCM_SUPPORTED", "true")
      }
    }
  }

  packaging {
    jniLibs {
      // Required on Android 10+ so PRoot and its loader are extracted into
      // applicationInfo.nativeLibraryDir where SELinux W^X permits execve().
      useLegacyPackaging = true
    }
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = System.getenv("KEY_ALIAS") ?: "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      ndk {
        // Release ships 64-bit and 32-bit ARM PRoot/talloc/shmem native libs.
        // Debug builds retain x86_64 for local Android Emulator testing.
        // AGP rejects ndk.abiFilters when ABI splits are enabled; the split include list above
        // selects these same ABIs for the release workflow.
        if (project.findProperty("abiSplits") != "true") {
          abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
      }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
      // Opt-in only: lets a QA/debug build be installed alongside a differently signed release
      // build without uninstalling it (e.g. -PdebugAppIdSuffix=.devtest).
      if (project.hasProperty("debugAppIdSuffix")) {
        applicationIdSuffix = project.property("debugAppIdSuffix").toString()
      }
    }
  }
  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

if (project.findProperty("enableFlavors") == "true") {
  apply(plugin = "com.google.gms.google-services")
  tasks.configureEach {
    if (name.contains("GoogleServices", ignoreCase = true) &&
        name.contains("Fdroid", ignoreCase = true)) {
      enabled = false
    }
  }
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.messaging)

  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // implementation(libs.firebase.firestore)
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(platform(libs.sora.editor.bom))
  implementation(libs.sora.editor)
  implementation(libs.sora.language.java)
  implementation(libs.termux.terminal.emulator)
  // terminal-view is vendored from AntiGem (app/src/main/java/com/termux/view) — see THIRD_PARTY_NOTICES.
  coreLibraryDesugaring(libs.desugar.jdk.libs)
  implementation(libs.androidx.documentfile)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.xz)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  // Real org.json for plain JVM tests; the android.jar stubs return null and would hide parser bugs.
  testImplementation("org.json:json:20240303")
  // Conscrypt 2.6.3 ships the linux-aarch_64 native library Robolectric needs on ARM64 hosts
  // (the 2.5.2 pulled by Robolectric is x86_64-only: "no conscrypt_openjdk_jni-linux-aarch_64").
  testImplementation("org.conscrypt:conscrypt-openjdk-uber:2.6.3")
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

// ---------------------------------------------------------------------------
// Pinned Termux AAR verification
// ---------------------------------------------------------------------------
// The hashes and how they were obtained are recorded in gradle/termux-artifacts.sha256.
// AGP creates variant configurations after the script is evaluated, so register the check then.
afterEvaluate {
    // Plain strings only: script objects cannot be stored in the configuration cache.
    val checksums = objects.listProperty(String::class.java).apply {
        add("terminal-emulator-v0.118.3.aar:cbb915c4d7c51883f85397b46b74bf4b82fd32a8bbf0baeba1e0bc6d990d3e8a")
    }

    // Resolved as a Provider so the task stays configuration-cache friendly.
    val runtimeConfigName = when {
        configurations.names.contains("debugRuntimeClasspath") -> "debugRuntimeClasspath"
        else -> configurations.names.firstOrNull {
            it.endsWith("DebugRuntimeClasspath")
        } ?: "debugRuntimeClasspath"
    }
    val termuxArtifactFiles = configurations.named(runtimeConfigName).flatMap { configuration ->
        configuration.incoming.artifactView { }.artifacts.resolvedArtifacts.map { artifacts ->
            artifacts.map { it.file }.toSet()
        }
    }

    val verifyTermuxArtifacts = tasks.register("verifyTermuxArtifacts") {
        group = "verification"
        description = "Fails when the pinned Termux AARs do not match their recorded SHA-256."
        inputs.files(termuxArtifactFiles)
        inputs.property("termuxChecksums", checksums)
        doLast {
            val files = inputs.files.files
            @Suppress("UNCHECKED_CAST")
            val expectedEntries = inputs.properties["termuxChecksums"] as List<String>
            expectedEntries.forEach { entry ->
                val fileName = entry.substringBefore(':')
                val expected = entry.substringAfter(':')
                val artifact = files.firstOrNull { it.name == fileName }
                    ?: throw GradleException("Pinned Termux artifact $fileName was not resolved.")
                val digest = MessageDigest.getInstance("SHA-256")
                val actual = digest.digest(artifact.readBytes()).joinToString("") { "%02x".format(it) }
                if (actual != expected) {
                    throw GradleException(
                        "Checksum mismatch for $fileName: expected $expected, got $actual. " +
                            "The pinned Termux artifact changed; refusing to build.",
                    )
                }
            }
        }
    }

    tasks.named("preBuild") { dependsOn(verifyTermuxArtifacts) }
}
