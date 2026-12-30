@file:Suppress("DEPRECATION")

package offline.gboard

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstruction
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.returnEarly
import org.w3c.dom.Element
import java.io.File

private const val STOCK_PACKAGE = "com.google.android.inputmethod.latin"
private const val FLAG_DISABLE_GIFS_STICKERS = "disable_gifs_stickers"

private val GBOARD_1883_RELEASE = Compatibility(
    name = "Gboard 18.8.3 release (arm64-v8a)",
    packageName = STOCK_PACKAGE,
    apkFileType = ApkFileType.APK,
    appIconColor = 0x4285F4,
    targets = listOf(
        AppTarget(
            version = "18.8.3.1022711984-release-arm64-v8a",
            versionCodes = mapOf(app.morphe.patcher.patch.SupportedAbi.ARM64_V8A to 176125038),
            description = "Exact target: Gboard 18.8.3 release, arm64-v8a, versionCode 176125038."
        )
    )
)

/**
 * Small resource compatibility workaround used by the Gboard clone patch.
 * It removes only the unsupported stylus-connectionless attribute from input-method XML.
 */
private val gboardAaptWorkaround = resourcePatch(
    name = null,
    description = "Strip the Gboard stylus handwriting XML attribute that can break AAPT.",
    default = true
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        decode("res/xml*")
        val resDir = get("res")
        if (!resDir.exists() || !resDir.isDirectory) return@execute

        val defaultMethod = get("res/xml/method.xml")
        val targets = mutableListOf<File>()
        if (defaultMethod.exists()) targets += defaultMethod

        val attribute = "android:supportsConnectionlessStylusHandwriting"
        val bytes = attribute.toByteArray()
        fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
            if (needle.isEmpty() || haystack.size < needle.size) return false
            for (start in 0..(haystack.size - needle.size)) {
                var matches = true
                for (offset in needle.indices) {
                    if (haystack[start + offset] != needle[offset]) {
                        matches = false
                        break
                    }
                }
                if (matches) return true
            }
            return false
        }
        resDir.walkTopDown()
            .filter { it.isFile && it.extension == "xml" && it != defaultMethod }
            .forEach { file -> if (containsBytes(file.readBytes(), bytes)) targets += file }

        var removed = 0
        for (file in targets) {
            document(file.absolutePath).use { xml ->
                val root = xml.documentElement ?: return@use
                if (root.hasAttribute(attribute)) {
                    root.removeAttribute(attribute)
                    removed++
                }
                val nodes = root.getElementsByTagName("input-method")
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    if (element.hasAttribute(attribute)) {
                        element.removeAttribute(attribute)
                        removed++
                    }
                }
            }
        }
        println("[Gboard Offline] AAPT workaround removed $removed stylus attribute(s).")
    }
}

/**
 * Bypass Gboard's Google-signature check so the re-signed copy can start beside stock Gboard.
 * Fingerprint anchors are the same stable strings used by the upstream Gboard port.
 */
private val gboardSignatureBypass = bytecodePatch(
    name = null,
    description = "Allow the re-signed Gboard clone to pass its internal signature check.",
    default = true
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val signatureClass = Fingerprint(
            strings = listOf("SignatureUtils.java", "failed to get SHA-256 digest")
        ).originalClassDef.type

        val validateSignature = Fingerprint(
            definingClass = signatureClass,
            returnType = "Z",
            parameters = listOf("Landroid/content/Context;", "Ljava/lang/String;")
        ).method

        validateSignature.returnEarly(true)
        println("[Gboard Offline] Internal signature validation bypassed.")
    }
}

/**
 * Keep a cloned package from tripping Gboard's guard when an existing Phenotype value is reset.
 * The hook is tied to the 18.8.3 flag-store method Lomn.n(Object, boolean).
 */
private val gboardPhenotypeResilience = bytecodePatch(
    name = null,
    description = "Avoid the stock Phenotype reset assertion in the isolated Gboard copy.",
    default = true
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val resetGuard = Fingerprint(
            definingClass = "Lomn;",
            name = "n",
            parameters = listOf("Ljava/lang/Object;", "Z"),
            returnType = "Z"
        ).method
        val instructions = resetGuard.implementation?.instructions
            ?: error("Phenotype reset guard has no DEX implementation")

        fun normalizedOpcode(index: Int): String =
            instructions[index].opcode.name.lowercase().replace('_', '-')

        val deepEqualsIndex = instructions.indices.firstOrNull { index ->
            index + 2 < instructions.size &&
                normalizedOpcode(index).contains("invoke-static") &&
                normalizedOpcode(index + 1).contains("move-result") &&
                normalizedOpcode(index + 2).startsWith("if-")
        } ?: error("Could not find the 18.8.3 Phenotype reset branch")

        resetGuard.removeInstruction(deepEqualsIndex + 2)
        println("[Gboard Offline] Phenotype reset assertion branch neutralized.")
    }
}

