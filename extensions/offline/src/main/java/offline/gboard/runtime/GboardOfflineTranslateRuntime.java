package offline.gboard.runtime;

import android.content.ComponentName;
import android.content.Context;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Icon;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.util.Log;

import app.johninnl.modelhost.api.ConnectionListener;
import app.johninnl.modelhost.api.HostCapabilities;
import app.johninnl.modelhost.api.HostException;
import app.johninnl.modelhost.api.HostSession;
import app.johninnl.modelhost.api.HostStatus;
import app.johninnl.modelhost.api.ModelHostClient;
import app.johninnl.modelhost.api.ProviderDiscovery;
import app.johninnl.modelhost.api.RequestHandle;
import app.johninnl.modelhost.api.SessionOptions;
import app.johninnl.modelhost.api.SpeechSession;
import app.johninnl.modelhost.api.TaskRequests;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.Arrays;

/**
 * Local-only Translate Access Point for the cloned Gboard 18.8.3.
 * There is deliberately no HTTP/Google fallback. Input is sent only to
 * the explicitly verified Local Model Host Binder service.
 */
public final class GboardOfflineTranslateRuntime {
    private static final String TAG = "GboardOffline";
    private static final String TOKEN = "gboard_offline_ai_translate";
    private static final String HOST_PACKAGE = "app.johninnl.modelhost";
    private static final String HOST_SERVICE = "app.johninnl.modelhost.service.ModelHostService";
    private static final String HOST_SIGNER = "1c45e972f387160e6994391954d0f1ebd983a2b0ab506e444645f4ca9f47bdc4";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(new WorkerThreadFactory("gboard-offline-local-ai"));
    private static final ExecutorService VOICE_WORK = Executors.newSingleThreadExecutor(new WorkerThreadFactory("gboard-offline-voice"));

    private static volatile WeakReference<InputMethodService> activeService = new WeakReference<>(null);
    private static volatile ModelHostClient client;
    private static volatile HostSession session;
    private static volatile boolean connecting;
    private static volatile PopupWindow activePanel;
    private static volatile ModelHostClient speechClient;
    private static volatile SpeechSession speechSession;
    private static volatile boolean speechConnecting;
    private static volatile boolean speechReady;
    private static volatile boolean voiceActive;
    private static volatile AudioRecord activeRecorder;
    private static volatile VoiceTarget activeVoiceTarget;
    private static volatile PopupWindow voicePanel;
    private static volatile TextView voiceStatusView;
    private static volatile TextView voiceTranscriptView;
    private static volatile Button voiceToggleButton;
    private static volatile Button voiceApplyButton;
    private static volatile boolean voiceAutoStartRequested;
    private static volatile String voiceTranscript = "";
    private static volatile String speechFailure;

    private static final int SPEECH_SAMPLE_RATE = 16000;
    private static final int SPEECH_CHUNK_SAMPLES = 8000;
    private static final int SPEECH_ACK_TIMEOUT_SECONDS = 12;

    private GboardOfflineTranslateRuntime() {}

    private static final class WorkerThreadFactory implements ThreadFactory {
        private final String threadName;
        WorkerThreadFactory(String threadName) { this.threadName = threadName; }
        @Override
        public Thread newThread(Runnable runnable) {
            return new Thread(runnable, threadName);
        }
    }

    /**
     * Append the local Translate action before Gboard snapshots its native allow-list.
     * This operates on the exact String[] returned by Resources.getStringArray.
     */
    public static String[] appendLocalTranslateAction(String[] entries) {
        if (entries == null) return new String[] { TOKEN };
        for (String entry : entries) {
            if (TOKEN.equals(entry)) return entries;
        }
        String[] updated = Arrays.copyOf(entries, entries.length + 1);
        updated[entries.length] = TOKEN;
        Log.i(TAG, "Added Local AI Translate token to Gboard's native Access Point allow-list.");
        return updated;
    }

    public static Object includeOrderCatalog(Context context, Object original) {
        // This DEX extension is merged only into the clone. Morphe permits a configurable
        // package suffix, so hard-coding ".offline" silently disabled the toolbar action.
        if (context == null || !(original instanceof java.util.Collection<?>)) return original;
        try {
            java.util.ArrayList<Object> items = new java.util.ArrayList<>((java.util.Collection<?>) original);
            // The stock token routes into Gboard's Google-backed TranslateUiExtension.
            items.remove("translate");
            if (!items.contains(TOKEN)) items.add(TOKEN);
            Class<?> catalog = Class.forName("xaf", false, original.getClass().getClassLoader());
            Method copy = catalog.getDeclaredMethod("n", java.util.Collection.class);
            copy.setAccessible(true);
            Object updated = copy.invoke(null, items);
            Log.i(TAG, "Local AI Translate catalog registered; stock cloud token removed=" +
                !items.contains("translate") + ", local token present=" + items.contains(TOKEN));
            return updated;
        } catch (Throwable error) {
            Log.w(TAG, "Could not add Local AI Translate token to the Access Point catalog.", error);
            return original;
        }
    }

