import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

// Backend base URL resolution, first non-blank value wins:
//   1. BACKEND_BASE_URL environment variable (CI, release builds)
//   2. backend.baseUrl in local.properties (per-machine override, not committed)
//   3. BACKEND_BASE_URL in .env, then .env.example (shared project config)
// An empty value keeps the app on its on-device pipeline, so the repo builds and runs out of the
// box without any secret being committed. BACKEND_BASE_URL is also added to the secrets plugin
// ignoreList below, because that plugin emits an invalid BuildConfig literal for empty values.
fun readConfigValue(fileName: String, key: String): String? {
  val file = rootProject.file(fileName)
  if (!file.exists()) return null
  return file.readLines()
    .map { it.trim() }
    .filterNot { it.startsWith("#") || !it.contains('=') }
    .lastOrNull { it.substringBefore('=').trim() == key }
    ?.substringAfter('=')
    ?.trim()
    ?.trim('"', '\'')
    ?.takeIf { it.isNotEmpty() }
}

fun resolveBackendBaseUrl(): String =
  System.getenv("BACKEND_BASE_URL").orEmpty().trim()
    .ifEmpty { readConfigValue("local.properties", "backend.baseUrl").orEmpty() }
    .ifEmpty { readConfigValue(".env", "BACKEND_BASE_URL").orEmpty() }
    .ifEmpty { readConfigValue(".env.example", "BACKEND_BASE_URL").orEmpty() }

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.reelcraft.vpxnkw"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // ONNX Runtime + sherpa-onnx ship 4 ABIs (~141 MB of native code) and the app needs at least
    // ~140 MB of free storage for the unpacked voice model anyway, so the 32-bit x86 emulator ABI
    // is dropped: real phones are arm64 (or legacy armeabi-v7a) and modern emulators are x86_64.
    ndk {
      abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }

    buildConfigField("String", "BACKEND_URL", "\"${resolveBackendBaseUrl()}\"")
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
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
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all { test ->
        test.systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2",
        )
        // SettingsStore's DataStore delegate is a process-wide singleton and holds an
        // internal mutex. A ViewModel write that is still queued when Robolectric resets
        // the main looper keeps that mutex forever, so the next class deadlocks. One JVM
        // per test class keeps every class starting from clean process state.
        test.forkEvery = 1
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  // The voice pack is copied out to internal storage before ONNX Runtime opens it, so the weights do
  // not need to stay uncompressed inside the APK: measured on the pinned INT8 pack, deflating them
  // saves ~20 MB (they compress ~0.85x, not "incompressible"). Letting the native libraries deflate
  // saves ~64 MB more. Both cost a little first-launch CPU instead of download bytes.
  packaging {
    jniLibs {
      useLegacyPackaging = true
    }
  }
}

// ---------------------------------------------------------------------------
// Bundled on-device voice pack (Supertonic 3 INT8)
// ---------------------------------------------------------------------------
// The app promises "type a script, get a video", so the studio voice ships INSIDE the APK:
// nothing to download after install, nothing to configure, no API key, no quota, and it still
// works in airplane mode. The ~139 MB of INT8 weights are pulled from a pinned Hugging Face
// revision at build time into a generated assets directory (never committed to git) and
// re-verified against SHA-256 sums, the same staging pattern the VoiceStudio reference project
// uses for its own on-device models.
//
// Skip with `-PskipVoiceAssets=true` for a fast model-free build (lint, unit tests). When the
// pack is missing the app reports it instead of rendering silent videos.
val supertonicRepo = "csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
val supertonicRevision = "cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4"

// fileName -> SHA-256 of the pinned revision above.
val supertonicVoiceFiles = mapOf(
  "duration_predictor.int8.onnx" to "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db",
  "text_encoder.int8.onnx" to "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff",
  "vector_estimator.int8.onnx" to "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd",
  "vocoder.int8.onnx" to "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152",
  "tts.json" to "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09",
  "unicode_indexer.bin" to "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30",
  "voice.bin" to "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8",
  "LICENSE" to "0dfe0d0ba84416fe3879d9a34f4909d8d0137c78d1e95834177b0414ac096fa2",
)

