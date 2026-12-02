// Forge Launcher — build configuration.
//
// The Rust engine in `rust/` is compiled by cargo-ndk and its shared libraries
// are dropped into `app/src/main/jniLibs`, which Gradle then packages. No
// native build system (CMake/ndk-build) is involved, so `./gradlew assembleDebug`
// builds the whole project end to end.

plugins {
    id("com.android.application") version "8.13.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