/**
 * Replace the stock launcher trampoline with a direct jump to Gboard settings.
 * The stock first-run route is tied to Google app identity and Play Services state; the isolated
 * copy should open its own settings surface instead of waiting for that route.
 */
private val gboardLauncherEntryPatch = bytecodePatch(
    name = null,
    description = "Route the cloned app's launcher entry to its own settings screen.",
    default = true
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val launcherOnResume = Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/launcher/LauncherActivity;",
            name = "onResume",
            parameters = emptyList(),
            returnType = "V"
        ).method

        launcherOnResume.addInstructions(
            0,
            """
                invoke-super {p0}, Landroid/app/Activity;->onResume()V
                new-instance v0, Landroid/content/Intent;
                invoke-direct {v0}, Landroid/content/Intent;-><init>()V
                const-string v1, "com.google.android.apps.inputmethod.latin.preference.SettingsActivity"
                invoke-virtual {v0, p0, v1}, Landroid/content/Intent;->setClassName(Landroid/content/Context;Ljava/lang/String;)Landroid/content/Intent;
                const v1, 0x10008000
                invoke-virtual {v0, v1}, Landroid/content/Intent;->setFlags(I)Landroid/content/Intent;
                const-string v1, "entry"
                const/4 v2, 0x2
                invoke-virtual {v0, v1, v2}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;
                invoke-virtual {p0, v0}, Landroid/app/Activity;->startActivity(Landroid/content/Intent;)V
                invoke-virtual {p0}, Landroid/app/Activity;->finish()V
                return-void
            """.trimIndent()
        )
        println("[Gboard Offline] Launcher entry now opens the clone's own SettingsActivity.")
    }
}

/**
 * Seed the local word-suggestion controls in the clone's own device-protected preferences.
 *
 * Gboard 18.8.3 stores these settings under the package-specific "_preferences" file.
 * A new package ID means the stock app's existing preference values are not inherited.
 * We seed only once so the user can turn suggestions off later in Gboard settings.
 */
private val gboardOfflineSuggestionDefaults = bytecodePatch(
    name = null,
    description = "Enable the local suggestion strip, word suggestions and next-word prediction by default in the new clone.",
    default = true
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val owner = mutableClassDefBy("Lpki;")
        val onCreate = owner.methods.singleOrNull {
            it.name == "onCreate" && it.returnType == "V" && it.parameterTypes.isEmpty()
        } ?: error("Gboard 18.8.3 Application startup Lpki;->onCreate()V was not found")
        check(onCreate.implementation?.registerCount == 12) {
            "Unexpected Lpki;->onCreate()V register frame"
        }
        owner.addGboardOfflineHelper(
            name = "morpheOfflineSeedSuggestionDefaults",
            parameterTypes = listOf("Landroid/content/Context;"),
            returnType = "V",
            registerCount = 9,
            body = """
                invoke-virtual {p0}, Landroid/content/Context;->createDeviceProtectedStorageContext()Landroid/content/Context;
                move-result-object v0
                if-eqz v0, :gboard_offline_use_original_context

                goto :gboard_offline_context_ready

                :gboard_offline_use_original_context
                move-object v0, p0

                :gboard_offline_context_ready
                invoke-virtual {v0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
                move-result-object v1
                const-string v3, "_preferences"
                invoke-virtual {v1, v3}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
                move-result-object v1
                const/4 v3, 0x0
                invoke-virtual {v0, v1, v3}, Landroid/content/Context;->getSharedPreferences(Ljava/lang/String;I)Landroid/content/SharedPreferences;
                move-result-object v2

                const-string v3, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v2, v3}, Landroid/content/SharedPreferences;->contains(Ljava/lang/String;)Z
                move-result v4
                if-nez v4, :gboard_offline_suggestions_done

                invoke-interface {v2}, Landroid/content/SharedPreferences;->edit()Landroid/content/SharedPreferences${'
                move-result-object v5

                const v6, 0x7f140a87
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                const/4 v4, 0x1
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const v6, 0x7f140a88
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const v6, 0x7f140a38
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;
                move-result-object v5

                const v6, 0x7f140a87
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                const/4 v4, 0x1
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences${'->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const v6, 0x7f140a88
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const v6, 0x7f140a38
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences${'
                move-result-object v5

                const v6, 0x7f140a88
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const v6, 0x7f140a38
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;
                move-result-object v5

                const v6, 0x7f140a88
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences${'->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const v6, 0x7f140a38
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences${'
                move-result-object v5

                const v6, 0x7f140a38
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;
                move-result-object v5

                const v6, 0x7f140a38
                invoke-virtual {p0, v6}, Landroid/content/Context;->getString(I)Ljava/lang/String;
                move-result-object v6
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences${'->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences${'
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;
                move-result-object v5

                const-string v6, "morphe_offline_suggestions_seeded_v1"
                invoke-interface {v5, v6, v4}, Landroid/content/SharedPreferences${'->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences${'
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences$Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;
                move-result-object v5
                invoke-interface {v5}, Landroid/content/SharedPreferences${'->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
}Editor;->apply()V

                :gboard_offline_suggestions_done
                return-void
            """.trimIndent()
        )
        onCreate.addInstructions(
            0,
            "invoke-static {p0}, Lpki;->morpheOfflineSeedSuggestionDefaults(Landroid/content/Context;)V"
        )
        println("[Gboard Offline] First-run defaults enable the suggestion strip, word suggestions and next-word prediction.")
    }
}

