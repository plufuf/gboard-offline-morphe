plugins {
    kotlin("jvm") version "2.4.21"
}

group = "dev.custom.gboardoffline"
version = providers.gradleProperty("version").get()

repositories {
    mavenCentral()
    google()
    maven("https://jitpack.io")
}

dependencies {
    // Compile against the public Morphe Patcher API. Morphe supplies its runtime when loading the bundle.
    compileOnly("io.github.morpheapp:morphe-patcher:2.9.1-dev.13")
    // Morphe publishes its pinned Smali fork as a runtime dependency, but its dexlib2 types
    // appear in public patcher API signatures and are needed by Kotlin during compilation.
    compileOnly("com.github.MorpheApp.smali:smali:a68ae1212f")
}

java {
    // The bundle bytecode targets JVM 11, even when the CI runner uses a newer JDK.
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

tasks.withType<org.gradle.api.tasks.compile.JavaCompile> {
    enabled = false
}

tasks.jar {
    archiveBaseName.set("Gboard-Offline")
    archiveExtension.set("mpp")
    manifest {
        attributes(
            mapOf(
                "Name" to "Gboard Offline custom Gboard patches",
                "Version" to project.version.toString(),
                "Description" to "Gboard 18.8.3 arm64 clone, GIF/sticker flag, identified telemetry suppression.",
                "Author" to "plufuf",
                "Patcher-Version" to "2.9.1-dev.13"
            )
        )
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