    /** Called after the native Access Point controller is constructed. */
    public static void afterControllerCreated(Object controller, Context context) {
        // The extension is present only in the patched clone; its package suffix is configurable.
        if (controller == null || context == null) return;
        try {
            ClassLoader loader = controller.getClass().getClassLoader();
            Class<?> descriptor = Class.forName("mvd", false, loader);
            Class<?> builderType = Class.forName("muy", false, loader);
            Class<?> controllerType = Class.forName("myf", false, loader);

            Method factory = descriptor.getDeclaredMethod("c");
            Method setToken = builderType.getDeclaredMethod("l", String.class);
            Method setIcon = builderType.getDeclaredMethod("i", int.class);
            Method setClick = builderType.getDeclaredMethod("q", Runnable.class);
            Method build = builderType.getDeclaredMethod("a");
            Method register = controllerType.getDeclaredMethod("g", descriptor, boolean.class);
            Field iconField = builderType.getDeclaredField("c");
            Field titleField = builderType.getDeclaredField("d");
            for (AccessibleObjectHolder holder : new AccessibleObjectHolder[] {
                    new AccessibleObjectHolder(factory), new AccessibleObjectHolder(setToken),
                    new AccessibleObjectHolder(setIcon), new AccessibleObjectHolder(setClick),
                    new AccessibleObjectHolder(build), new AccessibleObjectHolder(register),
                    new AccessibleObjectHolder(iconField), new AccessibleObjectHolder(titleField) }) {
                holder.makeAccessible();
            }

            Object builder = factory.invoke(null);
            setToken.invoke(builder, TOKEN);
            setIcon.invoke(builder, 0);
            // Use a stable Android system drawable. The previous 0x7f0804b7
            // was an Apktool dummy ID with no drawable payload in Gboard 18.8.3;
            // Icon.createWithResource(context, id) threw and aborted the entire
            // Access Point registration, hiding both Translate and Voice typing.
            iconField.set(builder, Icon.createWithResource("android", android.R.drawable.ic_menu_edit));
            titleField.set(builder, "AI Translate");
            setClick.invoke(builder, (Runnable) () -> MAIN.post(GboardOfflineTranslateRuntime::openTranslationAction));
            Object accessPoint = build.invoke(builder);
            register.invoke(controller, accessPoint, false);
            Log.i(TAG, "Local AI Translate Access Point registered with Gboard.");
        } catch (Throwable error) {
            android.util.Log.w(TAG, "Could not register Local AI Translate Access Point", error);
        }
    }

    public static void onInputStarted(Object receiver) {
        if (receiver instanceof InputMethodService) {
            activeService = new WeakReference<>((InputMethodService) receiver);
        }
    }

    public static void onInputFinished(Object receiver) {
        InputMethodService current = activeService.get();
        if (current == receiver) {
            activeService.clear();
            stopVoiceCapture();
            closePanel();
            releaseHost();
            releaseSpeechHost();
        }
    }

    /** One tap: translate the selected text, or the entire current editable draft. */
    private static void openTranslationAction() {
        InputMethodService ime = activeService.get();
        if (ime == null || !ime.isInputViewShown()) {
            toast(ime, "The keyboard editor is not active.");
            return;
        }
        Snapshot snapshot = Snapshot.capture(ime);
        if (snapshot == null || snapshot.text.trim().isEmpty()) {
            toast(ime, "Type text first, or select the text to translate.");
            return;
        }
        LinearLayout root = panelRoot(ime);
        addLabel(ime, root, "AI Translate · Local Model Host", 17, true);
        addLabel(ime, root, "Translating to Russian on this device…", 14, false);
        PopupWindow panel = showPanel(ime, root);
        activePanel = panel;
        startTranslate(snapshot, "Russian", panel);
    }

    private static void openToolsPanel() {
        InputMethodService ime = activeService.get();
        if (ime == null || !ime.isInputViewShown()) {
            toast(ime, "Open the keyboard first.");
            return;
        }
        LinearLayout root = panelRoot(ime);
        addLabel(ime, root, "AI tools · Local Model Host", 18, true);
        addLabel(ime, root, "Local translation and voice typing. Audio and text stay on this device.", 14, false);
        Button translate = button(ime, "Translate selected text");
        Button voice = button(ime, "Voice typing");
        Button cancel = button(ime, "Cancel");
        root.addView(translate);
        root.addView(voice);
        root.addView(cancel);
        PopupWindow panel = showPanel(ime, root);
        translate.setOnClickListener(v -> {
            Snapshot snapshot = Snapshot.capture(ime);
            if (snapshot == null) {
                toast(ime, "Select text first, then choose Translate.");
                return;
            }
            panel.dismiss();
            MAIN.post(() -> openTranslationPanel(snapshot));
        });
        voice.setOnClickListener(v -> {
            panel.dismiss();
            MAIN.post(GboardOfflineTranslateRuntime::openVoicePanel);
        });
        cancel.setOnClickListener(v -> panel.dismiss());
    }