/**
 * Install a separately named Gboard application. The original com.google... package is not changed.
 */
val installGboardOfflineBesideOriginal = resourcePatch(
    name = "Install Gboard Offline beside original",
    description = "Clone Gboard under a separate package and launcher label; keep stock Gboard installed. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)
    dependsOn(gboardAaptWorkaround, gboardSignatureBypass, gboardPhenotypeResilience, gboardLauncherEntryPatch, gboardOfflineSuggestionDefaults)

    val packageSuffix by stringOption(
        key = "packageSuffix",
        title = "Package suffix",
        description = "Suffix appended to com.google.android.inputmethod.latin.",
        default = "offline",
        required = true,
        validator = { value -> value != null && value.matches(Regex("[a-z][a-z0-9_]*")) }
    )
    val appLabel by stringOption(
        key = "appLabel",
        title = "Application name",
        description = "Launcher name of the cloned keyboard.",
        default = "Gboard Offline",
        required = true,
        validator = { value -> !value.isNullOrBlank() }
    )

    execute {
        val cleanSuffix = packageSuffix?.trim()?.trimStart('.')?.trimEnd('.')
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]*")) }
            ?: error("Invalid package suffix: $packageSuffix")
        val newPackage = "$STOCK_PACKAGE.$cleanSuffix"
        require(newPackage != STOCK_PACKAGE) { "The clone package must differ from the stock package" }
        val displayLabel = appLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Gboard Offline"
        val manifestFile = get("AndroidManifest.xml")
        check(manifestFile.exists()) { "AndroidManifest.xml was not found" }

        var providerCount = 0
        var permissionCount = 0
        var componentCount = 0
        var xmlCount = 0

        document(manifestFile.absolutePath).use { doc ->
            val manifest = doc.documentElement ?: error("Manifest XML has no root element")
            manifest.setAttribute("package", newPackage)

            val providers = doc.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as? Element ?: continue
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.isNotBlank()) {
                    val rewritten = authorities.split(';').joinToString(";") { authority ->
                        if (authority.startsWith(STOCK_PACKAGE)) {
                            providerCount++
                            authority.replaceFirst(STOCK_PACKAGE, newPackage)
                        } else authority
                    }
                    provider.setAttribute("android:authorities", rewritten)
                }
            }

            for (tag in listOf("permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:name", name.replaceFirst(STOCK_PACKAGE, newPackage))
                        permissionCount++
                    }
                }
            }

            for (tag in listOf("activity", "activity-alias", "service", "receiver", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("android:name")
                    if (name.startsWith('.')) {
                        element.setAttribute("android:name", STOCK_PACKAGE + name)
                        componentCount++
                    }
                    val target = element.getAttribute("android:targetActivity")
                    if (target.startsWith('.')) {
                        element.setAttribute("android:targetActivity", STOCK_PACKAGE + target)
                        componentCount++
                    }
                    val process = element.getAttribute("android:process")
                    if (process.startsWith(STOCK_PACKAGE)) {
                        element.setAttribute("android:process", process.replaceFirst(STOCK_PACKAGE, newPackage))
                        componentCount++
                    }
                    // Components may refer to app-defined permissions in these attributes.
                    for (permissionAttribute in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val permission = element.getAttribute(permissionAttribute)
                        if (permission.startsWith(STOCK_PACKAGE)) {
                            element.setAttribute(permissionAttribute, permission.replaceFirst(STOCK_PACKAGE, newPackage))
                            permissionCount++
                        }
                    }
                }
            }

            // Phenotype registration metadata embeds the app id after a colon; deep-link hosts also
            // carry the stock package id. Rewrite only these app-id references, not component class names.
            val metaDataNodes = doc.getElementsByTagName("meta-data")
            for (i in 0 until metaDataNodes.length) {
                val element = metaDataNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("android:name")
                if (name.contains(":$STOCK_PACKAGE")) {
                    element.setAttribute("android:name", name.replace(":$STOCK_PACKAGE", ":$newPackage"))
                }
            }
            val dataNodes = doc.getElementsByTagName("data")
            for (i in 0 until dataNodes.length) {
                val element = dataNodes.item(i) as? Element ?: continue
                val host = element.getAttribute("android:host")
                if (host.contains("deeplink.$STOCK_PACKAGE")) {
                    element.setAttribute("android:host", host.replace("deeplink.$STOCK_PACKAGE", "deeplink.$newPackage"))
                }
            }

            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: error("Manifest has no application element")
            val nsLabel = application.getAttributeNodeNS("http://schemas.android.com/apk/res/android", "label")
            val plainLabel = application.getAttributeNode("android:label")
            when {
                nsLabel != null -> nsLabel.value = displayLabel
                plainLabel != null -> plainLabel.value = displayLabel
                else -> application.setAttribute("android:label", displayLabel)
            }
        }

        // Android authorities can also be duplicated in sync-adapter/searchable XML.
        decode("res/xml*")
        val xmlDir = get("res/xml")
        if (xmlDir.exists() && xmlDir.isDirectory) {
            val authorityAttributes = setOf("android:authorities", "authorities", "android:contentAuthority", "contentAuthority")
            xmlDir.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { file ->
                if (!file.readText().contains(STOCK_PACKAGE)) return@forEach
                var touched = false
                document(file.absolutePath).use { doc ->
                    val nodes = doc.getElementsByTagName("*")
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as? Element ?: continue
                        for (attr in authorityAttributes) {
                            if (!element.hasAttribute(attr)) continue
                            val value = element.getAttribute(attr)
                            if (value.contains(STOCK_PACKAGE)) {
                                element.setAttribute(attr, value.replace(STOCK_PACKAGE, newPackage))
                                touched = true
                            }
                        }
                    }
                }
                if (touched) xmlCount++
            }
        }

        println("[Gboard Offline] Cloned package=$newPackage label='$displayLabel'; providers=$providerCount permissions=$permissionCount components=$componentCount xml=$xmlCount")
    }
}

