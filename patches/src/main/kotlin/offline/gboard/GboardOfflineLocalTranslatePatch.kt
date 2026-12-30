package offline.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import java.io.ByteArrayInputStream
import java.io.InputStream

private const val PATCH_CLASSES_GETTER = "getPatchClasses\$morphe_patcher"
private const val OPCODES_GETTER = "getOpcodes\$morphe_patcher"

internal val gboardOfflineRuntimeCarrierPatch = bytecodePatch(
    name = null,
    description = "Merge the Gboard Offline Local Model Host runtime into the target DEX."
) {
    execute {
        mergeBundledExtension(this, "extensions/gboard-offline.rve")
    }
}

private fun mergeBundledExtension(context: BytecodePatchContext, extension: String) {
    val resourceClassLoader = object {}.javaClass.classLoader
    val runtimeClassLoader = context.javaClass.classLoader
    val extensionStream = resourceClassLoader.getResourceAsStream(extension)
        ?: error("Extension \"$extension\" not found")
    try {
        val extensionBytes = extensionStream.readBytes()
        val patchClasses = context.javaClass.getMethod(PATCH_CLASSES_GETTER).invoke(context)
        val classDefClass = Class.forName("com.android.tools.smali.dexlib2.iface.ClassDef", false, runtimeClassLoader)
        val rawDexClass = runCatching {
            Class.forName("lanchon.multidexlib2.RawDexIO", false, runtimeClassLoader)
        }.getOrNull()
        val opcodes = context.javaClass.getMethod(OPCODES_GETTER).invoke(context)
        val extensionDex = if (rawDexClass != null) {
            val read = runCatching {
                rawDexClass.getMethod("readRawDexFile", ByteArray::class.java, Integer.TYPE, opcodes.javaClass)
            }.getOrNull()
            if (read != null) read.invoke(null, extensionBytes, 0, opcodes)
            else readDexFallback(extensionBytes, opcodes, runtimeClassLoader)
        } else readDexFallback(extensionBytes, opcodes, runtimeClassLoader)

        val classes = extensionDex.javaClass.getMethod("getClasses").invoke(extensionDex) as Iterable<*>
        val lookup = patchClasses.javaClass.getMethod("classByOrNull", String::class.java)
        val add = patchClasses.javaClass.getMethod("addClass\$morphe_patcher", classDefClass)
        val mergerClass = Class.forName("app.morphe.patcher.util.ClassMerger", false, runtimeClassLoader)
        val merger = mergerClass.getField("INSTANCE").get(null)
        val merge = mergerClass.getMethod("merge", classDefClass, classDefClass, context.javaClass)
        for (entry in classes) {
            if (entry == null) continue
            val type = classDefClass.getMethod("getType").invoke(entry) as String
            val existing = lookup.invoke(patchClasses, type)
            if (existing == null) add.invoke(patchClasses, entry)
            else {
                val merged = merge.invoke(merger, existing, entry, context)
                if (merged !== existing) add.invoke(patchClasses, merged)
            }
        }
    } finally {
        extensionStream.close()
    }
}

private fun readDexFallback(bytes: ByteArray, opcodes: Any, loader: ClassLoader): Any {
    val dexClass = Class.forName("com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile", false, loader)
    val method = dexClass.getMethod("fromInputStream", opcodes.javaClass, InputStream::class.java)
    return ByteArrayInputStream(bytes).use { method.invoke(null, opcodes, it) }
}

