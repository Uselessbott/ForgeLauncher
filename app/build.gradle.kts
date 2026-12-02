import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---------------------------------------------------------------------------
// Rust engine integration
// ---------------------------------------------------------------------------

val rustDir = rootProject.file("rust")
val jniLibsDir = layout.projectDirectory.dir("src/main/jniLibs").asFile
val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

// The NDK is resolved from local.properties / environment so the build works
// from Android Studio, the CLI or CI without extra configuration.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val sdkDir: String = localProperties.getProperty("sdk.dir")
    ?: System.getenv("ANDROID_HOME")
    ?: System.getenv("ANDROID_SDK_ROOT")
    ?: ""
val ndkVersion = "27.1.12297006"
val ndkHome = if (sdkDir.isBlank()) "" else "$sdkDir${File.separator}ndk${File.separator}$ndkVersion"

val cargoExecutable: String = run {
    val fromHome = File(System.getProperty("user.home"), ".cargo/bin/cargo")
    if (fromHome.exists()) fromHome.absolutePath else "cargo"
}

/**
 * Compiles the Rust engine for every supported ABI and copies the resulting
 * `libforge_core.so` files into `jniLibs` for packaging.
 */
val buildRustEngine by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds the Forge Rust core (libforge_core.so) for all supported ABIs."
    workingDir = rustDir
    environment("ANDROID_NDK_HOME", ndkHome)
    environment("ANDROID_SDK_ROOT", sdkDir)
    val command = mutableListOf(cargoExecutable, "ndk")
    supportedAbis.forEach { abi -> command += listOf("-t", abi) }
    command += listOf("-o", jniLibsDir.absolutePath, "build", "--release")
    commandLine(command)
    inputs.dir(rustDir.resolve("src"))
    inputs.file(rustDir.resolve("Cargo.toml"))
    outputs.dir(jniLibsDir)
}

// ---------------------------------------------------------------------------
// Android application
// ---------------------------------------------------------------------------

android {
    namespace = "dev.forge.launcher"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.forge.launcher"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        ndk {
            abiFilters += supportedAbis
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            // Signed with the local debug key so a release build (non-debuggable,
            // fully optimised ART) can be installed over the debug one for
            // performance testing. Desktop launcher builds only; not for shipping.
            signingConfig = signingConfigs.getByName("debug")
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

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        // The launcher deliberately uses special-access permissions that lint
        // flags as protected; they are declared intentionally.
        disable += setOf("ProtectedPermissions", "QueryAllPackagesPermission")
        abortOnError = false
    }
}

tasks.named("preBuild") {
    dependsOn(buildRustEngine)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.02.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