/**
 * Remove GIF/sticker UI entries instead of merely disabling their network-backed contents.
 * The exact 18.8.3 targets are the expression corpus list and Access Point order catalog.
 */
val disableGifsAndStickersKeepEmoji = bytecodePatch(
    name = "Disable GIFs and Stickers (keep Emoji)",
    description = "Hide GIF/sticker buttons and bottom tabs, suppress sticker/GIF suggestions, and retain normal Emoji.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        val flagGetter = Fingerprint(
            definingClass = "Lomn;",
            name = "g",
            parameters = emptyList(),
            returnType = "Ljava/lang/Object;"
        ).method

        flagGetter.addInstructions(
            0,
            """
                iget-object v0, p0, Lomn;->a:Ljava/lang/String;

                const-string v1, "$FLAG_DISABLE_GIFS_STICKERS"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "hide_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_true

                const-string v1, "enable_sticker_predictions_while_typing"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_contextual_gif_search_query_suggestion"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_proactive_gif_categories_with_icon"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_gifs"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_tenor_trending_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_gif_categories"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_custom_sticker_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "emotion_model_enabled_in_gif_tab"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "enable_sticker_share_usage_histogram"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                const-string v1, "add_featured_pack_on_sticker_share"
                invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-nez v1, :gboard_offline_force_false

                goto :gboard_offline_keep_original_flag

                :gboard_offline_force_true
                const/4 v0, 0x1
                goto :gboard_offline_return_flag

                :gboard_offline_force_false
                const/4 v0, 0x0

                :gboard_offline_return_flag
                invoke-static {v0}, Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;
                move-result-object p0
                return-object p0

                :gboard_offline_keep_original_flag
            """.trimIndent()
        )

        patchExpressionFooterTabs()
        patchAccessPointCatalog()
        println("[Gboard Offline] Forced GIF/sticker flags off and removed GIF/sticker tabs and Access Point tokens.")
    }
}