val gboardOfflineLocalTranslatePatch = bytecodePatch(
    name = "Local AI Translate (Local Model Host)",
    description = "Adds an AI Translate button backed only by the Local Model Host Binder API. Includes preview and editor-change protection.",
    default = false
) {
    compatibleWith(Compatibility(
        name = "Gboard 18.8.3 release (arm64-v8a)",
        packageName = "com.google.android.inputmethod.latin",
        apkFileType = ApkFileType.APK,
        appIconColor = 0x4285F4,
        targets = listOf(AppTarget(
            version = "18.8.3.1022711984-release-arm64-v8a",
            versionCodes = mapOf(app.morphe.patcher.patch.SupportedAbi.ARM64_V8A to 176125038)
        ))
    ))
    dependsOn(gboardOfflineRuntimeCarrierPatch, disableGifsAndStickersKeepEmoji, gboardOfflineDisableGoogleTranslate)

    execute {
        // Add our token to the Gboard Access Point ordering catalogue.
        val catalogOwner = mutableClassDefBy("Lmwr;")
        val catalogFactory = catalogOwner.methods.singleOrNull {
            it.name == "m" && it.returnType == "Lmwr;" &&
                it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/content/Context;", "Lnki;", "Loam;", "Lxaf;", "Lxaf;")
        } ?: error("18.8.3 Access Point catalog factory changed")
        catalogFactory.addInstructions(0, """
            move-object/from16 v0, p0
            move-object/from16 v1, p3
            invoke-static {v0, v1}, Loffline/gboard/runtime/GboardOfflineTranslateRuntime;->includeOrderCatalog(Landroid/content/Context;Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v0
            move-object/from16 p3, v0
            check-cast p3, Lxaf;
        """.trimIndent())

        // Register the toolbar action after Gboard's native controller is ready.
        val controllerOwner = mutableClassDefBy("Lmyf;")
        val controllerConstructor = controllerOwner.methods.singleOrNull {
            it.name == "<init>" && it.returnType == "V" &&
                it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/content/Context;", "Lmzl;")
        } ?: error("18.8.3 Access Point controller constructor changed")
        val controllerInstructions = controllerConstructor.implementation?.instructions
            ?: error("Access Point controller constructor has no body")
        // dexlib's Opcode.name spelling can differ across the Morphe smali build:
        // normalize both enum-style RETURN_VOID and textual return-void forms.
        val controllerReturns = controllerInstructions.indices.filter { index ->
            controllerInstructions[index].opcode.name.lowercase().replace('_', '-') == "return-void"
        }
        check(controllerReturns.isNotEmpty()) {
            "Access Point controller constructor has no return-void exit"
        }
        val afterControllerCreated =
            "invoke-static {p0, p1}, Loffline/gboard/runtime/GboardOfflineTranslateRuntime;->afterControllerCreated(Ljava/lang/Object;Landroid/content/Context;)V"
        // Insert before every exit, not just an assumed single return. Work backwards so
        // earlier instruction indices remain stable as instructions are inserted.
        controllerReturns.asReversed().forEach { returnIndex ->
            controllerConstructor.addInstructions(returnIndex, afterControllerCreated)
        }

        // Keep the live InputMethodService reference only for the active editor session.
        val imeOwner = mutableClassDefBy("Lpki;")
        val onStartInput = imeOwner.methods.singleOrNull {
            it.name == "onStartInput" && it.returnType == "V" &&
                it.parameterTypes.map { parameter -> parameter.toString() } ==
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
        } ?: error("Gboard 18.8.3 InputMethodService onStartInput changed")
        onStartInput.addInstructions(
            0,
            "invoke-static {p0}, Loffline/gboard/runtime/GboardOfflineTranslateRuntime;->onInputStarted(Ljava/lang/Object;)V"
        )
        val onFinishInput = imeOwner.methods.singleOrNull {
            it.name == "onFinishInput" && it.returnType == "V" && it.parameterTypes.isEmpty()
        } ?: error("Gboard 18.8.3 InputMethodService onFinishInput changed")
        onFinishInput.addInstructions(
            0,
            "invoke-static {p0}, Loffline/gboard/runtime/GboardOfflineTranslateRuntime;->onInputFinished(Ljava/lang/Object;)V"
        )
        println("[Gboard Offline] Local Model Host Binder Translate entry and editor lifecycle hooks installed.")
    }
}
