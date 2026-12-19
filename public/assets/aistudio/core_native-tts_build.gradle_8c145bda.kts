plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.serialization)
}

val sdkRootPath: String? = System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME")
val hasNdkToolchain: Boolean =
  !System.getenv("ANDROID_NDK_HOME").isNullOrBlank() ||
    (sdkRootPath != null && file("$sdkRootPath/ndk").listFiles()?.any { it.isDirectory } == true) ||
    providers.gradleProperty("forceNativeBuild").isPresent

val configuredAbis: List<String> = providers.gradleProperty("nexoNativeAbis").orNull
  ?.split(',')
  ?.map { it.trim() }
  ?.filter { it.isNotEmpty() }
  ?.takeIf { it.isNotEmpty() }
  ?: listOf("arm64-v8a")

android {
  namespace = "com.nexo.tts.core.nativetts"
  compileSdk = 36

  defaultConfig {
    minSdk = 24
    consumerProguardFiles("consumer-rules.pro")

    if (hasNdkToolchain) {
      ndk {
        abiFilters.clear()
        abiFilters += configuredAbis
      }
      externalNativeBuild {
        cmake {
          abiFilters.clear()
          abiFilters(*configuredAbis.toTypedArray())
          targets("nexo_tts")
          cppFlags += listOf("-std=c++17", "-fexceptions", "-frtti", "-O3")
          arguments += listOf(
            "-DANDROID_STL=c++_shared",
            "-DNEXO_BUILD_FULL_ENGINES=ON",
          )
        }
      }
    }
  }

  if (hasNdkToolchain) {
    externalNativeBuild {
      cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
      }
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  sourceSets {
    getByName("test") {
      resources.srcDirs("src/main/resources")
    }
  }
}

dependencies {
  api(project(":core:model"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.onnxruntime.android)
  testImplementation(libs.junit)
}
