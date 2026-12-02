# Forge Launcher release rules.
# The Rust engine is already optimised; Kotlin is small enough that R8 is not
# required, but the rules are kept here for future releases.
-keep class dev.forge.launcher.core.ForgeCore { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
