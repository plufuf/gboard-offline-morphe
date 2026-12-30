package offline.gboard.runtime;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import app.johninnl.modelhost.api.ConnectionListener;
import app.johninnl.modelhost.api.HostCapabilities;
import app.johninnl.modelhost.api.HostException;
import app.johninnl.modelhost.api.HostStatus;
import app.johninnl.modelhost.api.ModelHostClient;
import app.johninnl.modelhost.api.ProviderDiscovery;
import app.johninnl.modelhost.api.RequestHandle;
import app.johninnl.modelhost.api.ResultListener;
import app.johninnl.modelhost.api.SpeechSession;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The single speech transport used by GboardOfflineRecognizer.
 * The VAD and decoder sessions are supplied by the separately installed Local Model Host.
 * This class never invokes Android SpeechRecognizer, Google network speech, or cloud fallback.
 */
public final class GboardOfflineSpeechHost {
    private static final String HOST_PACKAGE = "app.johninnl.modelhost";
    private static final String HOST_SERVICE = "app.johninnl.modelhost.service.ModelHostService";
    private static final String HOST_SIGNER = "1c45e972f387160e6994391954d0f1ebd983a2b0ab506e444645f4ca9f47bdc4";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();

    private static volatile ModelHostClient client;
    private static volatile boolean connected;
    private static volatile boolean supportsSpeech;
    private static volatile HostException connectionError;
    private static volatile JSONObject speechStatus;

    private GboardOfflineSpeechHost() {}

    private static void connect(Context context) throws HostException {
        ModelHostClient current = client;
        if (current != null && connected) return;
        synchronized (LOCK) {
            current = client;
            if (current != null && connected) return;
            if (current == null) {
                Context app = context.getApplicationContext();
                if (app == null) app = context;
                ComponentName component = new ComponentName(HOST_PACKAGE, HOST_SERVICE);
                ProviderDiscovery.verifySigner(app, component, HOST_SIGNER);
                final Context application = app;
                final ModelHostClient made = new ModelHostClient(
                    component, command -> MAIN.post(command));
                client = made;
                connected = false;
                supportsSpeech = false;
                connectionError = null;
                made.connect(application, new ConnectionListener() {
                    @Override public void onConnected(HostStatus status, HostCapabilities capabilities) {
                        if (client != made) return;
                        supportsSpeech = capabilities != null && capabilities.supports("speech");
                        accept(status);
                        connected = true;
                    }

                    @Override public void onDisconnected(HostException error) {
                        if (client != made) return;
                        connectionError = error;
                        connected = false;
                        supportsSpeech = false;
                        speechStatus = null;
                        client = null;
                        made.close();
                    }
                });
            }
        }
    }

    private static void accept(HostStatus status) {
        try {
            speechStatus = status == null ? null : new JSONObject(status.toJson()).optJSONObject("speech");
        } catch (Exception malformed) {
            speechStatus = null;
        }
    }

    private static boolean ready(JSONObject value) {
        if (value == null || !value.optBoolean("enabled") || !value.optBoolean("engineLoaded")
                || value.optBoolean("reconfiguring")) return false;
        String state = value.optString("state", "");
        return "READY".equals(state) || "BUSY".equals(state);
    }

    public static CaptureSession open(Context context) throws Exception {
        connect(context);
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (!connected && SystemClock.elapsedRealtime() < deadline) {
            if (connectionError != null) throw connectionError;
            Thread.sleep(25);
        }
        if (!connected) throw new HostException("PROVIDER_CONNECTION_TIMEOUT");
        if (!supportsSpeech) throw new HostException("SPEECH_CAPABILITY_UNAVAILABLE");

        ModelHostClient host = client;
        if (host == null) throw new HostException("PROVIDER_DISCONNECTED");
        deadline = SystemClock.elapsedRealtime() + 30000;
        while (SystemClock.elapsedRealtime() < deadline) {
            HostStatus current = host.status();
            accept(current);
            JSONObject state = speechStatus;
            if (ready(state)) {
                SpeechSession vad = host.openSpeechSession("auto");
                return new CaptureSession(host, vad);
            }
            if (state == null) throw new HostException("SPEECH_MODEL_STATUS_UNAVAILABLE");
            String code = state.optString("state", "");
            if ("FAILED".equals(code) || "MODEL_MISSING".equals(code)
                    || "MEMORY_PAUSED".equals(code)) {
                throw new HostException("SPEECH_" + code);
            }
            Thread.sleep(150);
        }
        throw new HostException("SPEECH_MODEL_NOT_READY");
    }

