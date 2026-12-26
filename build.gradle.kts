// The Kotlin compiler must be at least as new as the one NewPipeExtractor is built with.
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.3.1" apply false
}
