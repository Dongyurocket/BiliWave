import java.io.StringReader
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesText = providers
  .fileContents(rootProject.layout.projectDirectory.file("keystore.properties"))
  .asText
  .orNull

val keystoreProps = Properties().apply {
  if (!keystorePropertiesText.isNullOrBlank()) {
    load(StringReader(keystorePropertiesText))
  }
}

fun resolveSigningSetting(envKey: String, propKey: String): String? {
  val envVal = providers.environmentVariable(envKey).orNull?.trim()
  if (!envVal.isNullOrEmpty()) return envVal
  val propVal = (keystoreProps.getProperty(propKey) ?: keystoreProps.getProperty(envKey))?.trim()
  return propVal?.takeIf { it.isNotEmpty() }
}

val releaseKeystorePath = resolveSigningSetting("BILIWAVE_KEYSTORE_PATH", "storeFile")
val releaseKeystorePassword = resolveSigningSetting("BILIWAVE_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = resolveSigningSetting("BILIWAVE_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = resolveSigningSetting("BILIWAVE_KEY_PASSWORD", "keyPassword")

val releaseKeystoreFile = releaseKeystorePath?.let { path ->
  val direct = file(path)
  if (direct.isAbsolute) direct else rootProject.file(path)
}

val hasReleaseSigning = !releaseKeystorePath.isNullOrEmpty() &&
  !releaseKeystorePassword.isNullOrEmpty() &&
  !releaseKeyAlias.isNullOrEmpty() &&
  !releaseKeyPassword.isNullOrEmpty()

val releaseKeystoreExists = releaseKeystoreFile?.isFile == true

val allowUnsignedRelease = providers
  .gradleProperty("biliwaveAllowUnsignedRelease")
  .orNull
  ?.equals("true", ignoreCase = true) == true

val enableComposeReports = providers
  .gradleProperty("biliwaveComposeReports")
  .orNull
  ?.equals("true", ignoreCase = true) == true

android {
  namespace = "com.biliwave.android"
  compileSdk = 35

  defaultConfig {
    applicationId = "com.biliwave.android"
    minSdk = 26
    targetSdk = 35
    versionCode = 18
    versionName = "3.3.2"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    if (hasReleaseSigning && releaseKeystoreFile != null) {
      create("release") {
        storeFile = releaseKeystoreFile
        storePassword = releaseKeystorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    debug {
      ndk {
        // Support arm64 physical devices and x86_64 Windows Android Emulator
        abiFilters += listOf("arm64-v8a", "x86_64")
      }
    }
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      // 严禁静默回退 debug 签名：仅当配置正式发布密钥时挂载 release 签名；
      // 未配置时由 verifyReleaseSigning 门禁阻断，或显式传 -PbiliwaveAllowUnsignedRelease=true 干跑 R8。
      signingConfig = if (hasReleaseSigning) {
        signingConfigs.getByName("release")
      } else {
        null
      }
      ndk {
        // ADR-004: primary release APK targets arm64-v8a for compact size
        abiFilters += listOf("arm64-v8a")
      }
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
    buildConfig = true
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    jniLibs {
      useLegacyPackaging = false
    }
  }

  lint {
    baseline = file("lint-baseline.xml")
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_17)
  }
}

composeCompiler {
  stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_stability.conf"))
  if (enableComposeReports) {
    reportsDestination.set(layout.buildDirectory.dir("compose_compiler"))
    metricsDestination.set(layout.buildDirectory.dir("compose_compiler"))
  }
}

val syncLicenseAssets by tasks.registering(Copy::class) {
  from(rootProject.file("../LICENSE"), rootProject.file("../NOTICE"))
  into(layout.projectDirectory.dir("src/main/assets"))
}

abstract class VerifyReleaseSigningTask : DefaultTask() {
  @get:Input
  abstract val signingConfigured: Property<Boolean>

  @get:Input
  abstract val keystoreExists: Property<Boolean>

  @get:Input
  abstract val keystoreDisplay: Property<String>

  @get:Input
  abstract val unsignedAllowed: Property<Boolean>

  @TaskAction
  fun verify() {
    if (!signingConfigured.get()) {
      if (!unsignedAllowed.get()) {
        throw GradleException(
          "未配置 Android 正式 Release 签名，已禁止静默回退 debug 签名构建。\n" +
            "请通过环境变量（BILIWAVE_KEYSTORE_PATH / BILIWAVE_KEYSTORE_PASSWORD / BILIWAVE_KEY_ALIAS / BILIWAVE_KEY_PASSWORD）" +
            "或在未入库的 android/keystore.properties 中配置正式发布密钥；\n" +
            "若仅需在本地验证 R8 混淆与资源压缩干跑，请显式传入：-PbiliwaveAllowUnsignedRelease=true"
        )
      }
      logger.lifecycle("[BiliWave] 已启用 -PbiliwaveAllowUnsignedRelease=true：本次将执行无签名 Release R8 干跑构建。")
    } else if (!keystoreExists.get()) {
      throw GradleException(
        "已配置 Android Release 签名，但 Keystore 文件不存在：${keystoreDisplay.get()}\n" +
          "请检查 BILIWAVE_KEYSTORE_PATH 或 android/keystore.properties 中的 storeFile 路径。"
      )
    }
  }
}

val verifyReleaseSigning by tasks.registering(VerifyReleaseSigningTask::class) {
  group = "verification"
  description = "确保 Release 打包已配置正式发布 Keystore（或显式启用无签名 R8 干跑）"
  signingConfigured.set(hasReleaseSigning)
  keystoreExists.set(releaseKeystoreExists)
  keystoreDisplay.set(releaseKeystoreFile?.path ?: "<未设置>")
  unsignedAllowed.set(allowUnsignedRelease)
}

tasks.configureEach {
  if (name == "preReleaseBuild" || name == "assembleRelease" || name == "bundleRelease" || name == "packageRelease" || name == "packageReleaseBundle") {
    dependsOn(verifyReleaseSigning)
  }
}

tasks.named("preBuild") {
  dependsOn(syncLicenseAssets)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Jetpack Compose + Material 3
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  debugImplementation(libs.androidx.compose.ui.tooling)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // AndroidX Media3 (ExoPlayer + MediaSessionService + DASH + HttpDataSource)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.datasource)
  implementation(libs.androidx.media3.common)

  // Coroutines & Kotlinx Serialization (LibraryV1 JSON)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.guava)
  implementation(libs.kotlinx.serialization.json)

  // UniFFI Kotlin binding runtime (ready for crates/biliwave-ffi)
  implementation(libs.jna) {
    artifact {
      type = "aar"
    }
  }

  // ZXing pure-Java QR encoder for Bilibili QR login dialog
  implementation(libs.zxing.core)

  // Coil image loading (artwork, avatars, memory + disk caching with anti-hotlink OkHttp headers)
  implementation(libs.coil.compose)

  // JVM unit tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
}
