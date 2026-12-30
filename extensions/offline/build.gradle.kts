import java.net.URL
import java.security.MessageDigest

extension {
    name = "extensions/gboard-offline.rve"
}

val hostSdk = layout.projectDirectory.file("libs/modelhost-client-api-0.1.155.aar")
val downloadHostSdk = tasks.register("downloadHostSdk") {
    outputs.file(hostSdk)
    doLast {
        val output = hostSdk.asFile
        output.parentFile.mkdirs()
        val temporary = output.resolveSibling(output.name + ".part")
        URL("https://gitlab.com/api/v4/projects/89371837/packages/generic/local-model-host-review/9c9a9eacf41c0db846f585d9d098419cbf52834c/modelhost-client-api-0.1.155.aar")
            .openStream().use { input -> temporary.outputStream().use(input::copyTo) }
        val digest = MessageDigest.getInstance("SHA-256").digest(temporary.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(digest == "3853e0f49717c5f71d717becb2bc93b2a2ecf75183ece61257ac3ebf7e6140bb") {
            "Local Model Host SDK checksum mismatch: $digest"
        }
        if (output.exists()) output.delete()
        check(temporary.renameTo(output)) { "Could not install verified Local Model Host SDK" }
    }
}

android {
    namespace = "offline.gboard.runtime"
    defaultConfig { minSdk = 26 }
    buildFeatures { buildConfig = false; aidl = true }
    buildTypes {
        getByName("release") {
            // This DEX is merged into Gboard, whose own classes are heavily obfuscated.
            // R8 renamed synthetic lambda classes to global names such as La/Lb, which
            // collided with unrelated Gboard classes at runtime. Keep every extension
            // class in its original package namespace.
            isMinifyEnabled = false
        }
    }
}

dependencies {
    implementation(files(hostSdk))
}

tasks.named("preBuild") { dependsOn(downloadHostSdk) }
tasks.named("syncExtension") { dependsOn(downloadHostSdk) }