    private static void openTranslationPanel(Snapshot snapshot) {
        InputMethodService ime = snapshot.ime;
        if (!snapshot.isCurrent()) {
            toast(ime, "The selected text changed. Select it again.");
            return;
        }
        LinearLayout root = panelRoot(ime);
        addLabel(ime, root, "AI Translate · Local Model Host", 18, true);
        addLabel(ime, root, "Selected text: " + truncate(snapshot.text, 180), 14, false);
        Spinner languages = new Spinner(ime);
        String[] names = { "Russian", "English", "Kazakh", "German", "French", "Spanish" };
        ArrayAdapter<String> adapter = new ArrayAdapter<>(ime, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        languages.setAdapter(adapter);
        languages.setSelection(0);
        root.addView(languages, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48, ime)));
        LinearLayout actions = new LinearLayout(ime);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button translate = button(ime, "Translate");
        Button cancel = button(ime, "Cancel");
        actions.addView(translate, new LinearLayout.LayoutParams(0, dp(48, ime), 1));
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(48, ime), 1));
        root.addView(actions);
        PopupWindow panel = showPanel(ime, root);
        translate.setOnClickListener(v -> startTranslate(snapshot,
            String.valueOf(languages.getSelectedItem()), panel));
        cancel.setOnClickListener(v -> panel.dismiss());
    }

    /**
     * Entry point for the real Gboard microphone command. Always consumes the stock event:
     * even when permission/Host/model setup is missing, show a local explanation instead of
     * allowing NGA/Google to take over as a cloud fallback.
     */
    public static boolean startNativeVoiceFromGboard() {
        Runnable launch = () -> {
            InputMethodService ime = activeService.get();
            if (ime == null || !ime.isInputViewShown()) {
                voiceAutoStartRequested = false;
                toast(ime, "Open the keyboard before starting local voice typing.");
                return;
            }
            voiceAutoStartRequested = true;
            openVoicePanel();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) launch.run();
        else MAIN.post(launch);
        return true;
    }

    private static void maybeAutoStartVoice(VoiceTarget target, PopupWindow panel, Button apply) {
        if (!voiceAutoStartRequested) return;
        if (target == null || panel == null || !panel.isShowing()
                || !speechReady || speechClient == null) return;
        voiceAutoStartRequested = false;
        startVoiceCapture(target, panel, apply);
    }

    private static void openVoicePanel() {
        InputMethodService ime = activeService.get();
        if (ime == null || !ime.isInputViewShown()) {
            toast(ime, "Open the keyboard first.");
            return;
        }
        VoiceTarget target = VoiceTarget.capture(ime);
        if (target == null) {
            toast(ime, "Voice typing is unavailable in this secure or inactive text field.");
            return;
        }
        LinearLayout root = panelRoot(ime);
        addLabel(ime, root, "Voice typing · Local Model Host", 18, true);
        TextView status = new TextView(ime);
        status.setText("Connecting to the local speech service…");
        status.setTextSize(14);
        status.setTextColor(Color.DKGRAY);
        root.addView(status);
        TextView transcript = new TextView(ime);
        transcript.setText("Transcript will appear here.");
        transcript.setTextSize(16);
        transcript.setTextColor(Color.BLACK);
        transcript.setMinHeight(dp(72, ime));
        root.addView(transcript);
        Button toggle = button(ime, "Start recording");
        toggle.setEnabled(false);
        Button apply = button(ime, "Insert text");
        apply.setEnabled(false);
        Button cancel = button(ime, "Cancel");
        root.addView(toggle);
        root.addView(apply);
        root.addView(cancel);
        PopupWindow panel = showPanel(ime, root);
        if (!panel.isShowing()) {
            voiceAutoStartRequested = false;
            toast(ime, "Could not open the local voice panel. Google dictation was not started.");
            return;
        }
        voicePanel = panel;
        voiceStatusView = status;
        voiceTranscriptView = transcript;
        voiceToggleButton = toggle;
        voiceApplyButton = apply;
        activeVoiceTarget = target;
        voiceTranscript = "";
        panel.setOnDismissListener(() -> {
            if (activePanel == panel) activePanel = null;
            if (voicePanel == panel) voicePanel = null;
            voiceAutoStartRequested = false;
            voiceApplyButton = null;
            stopVoiceCapture();
            closeSpeechSession();
        });
        apply.setOnClickListener(v -> {
            String text = voiceTranscript == null ? "" : voiceTranscript.trim();
            if (text.isEmpty()) {
                toast(ime, "There is no recognized text to insert.");
                return;
            }
            if (!target.isCurrent()) {
                panel.dismiss();
                toast(ime, "The text field changed. Nothing was inserted.");
                return;
            }
            InputConnection currentConnection = ime.getCurrentInputConnection();
            boolean inserted = currentConnection != null && currentConnection.commitText(text, 1);
            panel.dismiss();
            toast(ime, inserted ? "Voice text inserted." : "Could not insert voice text.");
        });
        cancel.setOnClickListener(v -> panel.dismiss());
        if (ime.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceAutoStartRequested = false;
            status.setText("Microphone permission is required. No audio is recorded until you grant it.");
            Button settings = button(ime, "Open microphone permission settings");
            root.addView(settings, root.indexOfChild(toggle));
            settings.setOnClickListener(v -> openAppSettings(ime));
            return;
        }
        toggle.setOnClickListener(v -> {
            if (voiceActive) stopVoiceCapture();
            else startVoiceCapture(target, panel, apply);
        });
        connectSpeechHost(ime, toggle, status, panel);
    }

    private static void connectSpeechHost(InputMethodService ime, Button toggle,
                                          TextView status, PopupWindow panel) {
        if (speechReady && speechClient != null) {
            status.setText("Local speech service is ready. Starting local recording…");
            toggle.setEnabled(true);
            maybeAutoStartVoice(activeVoiceTarget, panel, voiceApplyButton);
            return;
        }
        if (speechConnecting) {
            status.setText("Local speech service is still connecting…");
            return;
        }
        speechConnecting = true;
        try {
            ComponentName component = new ComponentName(HOST_PACKAGE, HOST_SERVICE);
            ProviderDiscovery.verifySigner(ime, component, HOST_SIGNER);
            ModelHostClient made = new ModelHostClient(component, command -> MAIN.post(command));
            speechClient = made;
            made.connect(ime.getApplicationContext(), new ConnectionListener() {
                @Override public void onConnected(HostStatus hostStatus, HostCapabilities capabilities) {
                    speechConnecting = false;
                    if (capabilities == null || !capabilities.supports("speech")) {
                        speechReady = false;
                        voiceAutoStartRequested = false;
                        MAIN.post(() -> {
                            if (panel.isShowing()) status.setText("This Local Model Host version does not advertise speech recognition. No Google fallback is used.");
                            toggle.setEnabled(false);
                        });
                        made.close();
                        if (speechClient == made) speechClient = null;
                        return;
                    }
                    speechReady = true;
                    MAIN.post(() -> {
                        if (panel.isShowing()) {
                            status.setText("Local speech service connected. Starting local recording…");
                            toggle.setEnabled(true);
                            maybeAutoStartVoice(activeVoiceTarget, panel, voiceApplyButton);
                        }
                    });
                }
                @Override public void onDisconnected(HostException error) {
                    speechConnecting = false;
                    speechReady = false;
                    speechSession = null;
                    speechClient = null;
                    MAIN.post(() -> {
                        if (panel.isShowing()) status.setText("Local Model Host disconnected: " + error.code);
                        toggle.setEnabled(false);
                    });
                }
            });
        } catch (HostException error) {
            speechConnecting = false;
            speechReady = false;
            voiceAutoStartRequested = false;
            status.setText("Local Model Host is missing or its signature is not trusted.");
            Button host = button(ime, "Open Local Model Host");
            ((LinearLayout) status.getParent()).addView(host);
            host.setOnClickListener(v -> openHostApp(ime));
        } catch (Throwable error) {
            speechConnecting = false;
            voiceAutoStartRequested = false;
            status.setText("Could not connect to Local Model Host.");
        }
    }

    private static void startVoiceCapture(VoiceTarget target, PopupWindow panel, Button apply) {
        if (!speechReady || speechClient == null) {
            toast(target.ime, "Local speech service is not ready. Open Local Model Host.");
            return;
        }
        if (!target.isCurrent()) {
            panel.dismiss();
            toast(target.ime, "The text field changed. Reopen voice typing.");
            return;
        }
        voiceTranscript = "";
        speechFailure = null;
        voiceActive = true;
        apply.setEnabled(false);
        if (voiceToggleButton != null) voiceToggleButton.setText("Stop");
        if (voiceStatusView != null) voiceStatusView.setText("Listening… Speak now. Audio is sent only to Local Model Host.");
        if (voiceTranscriptView != null) voiceTranscriptView.setText("");
        VOICE_WORK.execute(() -> captureAndTranscribe(target, panel, apply));
    }

    private static void stopVoiceCapture() {
        voiceActive = false;
        MAIN.post(() -> {
            if (voiceToggleButton != null) voiceToggleButton.setText("Start recording");
            if (voiceStatusView != null && voicePanel != null && voicePanel.isShowing()) {
                voiceStatusView.setText("Finishing the local recognition…");
            }
        });
    }

    private static void captureAndTranscribe(VoiceTarget target, PopupWindow panel, Button apply) {
        AudioRecord recorder = null;
        SpeechSession opened = null;
        String failure = null;
        try {
            ModelHostClient host = speechClient;
            if (host == null) throw new IllegalStateException("Local Model Host disconnected.");
            opened = host.openSpeechSession("auto");
            speechSession = opened;
            int minimum = AudioRecord.getMinBufferSize(
                SPEECH_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IllegalStateException("This device cannot initialize 16 kHz microphone capture.");
            int bufferBytes = Math.max(minimum * 2, SPEECH_SAMPLE_RATE * 2);
            recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SPEECH_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes);
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                recorder.release();
                recorder = null;
                throw new IllegalStateException("Android could not initialize the microphone recorder.");
            }
            activeRecorder = recorder;
            recorder.startRecording();
            short[] buffer = new short[SPEECH_CHUNK_SAMPLES];
            int sourceRate = recorder.getSampleRate() > 0 ? recorder.getSampleRate() : SPEECH_SAMPLE_RATE;
            while (voiceActive) {
                int count = recorder.read(buffer, 0, buffer.length, AudioRecord.READ_BLOCKING);
                if (count == AudioRecord.ERROR_DEAD_OBJECT || count == AudioRecord.ERROR_INVALID_OPERATION
                        || count == AudioRecord.ERROR_BAD_VALUE) {
                    throw new IllegalStateException("Microphone capture stopped unexpectedly (" + count + ").");
                }
                if (count <= 0) continue;
                float[] samples = toSpeechSamples(buffer, count, sourceRate);
                if (samples.length > 0) awaitSpeechFeed(opened, samples, false);
            }
            awaitSpeechFeed(opened, new float[0], true);
        } catch (SecurityException denied) {
            failure = "Microphone permission was denied. Grant it in Android app settings.";
        } catch (HostException hostError) {
            failure = "Local speech model is unavailable: " + hostError.code
                + ". Download a speech model such as Parakeet TDT v3 or Parakeet Ultra in Local Model Host.";
        } catch (Throwable error) {
            failure = error.getMessage() == null ? "Local voice recognition failed." : error.getMessage();
        } finally {
            if (recorder != null) {
                try { if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) recorder.stop(); }
                catch (Throwable ignored) {}
                try { recorder.release(); } catch (Throwable ignored) {}
            }
            activeRecorder = null;
            if (opened != null) {
                try { opened.close(); } catch (Throwable ignored) {}
            }
            if (speechSession == opened) speechSession = null;
            voiceActive = false;
            final String message = failure;
            MAIN.post(() -> {
                if (voicePanel == panel && panel.isShowing()) {
                    if (message != null) voiceStatusView.setText(message);
                    else voiceStatusView.setText("Recognition finished. Review the transcript before inserting.");
                    voiceToggleButton.setText("Start recording");
                    apply.setEnabled(voiceTranscript != null && !voiceTranscript.trim().isEmpty());
                    if (message != null && message.contains("Download a speech model")) {
                        Button host = button(target.ime, "Open Local Model Host");
                        ((LinearLayout) voiceStatusView.getParent()).addView(host);
                        host.setOnClickListener(v -> openHostApp(target.ime));
                    }
                }
            });
        }
    }

    private static float[] toSpeechSamples(short[] input, int count, int sourceRate) {
        if (sourceRate <= 0 || sourceRate == SPEECH_SAMPLE_RATE) {
            float[] out = new float[count];
            for (int i = 0; i < count; i++) out[i] = input[i] / 32768.0f;
            return out;
        }
        int outputCount = Math.max(1, (int) ((long) count * SPEECH_SAMPLE_RATE / sourceRate));
        float[] out = new float[outputCount];
        for (int i = 0; i < outputCount; i++) {
            double position = (double) i * sourceRate / SPEECH_SAMPLE_RATE;
            int left = Math.min(count - 1, (int) position);
            int right = Math.min(count - 1, left + 1);
            float fraction = (float) (position - left);
            float a = input[left] / 32768.0f;
            float b = input[right] / 32768.0f;
            out[i] = a + (b - a) * fraction;
        }
        return out;
    }

    private static void handleSpeechResult(String raw) {
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            JSONObject event = new JSONObject(raw);
            String text = event.optString("text", event.optString("transcript", ""));
            if (!text.trim().isEmpty()) {
                voiceTranscript = text;
                MAIN.post(() -> {
                    TextView view = voiceTranscriptView;
                    if (view != null && voicePanel != null && voicePanel.isShowing()) view.setText(text);
                });
            }
            if (event.optBoolean("terminal", false)
                    && !"ok".equals(event.optString("status", "ok"))) {
                speechFailure = event.optString("code", "SPEECH_INFERENCE_FAILED");
            }
        } catch (Exception malformed) {
            // Some compatible speech providers emit a plain transcript string instead of JSON.
            String text = raw.trim();
            if (!text.isEmpty() && !text.startsWith("{")) {
                voiceTranscript = text;
                MAIN.post(() -> {
                    TextView view = voiceTranscriptView;
                    if (view != null && voicePanel != null && voicePanel.isShowing()) view.setText(text);
                });
            }
        }
    }

    private static void awaitSpeechFeed(SpeechSession speech, float[] samples, boolean endOfStream)
            throws Exception {
        if (speechFailure != null) {
            throw new IllegalStateException("Speech model error: " + speechFailure);
        }

        RequestHandle request = speech.feed(samples, endOfStream,
            GboardOfflineTranslateRuntime::handleSpeechResult);
        if (request == null) throw new IllegalStateException("Local speech service returned no request handle.");

        // feed() queues work on the SDK worker. A serverRequestId is the actual Binder
        // acknowledgement for this chunk; ResultListener callbacks may arrive later with
        // interim/final text, so they must not be used as the upload acknowledgement.
        long ackDeadline = System.currentTimeMillis() + SPEECH_ACK_TIMEOUT_SECONDS * 1000L;
        while (request.serverRequestId() == 0L && !request.isComplete()
                && !request.isCancelled() && System.currentTimeMillis() < ackDeadline) {
            Thread.sleep(10L);
        }
        if (request.isCancelled()) {
            throw new IllegalStateException("Local speech chunk was cancelled before acknowledgement.");
        }
        if (request.serverRequestId() == 0L && !request.isComplete()) {
            request.cancel();
            throw new IllegalStateException("Local Model Host did not acknowledge an audio chunk in time.");
        }

        if (endOfStream) {
            // The final empty chunk closes the utterance. Wait for its terminal transcript,
            // not merely for the Binder to accept the end-of-stream marker.
            long resultDeadline = System.currentTimeMillis() + 60000L;
            while (!request.isComplete() && !request.isCancelled()
                    && System.currentTimeMillis() < resultDeadline) {
                Thread.sleep(20L);
            }
            if (request.isCancelled()) {
                throw new IllegalStateException("Local speech recognition was cancelled.");
            }
            if (!request.isComplete()) {
                request.cancel();
                throw new IllegalStateException("Local speech recognition did not finish in time.");
            }
        }

        if (speechFailure != null) {
            throw new IllegalStateException("Speech model error: " + speechFailure);
        }
    }

    private static void closeSpeechSession() {
        SpeechSession old = speechSession;
        speechSession = null;
        if (old != null) VOICE_WORK.execute(() -> {
            try { old.close(); } catch (Throwable ignored) {}
        });
    }

    private static void releaseSpeechHost() {
        speechReady = false;
        speechConnecting = false;
        SpeechSession oldSession = speechSession;
        speechSession = null;
        ModelHostClient oldClient = speechClient;
        speechClient = null;
        VOICE_WORK.execute(() -> {
            if (oldSession != null) {
                try { oldSession.close(); } catch (Throwable ignored) {}
            }
            if (oldClient != null) {
                try { oldClient.close(); } catch (Throwable ignored) {}
            }
        });
    }

    private static void openAppSettings(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + context.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable error) {
            toast(context, "Open Android Settings → Apps → Gboard Offline → Permissions → Microphone.");
        }
    }

    private static void openHostApp(Context context) {
        try {
            Intent intent = context.getPackageManager().getLaunchIntentForPackage(HOST_PACKAGE);
            if (intent == null) {
                toast(context, "Install Local Model Host first.");
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable error) {
            toast(context, "Open Local Model Host from the app list.");
        }
    }

    private static void startTranslate(Snapshot snapshot, String language, PopupWindow panel) {
        if (!snapshot.isCurrent()) {
            panel.dismiss();
            toast(snapshot.ime, "The selected text changed. Select it again.");
            return;
        }
        LinearLayout progress = panelRoot(snapshot.ime);
        addLabel(snapshot.ime, progress, "Connecting to Local Model Host…", 16, true);
        Button cancel = button(snapshot.ime, "Cancel");
        progress.addView(cancel);
        replacePanelContent(panel, progress);
        Job job = new Job(snapshot, language, panel);
        panel.setOnDismissListener(() -> {
            RequestHandle request = job.request;
            if (request != null && !request.isComplete()) request.cancel();
        });
        ensureSession(job);
        cancel.setOnClickListener(v -> panel.dismiss());
    }

    private static void ensureSession(Job job) {
        HostSession current = session;
        if (current != null) {
            submit(job, current);
            return;
        }
        synchronized (GboardOfflineTranslateRuntime.class) {
            if (session != null) {
                submit(job, session);
                return;
            }
            if (connecting) {
                showError(job, "Local Model Host is still connecting. Tap AI Translate again.");
                return;
            }
            connecting = true;
        }

        InputMethodService ime = job.snapshot.ime;
        ComponentName component = new ComponentName(HOST_PACKAGE, HOST_SERVICE);
        try {
            ProviderDiscovery.verifySigner(ime, component, HOST_SIGNER);
        } catch (HostException untrusted) {
            connecting = false;
            showError(job, "Local Model Host is missing or has an untrusted signature. No online fallback is used.");
            return;
        }

        ModelHostClient made = new ModelHostClient(component, command -> MAIN.post(command));
        client = made;
        made.connect(ime.getApplicationContext(), new ConnectionListener() {
            @Override public void onConnected(HostStatus status, HostCapabilities capabilities) {
                if (!capabilities.supports("translate")) {
                    connecting = false;
                    showError(job, "The installed Local Model Host does not advertise translation support.");
                    closeHostConnection();
                    return;
                }
                if (!status.enabled || !status.isReady()) {
                    connecting = false;
                    showError(job, "Local Model Host is installed, but it is disabled or its text model is not ready. Enable/download a text model in Host first.");
                    closeHostConnection();
                    return;
                }
                WORK.execute(() -> {
                    try {
                        HostSession opened = made.openSession(new SessionOptions("Gboard Offline", "en", 2048));
                        session = opened;
                        connecting = false;
                        MAIN.post(() -> submit(job, opened));
                    } catch (HostException unavailable) {
                        connecting = false;
                        MAIN.post(() -> showError(job, "Could not open a local model session: " + unavailable.code));
                        closeHostConnection();
                    }
                });
            }

            @Override public void onDisconnected(HostException error) {
                connecting = false;
                session = null;
                client = null;
                MAIN.post(() -> showError(job, "Local Model Host disconnected: " + error.code));
            }
        });
    }

    private static void submit(Job job, HostSession activeSession) {
        if (!job.snapshot.isCurrent()) {
            job.panel.dismiss();
            toast(job.snapshot.ime, "The editor changed. Nothing was applied.");
            return;
        }
        try {
            // Use the SDK's canonical translation request factory. It supplies the
            // operation-specific options expected by Local Model Host instead of a
            // manually assembled generic TextRequest.
            job.request = activeSession.submitText(
                TaskRequests.translate(job.snapshot.text, job.language), json -> {
                try {
                    JSONObject event = new JSONObject(json);
                    if (!event.optBoolean("terminal", false)) return;
                    if ("ok".equals(event.optString("status"))) {
                        String output = event.getString("text");
                        MAIN.post(() -> showPreview(job, output));
                    } else {
                        String code = event.optString("code", "INFERENCE_FAILED");
                        MAIN.post(() -> showError(job, "Local translation failed: " + code));
                    }
                } catch (Exception malformed) {
                    MAIN.post(() -> showError(job, "Local Model Host returned an invalid response."));
                }
            });
        } catch (Throwable failure) {
            showError(job, "Could not submit local translation.");
        }
    }

    private static void showPreview(Job job, String output) {
        if (!job.snapshot.isCurrent()) {
            job.panel.dismiss();
            toast(job.snapshot.ime, "The editor changed while translating. Nothing was applied.");
            return;
        }
        LinearLayout root = panelRoot(job.snapshot.ime);
        addLabel(job.snapshot.ime, root, "Translation preview · " + job.language, 16, true);
        ScrollView scroll = new ScrollView(job.snapshot.ime);
        TextView text = new TextView(job.snapshot.ime);
        text.setText(output);
        text.setTextColor(Color.rgb(32, 33, 36));
        text.setTextSize(16);
        text.setPadding(dp(12, job.snapshot.ime), dp(8, job.snapshot.ime),
            dp(12, job.snapshot.ime), dp(8, job.snapshot.ime));
        scroll.addView(text);
        root.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(160, job.snapshot.ime)));

        LinearLayout actions = new LinearLayout(job.snapshot.ime);
        Button apply = button(job.snapshot.ime, "Apply");
        Button cancel = button(job.snapshot.ime, "Cancel");
        actions.addView(apply, new LinearLayout.LayoutParams(0, dp(48, job.snapshot.ime), 1));
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(48, job.snapshot.ime), 1));
        root.addView(actions);
        replacePanelContent(job.panel, root);
        cancel.setOnClickListener(v -> job.panel.dismiss());
        apply.setOnClickListener(v -> {
            if (!job.snapshot.isCurrent()) {
                job.panel.dismiss();
                toast(job.snapshot.ime, "The selected text changed. Nothing was applied.");
                return;
            }
            boolean applied = job.snapshot.replaceWith(output);
            job.panel.dismiss();
            toast(job.snapshot.ime, applied ? "Translation inserted." : "Could not apply the translation.");
        });
    }

    private static void showError(Job job, String message) {
        if (job.panel == null || !job.panel.isShowing()) {
            toast(job.snapshot.ime, message);
            return;
        }
        LinearLayout root = panelRoot(job.snapshot.ime);
        addLabel(job.snapshot.ime, root, message, 15, false);
        if (message.contains("Local Model Host") || message.contains("model") || message.contains("signature")) {
            Button openHost = button(job.snapshot.ime, "Open Local Model Host");
            root.addView(openHost);
            openHost.setOnClickListener(v -> openHostApp(job.snapshot.ime));
        }
        Button close = button(job.snapshot.ime, "Close");
        root.addView(close);
        replacePanelContent(job.panel, root);
        close.setOnClickListener(v -> job.panel.dismiss());
    }

    private static void closeHostConnection() {
        WORK.execute(() -> {
            HostSession oldSession = session;
            session = null;
            if (oldSession != null) oldSession.close();
            ModelHostClient oldClient = client;
            client = null;
            if (oldClient != null) oldClient.close();
        });
    }

    private static void releaseHost() {
        WORK.execute(() -> {
            HostSession oldSession = session;
            session = null;
            if (oldSession != null) oldSession.close();
            ModelHostClient oldClient = client;
            client = null;
            if (oldClient != null) oldClient.close();
        });
    }

    private static void closePanel() {
        MAIN.post(() -> {
            PopupWindow panel = activePanel;
            activePanel = null;
            if (panel != null && panel.isShowing()) panel.dismiss();
        });
    }

    /** Stable description of the active editor; Android may return a fresh EditorInfo object. */
    private static final class EditorIdentity {
        final int fieldId;
        final int inputType;
        final int imeOptions;
        final int actionId;
        final String packageName;
        final String privateImeOptions;
        final String fieldName;

        EditorIdentity(EditorInfo info) {
            fieldId = info.fieldId;
            inputType = info.inputType;
            imeOptions = info.imeOptions;
            actionId = info.actionId;
            packageName = info.packageName;
            privateImeOptions = info.privateImeOptions;
            fieldName = info.fieldName;
        }

        boolean matches(EditorInfo info) {
            return info != null
                && fieldId == info.fieldId
                && inputType == info.inputType
                && imeOptions == info.imeOptions
                && actionId == info.actionId
                && same(packageName, info.packageName)
                && same(privateImeOptions, info.privateImeOptions)
                && same(fieldName, info.fieldName);
        }

        private static boolean same(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }
    }

    private static final class VoiceTarget {
        final InputMethodService ime;
        final InputConnection connection;
        final EditorIdentity editorIdentity;
        final String documentText;
        final String selectedText;
        final int selectionStart;
        final int selectionEnd;

        VoiceTarget(InputMethodService ime, InputConnection connection, EditorInfo editor,
                    String documentText, String selectedText, int selectionStart, int selectionEnd) {
            this.ime = ime;
            this.connection = connection;
            this.editorIdentity = editor == null ? null : new EditorIdentity(editor);
            this.documentText = documentText;
            this.selectedText = selectedText;
            this.selectionStart = selectionStart;
            this.selectionEnd = selectionEnd;
        }

        static VoiceTarget capture(InputMethodService ime) {
            try {
                InputConnection connection = ime.getCurrentInputConnection();
                EditorInfo editor = ime.getCurrentInputEditorInfo();
                if (connection == null || editor == null || Snapshot.isPasswordField(editor.inputType)) return null;
                CharSequence selected = connection.getSelectedText(0);
                ExtractedTextRequest request = new ExtractedTextRequest();
                request.hintMaxChars = 8192;
                request.hintMaxLines = 100;
                ExtractedText extracted = connection.getExtractedText(request, 0);
                String document = extracted == null || extracted.text == null ? null : extracted.text.toString();
                int start = extracted == null ? -1 : extracted.selectionStart;
                int end = extracted == null ? -1 : extracted.selectionEnd;
                return new VoiceTarget(ime, connection, editor, document,
                    selected == null ? "" : selected.toString(), start, end);
            } catch (Throwable ignored) {
                return null;
            }
        }

        boolean isCurrent() {
            try {
                InputConnection current = ime.getCurrentInputConnection();
                if (activeService.get() != ime || current == null
                        || !editorIdentity.matches(ime.getCurrentInputEditorInfo())) return false;
                CharSequence selected = current.getSelectedText(0);
                String currentSelection = selected == null ? "" : selected.toString();
                if (!selectedText.equals(currentSelection)) return false;
                ExtractedTextRequest request = new ExtractedTextRequest();
                request.hintMaxChars = 8192;
                request.hintMaxLines = 100;
                ExtractedText extracted = current.getExtractedText(request, 0);
                if (extracted == null) return documentText == null && selectionStart < 0 && selectionEnd < 0;
                if (extracted.selectionStart != selectionStart || extracted.selectionEnd != selectionEnd) return false;
                if (documentText == null || extracted.text == null) return true;
                return documentText.contentEquals(extracted.text);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static PopupWindow showPanel(InputMethodService ime, LinearLayout content) {
        Window window = ime.getWindow() == null ? null : ime.getWindow().getWindow();
        if (window == null || !ime.isInputViewShown()) {
            toast(ime, "Keyboard window is not visible.");
            return new PopupWindow(content);
        }
        View decor = window.getDecorView();
        // This is an IME accessory, not a new editor. A focusable PopupWindow can steal
        // focus from the client TextView and invalidate Gboard's current InputConnection,
        // which made Translate disappear before the Local Model Host response arrived.
        PopupWindow panel = new PopupWindow(content,
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, false);
        panel.setFocusable(false);
        panel.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        panel.setOutsideTouchable(true);
        panel.setTouchable(true);
        panel.setElevation(dp(10, ime));
        panel.setOnDismissListener(() -> {
            if (activePanel == panel) activePanel = null;
        });
        panel.showAtLocation(decor, Gravity.BOTTOM, 0, dp(8, ime));
        activePanel = panel;
        return panel;
    }

    private static void replacePanelContent(PopupWindow panel, View view) {
        if (panel == null || !panel.isShowing()) return;
        panel.setContentView(view);
        panel.update();
    }

    private static LinearLayout panelRoot(Context context) {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16, context), dp(12, context), dp(16, context), dp(12, context));
        root.setBackgroundColor(Color.WHITE);
        return root;
    }

    private static void addLabel(Context context, LinearLayout parent, String value, int size, boolean bold) {
        TextView label = new TextView(context);
        label.setText(value);
        label.setTextColor(Color.rgb(32, 33, 36));
        label.setTextSize(size);
        if (bold) label.setTypeface(null, android.graphics.Typeface.BOLD);
        label.setPadding(0, dp(6, context), 0, dp(8, context));
        parent.addView(label, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static Button button(Context context, String text) {
        Button button = new Button(context);
        button.setText(text);
        button.setAllCaps(false);
        return button;
    }

    private static void toast(Context context, String value) {
        if (context == null) return;
        MAIN.post(() -> Toast.makeText(context, value, Toast.LENGTH_LONG).show());
    }

    private static int dp(float value, Context context) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static final class Snapshot {
        private static final int MAX_CONTEXT_CHARS = 8192;
        final InputMethodService ime;
        final InputConnection connection;
        final EditorIdentity editorIdentity;
        final String text;
        final String documentText;
        final String beforeCursor;
        final String afterCursor;
        final String selectedText;
        final boolean selectionMode;

        Snapshot(InputMethodService ime, InputConnection connection, EditorInfo editor,
                 String text, String documentText, String beforeCursor, String afterCursor,
                 String selectedText, boolean selectionMode) {
            this.ime = ime;
            this.connection = connection;
            this.editorIdentity = editor == null ? null : new EditorIdentity(editor);
            this.text = text;
            this.documentText = documentText;
            this.beforeCursor = beforeCursor;
            this.afterCursor = afterCursor;
            this.selectedText = selectedText;
            this.selectionMode = selectionMode;
        }

        static Snapshot capture(InputMethodService ime) {
            try {
                InputConnection connection = ime.getCurrentInputConnection();
                EditorInfo editor = ime.getCurrentInputEditorInfo();
                if (connection == null || editor == null || isPasswordField(editor.inputType)) return null;

                CharSequence selected = connection.getSelectedText(0);
                String selectedValue = selected == null ? "" : selected.toString();
                CharSequence before = connection.getTextBeforeCursor(MAX_CONTEXT_CHARS, 0);
                CharSequence after = connection.getTextAfterCursor(MAX_CONTEXT_CHARS, 0);
                if (before == null || after == null
                        || before.length() >= MAX_CONTEXT_CHARS
                        || after.length() >= MAX_CONTEXT_CHARS) return null;

                String beforeValue = before.toString();
                String afterValue = after.toString();
                boolean hasSelection = !selectedValue.isEmpty();
                String document = beforeValue + (hasSelection ? selectedValue : "") + afterValue;
                String source = hasSelection ? selectedValue : beforeValue + afterValue;
                if (source.trim().isEmpty()) return null;
                return new Snapshot(ime, connection, editor, source, document,
                    beforeValue, afterValue, selectedValue, hasSelection);
            } catch (Throwable ignored) {
                return null;
            }
        }

        boolean isCurrent() {
            try {
                InputConnection current = ime.getCurrentInputConnection();
                if (activeService.get() != ime || current == null
                        || !editorIdentity.matches(ime.getCurrentInputEditorInfo())) return false;
                CharSequence selected = current.getSelectedText(0);
                String currentSelection = selected == null ? "" : selected.toString();
                if (!selectedText.equals(currentSelection)) return false;
                CharSequence before = current.getTextBeforeCursor(MAX_CONTEXT_CHARS, 0);
                CharSequence after = current.getTextAfterCursor(MAX_CONTEXT_CHARS, 0);
                if (before == null || after == null
                        || before.length() >= MAX_CONTEXT_CHARS
                        || after.length() >= MAX_CONTEXT_CHARS) return false;
                return beforeCursor.contentEquals(before) && afterCursor.contentEquals(after);
            } catch (Throwable ignored) {
                return false;
            }
        }

        boolean replaceWith(String replacement) {
            InputConnection current = ime.getCurrentInputConnection();
            if (replacement == null || current == null || !isCurrent()) return false;
            boolean started = current.beginBatchEdit();
            try {
                if (!selectionMode) {
                    // No selection means translate the whole current draft, not an empty selection.
                    if (!current.setSelection(0, documentText.length())) return false;
                }
                return current.commitText(replacement, 1);
            } catch (Throwable failure) {
                return false;
            } finally {
                if (started) current.endBatchEdit();
            }
        }

        static boolean isPasswordField(int inputType) {
            int type = inputType & InputType.TYPE_MASK_CLASS;
            int variation = inputType & InputType.TYPE_MASK_VARIATION;
            if (type == InputType.TYPE_CLASS_TEXT) {
                return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            }
            return type == InputType.TYPE_CLASS_NUMBER
                && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
    }

    private static final class Job {
        final Snapshot snapshot;
        final String language;
        final PopupWindow panel;
        volatile RequestHandle request;
        Job(Snapshot snapshot, String language, PopupWindow panel) {
            this.snapshot = snapshot;
            this.language = language;
            this.panel = panel;
        }
    }

    private static final class AccessibleObjectHolder {
        final java.lang.reflect.AccessibleObject value;
        AccessibleObjectHolder(java.lang.reflect.AccessibleObject value) { this.value = value; }
        void makeAccessible() { value.setAccessible(true); }
    }
}