// Assets root inside the APK: the pack lives at assets/voices/supertonic3/<file>.
val supertonicAssetSubdir = "voices/supertonic3"

val skipVoiceAssets = (providers.gradleProperty("skipVoiceAssets").orNull ?: "false").toBoolean()

abstract class FetchVoiceAssetsTask : DefaultTask() {
  @get:Input
  abstract val downloadBaseUrl: Property<String>

  @get:Input
  abstract val expectedChecksums: MapProperty<String, String>

  @get:OutputDirectory
  abstract val outputDir: DirectoryProperty

  @get:Internal
  abstract val cacheDirProp: DirectoryProperty

  @get:Input
  abstract val assetSubdir: Property<String>

  @TaskAction
  fun stage() {
    val out = outputDir.get().asFile.apply { mkdirs() }
    val cache = cacheDirProp.get().asFile.apply { mkdirs() }
    val base = downloadBaseUrl.get().trimEnd('/')
    val subdir = assetSubdir.get().trim('/')

    expectedChecksums.get().forEach { (name, sha) ->
      val staged = File(out, "$subdir/$name").apply { parentFile?.mkdirs() }
      val cached = File(cache, name)
      if (cached.isFile && sha256Of(cached) == sha) {
        if (!staged.isFile) {
          cached.copyTo(staged, overwrite = true)
        }
        return@forEach
      }
      logger.lifecycle("Fetching bundled voice file $name")
      val temp = File(cache, "$name.download")
      var failure: Throwable? = null
      for (attempt in 1..3) {
        try {
          if (temp.exists()) temp.delete()
          URI("$base/$name").toURL().openStream().use { input ->
            FileOutputStream(temp).use { output -> input.copyTo(output, 128 * 1024) }
          }
          val actual = sha256Of(temp)
          if (actual != sha) {
            throw IOException("checksum mismatch (expected $sha, got $actual)")
          }
          if (!temp.renameTo(cached)) {
            temp.copyTo(cached, overwrite = true)
            temp.delete()
          }
          failure = null
          break
        } catch (e: Throwable) {
          failure = e
          logger.warn("Attempt $attempt/3 for voice file $name failed: ${e.message}")
        }
      }
      failure?.let {
        throw GradleException(
          "Could not fetch bundled voice file $name from $base (${it.message}). " +
            "Retry, or build with -PskipVoiceAssets=true to ship without the on-device voice pack.",
          it,
        )
      }
      cached.copyTo(staged, overwrite = true)
    }
  }

  private fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(128 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }
}

val fetchSupertonicVoiceAssets: TaskProvider<FetchVoiceAssetsTask> =
  tasks.register("fetchSupertonicVoiceAssets", FetchVoiceAssetsTask::class.java) {
    group = "build setup"
    description = "Stages the bundled Supertonic 3 INT8 voice pack into the APK assets."
    downloadBaseUrl.set("https://huggingface.co/$supertonicRepo/resolve/$supertonicRevision")
    expectedChecksums.set(supertonicVoiceFiles)
    outputDir.set(layout.buildDirectory.dir("generated/assets/voice-pack"))
    assetSubdir.set(supertonicAssetSubdir)
    cacheDirProp.set(rootProject.layout.projectDirectory.dir(".voice-cache"))
  }

if (skipVoiceAssets) {
  fetchSupertonicVoiceAssets.configure { enabled = false }
} else {
  androidComponents {
    onVariants(selector().all()) { variant ->
      variant.sources.assets?.addGeneratedSourceDirectory(fetchSupertonicVoiceAssets) { task ->
        task.outputDir
      }
    }
  }
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
  // Read through resolveBackendBaseUrl() instead, which tolerates empty values.
  ignoreList.add("BACKEND_BASE_URL")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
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
  implementation(libs.androidx.media3.muxer)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.ui)
  // implementation(libs.androidx.navigation.compose)
  // implementation(libs.androidx.room.ktx)
  // implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  implementation(libs.commons.compress)
  implementation("com.k2fsa.sherpa:sherpa-onnx:${libs.versions.sherpaOnnx.get()}@aar")
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  // "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
