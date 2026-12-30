@file:Suppress("DEPRECATION")

package offline.gboard

import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.SupportedAbi
import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Element

private val GBOARD_OFFLINE_SUITE_TARGET = Compatibility(
    name = "Gboard 18.8.3 release (arm64-v8a)",
    packageName = "com.google.android.inputmethod.latin",
    apkFileType = ApkFileType.APK,
    appIconColor = 0x4285F4,
    targets = listOf(
        AppTarget(
            version = "18.8.3.1022711984-release-arm64-v8a",
            versionCodes = mapOf(SupportedAbi.ARM64_V8A to 176125038),
            description = "Exact target: Gboard 18.8.3 release, arm64-v8a, versionCode 176125038."
        )
    )
)

/**
 * One-click entry point for the actual offline clone.
 *
 * Selecting this patch pulls in the separate-package clone, GIF/sticker UI suppression,
 * identified telemetry suppressors and the Local Model Host AI Translate runtime and LeanType Whisper companion speech client. It then
 * removes INTERNET from the cloned app manifest. Binder inference does not need INTERNET.
 */
val enforceGboardOfflineSuite = resourcePatch(
    name = "Gboard Offline — complete offline suite (select this)",
    description = "Clones Gboard, removes GIF/sticker UI, adds Local Model Host translation and the upstream LeanType Whisper voice engine, installs Russian/Kazakh offline dictionaries, suppresses identified telemetry, and removes Internet permission.",
    default = true
) {
    compatibleWith(GBOARD_OFFLINE_SUITE_TARGET)

    dependsOn(
        installGboardOfflineBesideOriginal,
        disableGifsAndStickersKeepEmoji,
        blockIdentifiedTelemetry,
        gboardOfflineSuggestionDefaults,
        gboardOfflineLanguageDictionaries,
        gboardOfflineLocalTranslatePatch,
        gboardOfflineNativeVoicePatch
    )

    execute {
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var internetPermissionsRemoved = 0
        var hostQueriesAdded = false
        document(manifestFile.absolutePath).use { doc ->
            val root = doc.documentElement
                ?: error("Manifest root element is missing")
            var queries = (0 until root.childNodes.length)
                .mapNotNull { root.childNodes.item(it) as? Element }
                .firstOrNull { it.tagName == "queries" }
            if (queries == null) {
                queries = doc.createElement("queries")
                val application = (0 until root.childNodes.length)
                    .mapNotNull { root.childNodes.item(it) as? Element }
                    .firstOrNull { it.tagName == "application" }
                if (application != null) root.insertBefore(queries, application)
                else root.appendChild(queries)
            }
            val alreadyDeclared = (0 until queries.childNodes.length)
                .mapNotNull { queries.childNodes.item(it) as? Element }
                .any { it.tagName == "package" &&
                    it.getAttribute("android:name") == "app.johninnl.modelhost" }
            if (!alreadyDeclared) {
                val hostPackage = doc.createElement("package")
                hostPackage.setAttribute("android:name", "app.johninnl.modelhost")
                queries.appendChild(hostPackage)
                hostQueriesAdded = true
            }

            val voicePackageDeclared = (0 until queries.childNodes.length)
                .mapNotNull { queries.childNodes.item(it) as? Element }
                .any { it.tagName == "package" &&
                    it.getAttribute("android:name") == "com.leanbitlab.leantype.voice.offline.debug" }
            if (!voicePackageDeclared) {
                val voicePackage = doc.createElement("package")
                voicePackage.setAttribute("android:name", "com.leanbitlab.leantype.voice.offline.debug")
                queries.appendChild(voicePackage)
            }

            val hasRecordAudio = (0 until root.childNodes.length)
                .mapNotNull { root.childNodes.item(it) as? Element }
                .any {
                    (it.tagName == "uses-permission" || it.tagName == "uses-permission-sdk-23") &&
                        it.getAttribute("android:name") == "android.permission.RECORD_AUDIO"
                }
            if (!hasRecordAudio) {
                val permission = doc.createElement("uses-permission")
                permission.setAttribute("android:name", "android.permission.RECORD_AUDIO")
                val application = (0 until root.childNodes.length)
                    .mapNotNull { root.childNodes.item(it) as? Element }
                    .firstOrNull { it.tagName == "application" }
                if (application != null) root.insertBefore(permission, application)
                else root.appendChild(permission)
            }

            val tags = listOf("uses-permission", "uses-permission-sdk-23")
            for (tag in tags) {
                val nodes = doc.getElementsByTagName(tag)
                val removals = mutableListOf<Element>()
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    if (element.getAttribute("android:name") == "android.permission.INTERNET") {
                        removals += element
                    }
                }
                for (element in removals) {
                    val parent = element.parentNode
                        ?: error("INTERNET permission element has no parent")
                    parent.removeChild(element)
                    internetPermissionsRemoved++
                }
            }
        }

        check(internetPermissionsRemoved > 0) {
            "Expected android.permission.INTERNET in the source manifest. Refusing to report an offline build without removing it."
        }
        println(
            "[Gboard Offline] Complete offline suite selected; removed " +
                "$internetPermissionsRemoved INTERNET permission declaration(s); " +
                "Local Model Host package visibility " + (if (hostQueriesAdded) "added" else "already present") + "."
        )
    }
}
