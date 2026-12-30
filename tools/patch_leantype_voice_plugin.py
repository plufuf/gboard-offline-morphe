#!/usr/bin/env python3
"""Apply the small Gboard-host adapter patch to the pinned GPL-3.0 LeanType Voice Plugin source."""
from pathlib import Path
import sys

root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
caller = root / "app/src/main/java/com/leanbitlab/leantype/voice/offline/security/CallerCheck.kt"
source = caller.read_text(encoding="utf-8")
old = """    internal fun isTrusted(packages: List<String>, debugBuild: Boolean, certsOf: (String) -> Set<String>): Boolean =
        packages.any { it in HOST_PACKAGES && (debugBuild || RELEASE_CERT in certsOf(it)) }"""
new = """    internal fun isTrusted(packages: List<String>, debugBuild: Boolean, certsOf: (String) -> Set<String>): Boolean =
        packages.any { it in HOST_PACKAGES && (debugBuild || RELEASE_CERT in certsOf(it)) } ||
            (debugBuild && packages.any { it.startsWith("com.google.android.inputmethod.latin.") })"""
if new not in source:
    if old not in source:
        raise SystemExit("CallerCheck.kt no longer matches the pinned upstream revision")
    caller.write_text(source.replace(old, new), encoding="utf-8")

activity = root / "app/src/main/java/com/leanbitlab/leantype/voice/offline/ModelImportActivity.kt"
activity.write_text("""// SPDX-License-Identifier: GPL-3.0-only
package com.leanbitlab.leantype.voice.offline

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.leanbitlab.leantype.voice.IVoiceEngine
import com.leanbitlab.leantype.voice.ModelImportRequest
import com.leanbitlab.leantype.voice.ModelState
import com.leanbitlab.leantype.voice.VoiceConstants

/** Tiny offline model manager so the Gboard companion is usable without installing LeanType. */
class ModelImportActivity : Activity() {
    private lateinit var status: TextView
    private var engine: IVoiceEngine? = null
    private var bound = false
    private val pickModel = 401

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            engine = IVoiceEngine.Stub.asInterface(binder)
            refreshStatus()
        }
        override fun onServiceDisconnected(name: ComponentName?) { engine = null; status.text = "Whisper service disconnected." }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
        }
        root.addView(TextView(this).apply {
            text = "Gboard Offline · Whisper Engine"
            textSize = 22f
        })
        root.addView(TextView(this).apply {
            text = "Import a multilingual GGML/GGUF Whisper model. Recognition runs locally on this device."
            textSize = 15f
        })
        status = TextView(this).apply { textSize = 15f; text = "Connecting to local speech engine…" }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "Import Whisper model (.bin / .gguf)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, pickModel)
            }
        })
        root.addView(Button(this).apply {
            text = "Refresh model status"
            setOnClickListener { refreshStatus() }
        })
        setContentView(root)
        bound = bindService(Intent(this, VoiceEngineService::class.java), connection, BIND_AUTO_CREATE)
        if (!bound) status.text = "Could not bind the local Whisper service."
    }

    private fun refreshStatus() {
        val active = engine ?: return
        Thread {
            val message = try {
                val info = active.getInfo()
                val model = active.getModelState(VoiceConstants.ENGINE_WHISPER)
                val state = when (model.state) {
                    ModelState.STATE_READY -> "READY"
                    ModelState.STATE_LOADING -> "IMPORTING"
                    ModelState.STATE_ERROR -> "ERROR"
                    else -> "MISSING"
                }
                "${info.displayName}\\nModel: $state\\n${model.message ?: ""}"
            } catch (error: Exception) {
                "Could not read model state: ${error.message}"
            }
            runOnUiThread { status.text = message }
        }.start()
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickModel || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            try {
                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("The selected model file could not be opened.")
                val request = ModelImportRequest(
                    VoiceConstants.ENGINE_WHISPER,
                    null,
                    null,
                    descriptor.statSize,
                    descriptor
                )
                val active = engine ?: throw IllegalStateException("Whisper service is not connected.")
                try {
                    active.importModel(request)
                } finally {
                    descriptor.close()
                }
                runOnUiThread { status.text = "Model import started. Keep this companion open, then refresh the status." }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "Model import failed: ${error.message}"
                    Toast.makeText(this, "Could not import Whisper model.", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    override fun onDestroy() {
        if (bound) {
            try { unbindService(connection) } catch (_: Exception) {}
            bound = false
        }
        super.onDestroy()
    }
}
""", encoding="utf-8")

manifest = root / "app/src/main/AndroidManifest.xml"
xml = manifest.read_text(encoding="utf-8")

# CallerCheck uses PackageManager.getPackagesForUid(Binder.getCallingUid()).
# On Android 11+, visibility is filtered unless the companion declares the IME
# service action. Every Gboard clone exposes this exact action, regardless of suffix.
ime_query = """        <intent>
            <action android:name="android.view.InputMethod" />
        </intent>
"""
if "android.view.InputMethod" not in xml:
    if "</queries>" in xml:
        xml = xml.replace("</queries>", ime_query + "    </queries>", 1)
    else:
        application_tag = "    <application"
        if application_tag not in xml:
            raise SystemExit("Voice plugin manifest does not contain <application>")
        query_block = "    <queries>\\n" + ime_query + "    </queries>\\n"
        xml = xml.replace(application_tag, query_block + application_tag, 1)

activity_tag = """        <activity
            android:name=".ModelImportActivity"
            android:exported="true"
            android:label="Gboard Offline Whisper Engine">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
"""
if "ModelImportActivity" not in xml:
    marker = "    </application>"
    if marker not in xml:
        raise SystemExit("Voice plugin manifest does not contain </application>")
    xml = xml.replace(marker, activity_tag + marker)
    manifest.write_text(xml, encoding="utf-8")

tests = root / "app/src/test/java/com/leanbitlab/leantype/voice/offline/security/CallerCheckTest.kt"
test_source = tests.read_text(encoding="utf-8")
test_name = "gboardClonePackageIsTrustedOnlyByDebugPlugin"
if test_name not in test_source:
    closing = test_source.rfind("}")
    if closing < 0:
        raise SystemExit("CallerCheckTest.kt has no closing class brace")
    test_case = """
    @Test fun gboardClonePackageIsTrustedOnlyByDebugPlugin() {
        val clone = listOf("com.google.android.inputmethod.latin.plu4ick")
        assertTrue(CallerCheck.isTrusted(clone, true) { other })
        assertFalse(CallerCheck.isTrusted(clone, false) { release })
    }
"""
    test_source = test_source[:closing] + test_case + test_source[closing:]
    tests.write_text(test_source, encoding="utf-8")

print("Patched pinned LeanType Voice Plugin: debug-only Gboard clone IPC allowlist and standalone Whisper model importer.")
