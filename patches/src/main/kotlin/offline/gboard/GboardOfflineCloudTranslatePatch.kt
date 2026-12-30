package offline.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.SupportedAbi
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private val GBOARD_CLOUD_TRANSLATE_TARGET = Compatibility(
    name = "Gboard 18.8.3 release (arm64-v8a)",
    packageName = "com.google.android.inputmethod.latin",
    apkFileType = ApkFileType.APK,
    appIconColor = 0x4285F4,
    targets = listOf(
        AppTarget(
            version = "18.8.3.1022711984-release-arm64-v8a",
            versionCodes = mapOf(SupportedAbi.ARM64_V8A to 176125038)
        )
    )
)

/**
 * Disable Gboard's stock Google translation route in the exact 18.8.3 target.
 *
 * The feature flag gates the native extension, and Lkmb.an(String) is its translateAsync
 * network entry. Removing only the visible token would leave that request path available.
 */
val gboardOfflineDisableGoogleTranslate = bytecodePatch(
    name = null,
    description = "Disable Gboard's stock Google translation feature and network request entry.",
    default = true
) {
    compatibleWith(GBOARD_CLOUD_TRANSLATE_TARGET)

    execute {
        val flagClass = mutableClassDefBy("Lklj;")
        val initializer = flagClass.methods.singleOrNull {
            it.name == "<clinit>" && it.returnType == "V" && it.parameterTypes.isEmpty()
        } ?: error("Gboard 18.8.3 Translate flag initializer Lklj;-><clinit>()V was not found")
        val flagInstructions = initializer.implementation?.instructions
            ?: error("Gboard Translate flag initializer has no DEX body")

        val flagCall = flagInstructions.indices.singleOrNull { index ->
            val method = (flagInstructions[index] as? ReferenceInstruction)?.reference as? MethodReference
            flagInstructions[index].opcode == Opcode.INVOKE_STATIC &&
                method?.definingClass == "Lomk;" &&
                method.name == "a" &&
                method.parameterTypes.map(CharSequence::toString) ==
                    listOf("Ljava/lang/String;", "Z") &&
                method.returnType == "Lomh;"
        } ?: error("Gboard config_translate flag registration call changed")

        val keyLoads = (0 until flagCall).filter { index ->
            val reference = (flagInstructions[index] as? ReferenceInstruction)?.reference as? StringReference
            flagInstructions[index].opcode == Opcode.CONST_STRING &&
                reference?.string == "config_translate"
        }
        check(keyLoads.size == 1) {
            "Expected one config_translate key in Lklj; initializer, found ${keyLoads.size}"
        }

        val callRegisters = flagInstructions[flagCall] as? FiveRegisterInstruction
            ?: error("config_translate call is not a five-register invoke")
        val booleanRegister = callRegisters.registerD
        initializer.addInstructions(flagCall, "const/4 v$booleanRegister, 0x0")

        // Also neutralize the extension's only request entry if a stored/server flag is stale.
        val translateExtension = mutableClassDefBy("Lkmb;")
        val request = translateExtension.methods.singleOrNull {
            it.name == "an" && it.returnType == "V" &&
                it.parameterTypes.map(CharSequence::toString) == listOf("Ljava/lang/String;")
        } ?: error("Gboard 18.8.3 TranslateUiExtension translateAsync entry Lkmb;->an(String)V changed")
        check(request.implementation != null) { "Google Translate request entry has no DEX body" }
        request.addInstructions(0, "return-void")

        println("[Gboard Offline] Google Translate disabled: config_translate=false and Lkmb;->an(String)V blocked.")
    }
}
