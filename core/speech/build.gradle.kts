plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

val enableNativeBuild =
    (project.findProperty("nexoEnableNativeBuild")?.toString()?.toBooleanStrictOrNull()) ?: false
val targetSd778g =
    (project.findProperty("nexoTargetSd778g")?.toString()?.toBooleanStrictOrNull()) ?: true

android {
    namespace = "com.nexo.transvideo.core.speech"
    compileSdk { version = release(37) { minorApiLevel = 0 } }

    defaultConfig {
        minSdk = 24
        if (enableNativeBuild) {
            externalNativeBuild {
                cmake {
                    cppFlags += listOf("-std=c++17", "-fexceptions", "-frtti")
                    val cmakeArgs = mutableListOf("-DANDROID_STL=c++_shared", "-DNEXO_BUILD_FULL_ENGINES=ON")
                    if (targetSd778g) {
                        cmakeArgs += listOf("-DNEXO_TARGET_CORTEX_A78=ON", "-DNEXO_ARM64_DOTPROD=ON")
                    }
                    arguments += cmakeArgs
                }
            }
        }
    }

    if (enableNativeBuild) {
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
    implementation(project(":core:common"))
    implementation(project(":core:media"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.onnxruntime.android.qnn)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