private fun BytecodePatchContext.patchExpressionFooterTabs() {
    val owner = mutableClassDefBy("Lgzo;")
    val method = owner.methods.singleOrNull {
        it.name == "a" &&
            it.returnType == "Lwyx;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
    } ?: error("Gboard 18.8.3 expression footer factory Lgzo;->a(EditorInfo,Z) was not found")

    val implementation = method.implementation
        ?: error("Expression footer factory has no DEX implementation")
    check(implementation.registerCount == 14) {
        "Unexpected Gboard 18.8.3 expression footer register layout: ${implementation.registerCount}"
    }
    val instructions = implementation.instructions
    val returnIndices = instructions.indices.filter { index ->
        instructions[index].opcode.name == "RETURN_OBJECT"
    }
    check(returnIndices.size == 1) { "Expression footer factory must have one object return" }
    val returnIndex = returnIndices.single()
    val returnRegister = (instructions[returnIndex] as? OneRegisterInstruction)?.registerA
        ?: error("Expression footer return register is unavailable")
    check(returnRegister == 11) {
        "Unexpected expression footer return register: v$returnRegister"
    }

    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterExpressionTabs",
        parameterTypes = listOf("Ljava/util/List;"),
        returnType = "Lwyx;",
        registerCount = 7,
        body = """
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_expression_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_expression_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Lojs;
            if-eqz v3, :gboard_offline_expression_keep
            check-cast v2, Lojs;
            iget-object v3, v2, Lojs;->c:Lqge;
            if-eqz v3, :gboard_offline_expression_keep
            iget-object v3, v3, Lqge;->m:Ljava/lang/String;
            if-eqz v3, :gboard_offline_expression_keep
            const-string v4, "gif_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed
            const-string v4, "sticker_search_result"
            invoke-virtual {v4, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_expression_removed

            :gboard_offline_expression_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_removed
            const/4 v5, 0x1
            goto :gboard_offline_expression_loop

            :gboard_offline_expression_done
            if-eqz v5, :gboard_offline_expression_unchanged
            invoke-static {v0}, Lwyx;->n(Ljava/util/Collection;)Lwyx;
            move-result-object v0
            return-object v0

            :gboard_offline_expression_unchanged
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        returnIndex,
        """
            invoke-static {v$returnRegister}, Lgzo;->morpheOfflineFilterExpressionTabs(Ljava/util/List;)Lwyx;
            move-result-object v$returnRegister
        """.trimIndent()
    )
}

private fun BytecodePatchContext.patchAccessPointCatalog() {
    val owner = mutableClassDefBy("Lmwr;")
    val method = owner.methods.singleOrNull {
        it.name == "m" &&
            it.returnType == "Lmwr;" &&
            it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf(
                    "Landroid/content/Context;",
                    "Lnki;",
                    "Loam;",
                    "Lxaf;",
                    "Lxaf;"
                )
    } ?: error("Gboard 18.8.3 Access Point order factory Lmwr;->m(...) was not found")

    check(method.implementation != null) { "Access Point order factory has no DEX implementation" }
    owner.addGboardOfflineHelper(
        name = "morpheOfflineFilterAccessPoints",
        parameterTypes = listOf("Lxaf;"),
        returnType = "Lxaf;",
        registerCount = 7,
        body = """
            if-eqz p0, :gboard_offline_access_return_original
            new-instance v0, Ljava/util/ArrayList;
            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
            const/4 v5, 0x0
            invoke-interface {p0}, Ljava/util/Collection;->iterator()Ljava/util/Iterator;
            move-result-object v1

            :gboard_offline_access_loop
            invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z
            move-result v2
            if-eqz v2, :gboard_offline_access_done
            invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;
            move-result-object v2
            instance-of v3, v2, Ljava/lang/String;
            if-eqz v3, :gboard_offline_access_keep
            check-cast v2, Ljava/lang/String;

            const-string v3, "gif_search"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "gif_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            const-string v3, "sticker_search_result"
            invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v4
            if-nez v4, :gboard_offline_access_removed

            :gboard_offline_access_keep
            invoke-interface {v0, v2}, Ljava/util/Collection;->add(Ljava/lang/Object;)Z
            move-result v4
            goto :gboard_offline_access_loop

            :gboard_offline_access_removed
            const/4 v5, 0x1
            goto :gboard_offline_access_loop

            :gboard_offline_access_done
            if-eqz v5, :gboard_offline_access_return_original
            invoke-static {v0}, Lxaf;->n(Ljava/util/Collection;)Lxaf;
            move-result-object v0
            return-object v0

            :gboard_offline_access_return_original
            move-object v0, p0
            return-object v0
        """.trimIndent()
    )

    method.addInstructions(
        0,
        """
            move-object/from16 v0, p3
            invoke-static {v0}, Lmwr;->morpheOfflineFilterAccessPoints(Lxaf;)Lxaf;
            move-result-object v0
            move-object/from16 p3, v0
        """.trimIndent()
    )
}

private fun MutableClass.addGboardOfflineHelper(
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: String
) {
    check(methods.none {
        it.name == name &&
            it.returnType == returnType &&
            it.parameterTypes.map { parameter -> parameter.toString() } == parameterTypes
    }) { "Gboard Offline helper collision: $type->$name" }

    val helper = ImmutableMethod(
        type,
        name,
        parameterTypes.map { ImmutableMethodParameter(it, null, null) },
        returnType,
        AccessFlags.PRIVATE.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(registerCount)
    ).toMutable()

    helper.addInstructions(0, body.trimIndent())
    methods.add(helper)
}

/**
 * Blocks identified telemetry paths observed in the matching 18.8.3 release smali tree.
 * This is targeted suppression, not a global firewall and not a guarantee of zero network traffic.
 */
val blockIdentifiedTelemetry = bytecodePatch(
    name = "Block identified telemetry and diagnostic upload paths",
    description = "Suppress identified Gboard reporting paths. Normally selected through the complete offline suite.",
    default = false
) {
    compatibleWith(GBOARD_1883_RELEASE)

    execute {
        // ClearcutLoggerFactory.shouldNotCreateLogger(): returning true prevents logger creation.
        Fingerprint(
            definingClass = "Lqiq;",
            name = "b",
            parameters = emptyList(),
            returnType = "Z"
        ).method.returnEarly(true)

        // ClearcutMetricSnapshotTransmitter.a(Context, Snapshot): return an already-completed no-op future.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/clearcut/ClearcutMetricSnapshotTransmitter;",
            name = "a",
            parameters = listOf("Landroid/content/Context;", "Lvbz;"),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            "sget-object v0, Lybx;->a:Lycb;\nreturn-object v0"
        )

        // DailyPingWorker.c(): return WorkManager's successful Result without reporting a ping.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/dailyping/DailyPingWorker;",
            name = "c",
            parameters = emptyList(),
            returnType = "Lycb;"
        ).method.addInstructions(
            0,
            """
                new-instance v0, Lcvw;
                invoke-direct {v0}, Lcvw;-><init>()V
                new-instance v1, Lybx;
                invoke-direct {v1, v0}, Lybx;-><init>(Ljava/lang/Object;)V
                return-object v1
            """.trimIndent()
        )

        // Primes broadcast transmitter.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/transmitter/LifeboatReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // AppDoctor remote diagnostic/fix receiver.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/appdoctor/AppDoctorReceiver;",
            name = "onReceive",
            parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;"),
            returnType = "V"
        ).method.returnEarly()

        // Prevent starting the native crash sidecar reporting thread.
        Fingerprint(
            definingClass = "Lcom/google/android/libraries/performance/primes/metrics/crash/NativeCrashHandlerImpl;",
            name = "a",
            parameters = listOf("Luxe;"),
            returnType = "V"
        ).method.returnEarly()

        // Do not launch Google's survey/reporting widget URL from Gboard UI.
        Fingerprint(
            definingClass = "Lnrp;",
            name = "ax",
            parameters = listOf("Landroid/content/Context;", "Landroid/net/Uri;"),
            returnType = "V"
        ).method.returnEarly()

        println("[Gboard Offline] Applied 7 telemetry/diagnostic hooks verified against the 18.8.3 release smali tree.")
    }
}
