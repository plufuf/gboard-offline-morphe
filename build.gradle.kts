plugins {
    kotlin("jvm") version "2.4.21"
}

group = "dev.custom.gboardoffline"
version = providers.gradleProperty("version").get()

repositories {
    mavenCentral()
    google()
}

dependencies {
    compileOnly("io.github.morpheapp:morphe-patcher:2.9.2")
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
                "Author" to "Custom local bundle",
                "Patcher-Version" to "2.9.2"
            )
        )
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