    public static final class CaptureSession implements AutoCloseable {
        private final ModelHostClient host;
        private final SpeechSession vad;
        private final Object lifecycle = new Object();
        private SpeechSession decoder;
        private volatile boolean closed;
        private int sent;
        private boolean lastFeedEnded;

        private CaptureSession(ModelHostClient host, SpeechSession vad) {
            this.host = host;
            this.vad = vad;
        }

        public float probability(float[] window) throws HostException {
            requireOpen();
            return vad.voiceProbability(window);
        }

        public void reset() {
            SpeechSession old;
            synchronized (lifecycle) {
                old = decoder;
                decoder = null;
                sent = 0;
                lastFeedEnded = false;
            }
            if (old != null) old.close();
        }

        public void releaseVad() {
            vad.close();
        }

        /** Feed only the unseen PCM delta; final=true closes the current utterance. */
        public String transcribe(float[] allSamples, int count, boolean end) throws Exception {
            requireOpen();
            if (allSamples == null || count < 0 || count > allSamples.length || count < sent) {
                throw new IllegalArgumentException("Invalid or non-monotonic speech audio buffer");
            }
            SpeechSession active = decoder();
            String result = "";
            while (sent < count) {
                int next = Math.min(count, sent + 16000);
                boolean finish = end && next == count;
                float[] chunk = Arrays.copyOfRange(allSamples, sent, next);
                result = feed(active, chunk, finish);
                sent = next;
            }
            if (end && !lastFeedEnded) result = feed(active, new float[0], true);
            if (end) reset();
            return result;
        }

        private SpeechSession decoder() throws HostException {
            synchronized (lifecycle) {
                requireOpen();
                if (decoder != null) return decoder;
            }
            SpeechSession candidate = host.openSpeechSession("auto");
            synchronized (lifecycle) {
                if (!closed) {
                    decoder = candidate;
                    return candidate;
                }
            }
            candidate.close();
            throw new HostException("SPEECH_SESSION_CLOSED");
        }

        private String feed(SpeechSession active, float[] samples, boolean end) throws Exception {
            requireOpen();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> text = new AtomicReference<>("");
            AtomicReference<String> error = new AtomicReference<>();
            ResultListener listener = json -> {
                try {
                    JSONObject event = new JSONObject(json);
                    if (!event.optBoolean("terminal", false)) return;
                    if ("ok".equals(event.optString("status"))) {
                        text.set(event.optString("text", ""));
                    } else {
                        error.set(event.optString("code", "SPEECH_FAILED"));
                    }
                } catch (Exception malformed) {
                    error.set("SPEECH_PROTOCOL_ERROR");
                } finally {
                    done.countDown();
                }
            };
            RequestHandle handle = active.feed(samples, end, listener);
            try {
                if (!done.await(30, TimeUnit.SECONDS)) {
                    handle.cancel();
                    throw new HostException("SPEECH_TIMEOUT");
                }
            } catch (InterruptedException interrupted) {
                handle.cancel();
                Thread.currentThread().interrupt();
                throw interrupted;
            }
            requireOpen();
            if (error.get() != null) throw new HostException(error.get());
            lastFeedEnded = end;
            return text.get();
        }

        private void requireOpen() throws HostException {
            if (closed) throw new HostException("SPEECH_SESSION_CLOSED");
        }

        @Override public void close() {
            SpeechSession old;
            synchronized (lifecycle) {
                if (closed) return;
                closed = true;
                old = decoder;
                decoder = null;
            }
            try {
                vad.close();
            } finally {
                if (old != null) old.close();
            }
        }
    }
}
