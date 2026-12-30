package offline.gboard.runtime;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Log;

import com.leanbitlab.leantype.voice.IVoiceCallback;
import com.leanbitlab.leantype.voice.IVoiceEngine;
import com.leanbitlab.leantype.voice.ModelState;
import com.leanbitlab.leantype.voice.VoiceEngineInfo;
import com.leanbitlab.leantype.voice.VoiceSessionConfig;

import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Client for the upstream LeanType Voice Plugin (Whisper.cpp).
 *
 * Gboard remains the microphone/editor/callback owner. Audio is streamed as 16 kHz,
 * mono, signed PCM16 through the upstream plugin's AIDL pipe. There is no cloud or
 * Android SpeechRecognizer fallback.
 */
public final class GboardOfflineSpeechHost {
    private static final String TAG = "GboardOfflineWhisper";
    private static final String PLUGIN_PACKAGE = "com.leanbitlab.leantype.voice.offline.debug";
    private static final String PLUGIN_SERVICE =
        "com.leanbitlab.leantype.voice.offline.VoiceEngineService";
    private static final int SAMPLE_RATE = 16000;
    private static final long CONNECT_TIMEOUT_SECONDS = 15;
    private static final long TRANSCRIBE_TIMEOUT_SECONDS = 300;

    private GboardOfflineSpeechHost() {}

    /** RMS is used only for Gboard's listening meter and pause detection; Whisper does the ASR. */
    public static float probability(float[] samples) {
        if (samples == null || samples.length == 0) return 0f;
        double sum = 0d;
        for (float sample : samples) sum += sample * sample;
        double rms = Math.sqrt(sum / samples.length);
        return (float) Math.max(0d, Math.min(1d, rms * 160d));
    }

    public static CaptureSession open(Context context) throws Exception {
        return new CaptureSession(context);
    }

    public static final class CaptureSession implements AutoCloseable {
        private final Context context;
        private final CountDownLatch connected = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);
        private final AtomicReference<String> transcript = new AtomicReference<>("");
        private final AtomicReference<String> failure = new AtomicReference<>();
        private volatile IVoiceEngine engine;
        private volatile boolean bound;
        private volatile boolean closed;
        private volatile OutputStream audioOutput;
        private volatile boolean sessionStarted;

        private final ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                engine = IVoiceEngine.Stub.asInterface(binder);
                connected.countDown();
            }

            @Override public void onServiceDisconnected(ComponentName name) {
                engine = null;
                failure.compareAndSet(null, "Whisper voice service disconnected.");
                completed.countDown();
            }

            @Override public void onBindingDied(ComponentName name) {
                engine = null;
                failure.compareAndSet(null, "Whisper voice service binding died.");
                connected.countDown();
                completed.countDown();
            }

            @Override public void onNullBinding(ComponentName name) {
                failure.compareAndSet(null, "Whisper voice service returned a null Binder.");
                connected.countDown();
                completed.countDown();
            }
        };

        CaptureSession(Context supplied) throws Exception {
            Context app = supplied.getApplicationContext();
            context = app != null ? app : supplied;
            Intent intent = new Intent().setComponent(
                new ComponentName(PLUGIN_PACKAGE, PLUGIN_SERVICE));
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            if (!bound) {
                throw new IllegalStateException(
                    "LeanType Whisper companion is not installed. Install voice_plugin.apk first.");
            }
            if (!connected.await(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                close();
                throw new IllegalStateException("Timed out connecting to the LeanType Whisper companion.");
            }
            if (failure.get() != null) {
                String reason = failure.get();
                close();
                throw new IllegalStateException(reason);
            }
            IVoiceEngine remote = engine;
            if (remote == null) {
                close();
                throw new IllegalStateException("LeanType Whisper companion has no active Binder.");
            }

            VoiceEngineInfo info = remote.getInfo();
            if (info == null || info.contractVersion != 1 || !info.supportsWhisper) {
                close();
                throw new IllegalStateException("Unsupported LeanType Voice Plugin AIDL contract.");
            }
            ModelState state = remote.getModelState("whisper");
            if (state == null || state.state != ModelState.STATE_READY) {
                String detail = state == null ? "model state unavailable" : state.message;
                close();
                throw new IllegalStateException(
                    "Whisper model is not ready. Open Gboard Whisper Engine and import a multilingual GGML/GGUF model. " + detail);
            }

            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            ParcelFileDescriptor readSide = pipe[0];
            ParcelFileDescriptor writeSide = pipe[1];
            try {
                VoiceSessionConfig config = new VoiceSessionConfig(
                    "gboard-" + UUID.randomUUID(),
                    "ACCURATE",
                    "auto",
                    SAMPLE_RATE,
                    true,
                    5000,
                    0,
                    false,
                    Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors())),
                    null
                );
                remote.startSession(config, readSide, new IVoiceCallback.Stub() {
                    @Override public void onSessionStarted() {
                        sessionStarted = true;
                        Log.i(TAG, "Upstream Whisper session started.");
                    }

                    @Override public void onPartial(String text) {
                        // Upstream 1.0.8 Whisper implementation reports a final result at EOF.
                    }

                    @Override public void onFinal(String text) {
                        transcript.set(text == null ? "" : text.trim());
                    }

                    @Override public void onError(int code, String message) {
                        failure.set("Whisper error " + code + ": " + (message == null ? "unknown error" : message));
                        completed.countDown();
                    }

                    @Override public void onSessionEnded() {
                        completed.countDown();
                    }
                });
            } catch (RemoteException | RuntimeException | Error error) {
                try { readSide.close(); } catch (IOException ignored) {}
                try { writeSide.close(); } catch (IOException ignored) {}
                throw error;
            }
            // Binder has its own FD reference after startSession returns.
            readSide.close();
            audioOutput = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide);
        }

        public void append(short[] samples, int count) throws IOException {
            if (closed || audioOutput == null) throw new IOException("Whisper audio session is closed.");
            if (samples == null || count < 0 || count > samples.length) {
                throw new IllegalArgumentException("Invalid PCM sample buffer.");
            }
            OutputStream output = audioOutput;
            // Convert to little-endian PCM16, the exact format expected by Whisper.cpp.
            byte[] bytes = new byte[count * 2];
            for (int i = 0, p = 0; i < count; i++) {
                int value = samples[i];
                bytes[p++] = (byte) (value & 0xff);
                bytes[p++] = (byte) ((value >>> 8) & 0xff);
            }
            output.write(bytes);
        }

        /** Closing the pipe tells upstream Whisper that recording is finished and starts decoding. */
        public String finish() throws Exception {
            OutputStream output = audioOutput;
            audioOutput = null;
            if (output != null) output.close();
            if (!completed.await(TRANSCRIBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                IVoiceEngine remote = engine;
                if (remote != null) {
                    try { remote.cancelSession(); } catch (RemoteException ignored) {}
                }
                throw new IllegalStateException("Whisper transcription timed out.");
            }
            String error = failure.get();
            if (error != null) throw new IllegalStateException(error);
            return transcript.get();
        }

        public void cancel() {
            IVoiceEngine remote = engine;
            if (remote != null) {
                try { remote.cancelSession(); }
                catch (RemoteException e) { Log.w(TAG, "Could not cancel Whisper session", e); }
            }
            OutputStream output = audioOutput;
            audioOutput = null;
            if (output != null) {
                try { output.close(); } catch (IOException ignored) {}
            }
            completed.countDown();
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            if (completed.getCount() != 0L) cancel();
            if (bound) {
                try { context.unbindService(connection); }
                catch (IllegalArgumentException ignored) {}
                bound = false;
            }
            engine = null;
        }
    }
}
