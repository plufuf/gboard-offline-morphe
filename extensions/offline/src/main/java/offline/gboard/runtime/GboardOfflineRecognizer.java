package offline.gboard.runtime;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;


import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gboard's native voice recognizer backed by Local Model Host.
 *
 * <p>The patch makes this class implement Gboard's recognizer interface and returns it from
 * Gboard's recognizer factory for every voice request, so the mic
 * key, its listening animation, text insertion and spacing all stay Gboard's own. Each
 * instance serves one voice session. Utterances are cut at pauses; every utterance is shown
 * live while it is spoken and committed when it ends, in whichever language it was spoken.
 *
 * <p>The {@code cb*} methods are placeholders: the patch replaces their bodies with calls
 * into Gboard's callback interface, whose names change between Gboard builds.
 */
public final class GboardOfflineRecognizer {
    private static final String TAG = "GboardOfflineSpeech";
    private static final int SAMPLE_RATE = 16000;
    private volatile String lastPartial;
    private static final int PARTIAL_EVERY_WINDOWS = 25;

    static final int ERROR_AUDIO = 0;
    static final int ERROR_NO_SPEECH = 1;
    static final int ERROR_OTHER = 2;

    private final Context context;
    private volatile GboardOfflineSpeechHost.CaptureSession shared;
    private volatile Thread captureThread;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "GboardOfflineSpeechDecode");
        thread.setPriority(Thread.NORM_PRIORITY + 1);
        return thread;
    });
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean stopListeningSent = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();
    private volatile boolean listening;
    private volatile boolean cancelled;
    private volatile Object callback;
    private volatile int utterance;
    private volatile boolean decodePending;

    /** Utterances committed this session; Gboard joins results as they come, so later ones bring a space. */
    private int committed;

    private GboardOfflineRecognizer(Context context) {
        this.context = context;
    }

    /** Always return a local recognizer; Local Model Host failures are reported via native callbacks. */
    public static GboardOfflineRecognizer create(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        return new GboardOfflineRecognizer(app != null ? app : context);
    }

    // ---- Gboard recognizer interface, wired by the patch ----

    public void start(Object callback) {
        if (!started.compareAndSet(false, true)) return;
        Log.i(TAG, "Native Gboard local speech recognizer started.");
        this.callback = callback;
        listening = true;
        Thread capture = new Thread(this::capture, "GboardOfflineSpeechMic");
        capture.setPriority(Thread.MAX_PRIORITY);
        captureThread=capture;
        capture.start();
    }

    /** The user closed the microphone: finish the current utterance, then end the session. */
    public void stopListening() {
        listening = false;
        if(shared==null){Thread pending=captureThread;if(pending!=null)pending.interrupt();}
    }

    /** Gboard cancelled the session: stop without delivering anything further. */
    public void stopRecognition() {
        cancelled = true;
        listening = false;
        decoder.shutdownNow();
        Thread pending=captureThread;if(pending!=null)pending.interrupt();
        GboardOfflineSpeechHost.CaptureSession old=shared;if(old!=null)old.close();
    }

    public void shutdown() {
        stopRecognition();
    }

    /** Gboard can resend a failed batch request; the local recognizer has no Google batch request to resend. */
    public void retry(Object callback) {
        cbStopRecognition(callback);
    }

    // ---- Session ----

    private void capture() {
        Object cb = callback;
        AudioRecord record = null;
        GboardOfflineSpeechHost.CaptureSession vad = null;
        GboardOfflineEndpointer endpointer = new GboardOfflineEndpointer();
        FloatBuffer current = new FloatBuffer();
        float[][] preroll = new float[GboardOfflineEndpointer.PREROLL_WINDOWS][];
        int prerollNext = 0;
        int sincePartial = 0;
        boolean noSpeech = false;
        try {
            if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
                fail(cb,ERROR_AUDIO);
                return;
            }
            try {
                vad = GboardOfflineSpeechHost.open(context);
                shared=vad;
                if(cancelled){vad.close();return;}
                if(!listening){vad.close();signalStopListening(cb);if(finished.compareAndSet(false,true))cbStopRecognition(cb);decoder.shutdown();return;}
            } catch (Throwable t) {
                if(!listening){if(vad!=null)vad.close();if(!cancelled){signalStopListening(cb);if(finished.compareAndSet(false,true))cbStopRecognition(cb);}decoder.shutdown();return;}
                Log.w(TAG, "Speech detection unavailable", t);
                fail(cb, ERROR_OTHER);
                return;
            }
            int minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minimum, SAMPLE_RATE / 2 * 2));
            if (record.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("microphone");
            if(cancelled){release(record);vad.close();return;}
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("microphone busy");
            }
            // The host owns prewarming and models; Gboard retains only its microphone/endpointer.
            // Native dictation and a Voice Edit command have separate result targets.
            cbReady(cb);
            cbListening(cb);

            short[] pcm = new short[GboardOfflineEndpointer.WINDOW_SAMPLES];
            int windows = 0;
            while (listening && !cancelled) {
                int read = readFully(record, pcm);
                if (read < pcm.length) throw new IllegalStateException("microphone read " + read);
                float[] window = new float[read];
                for (int i = 0; i < read; i++) window[i] = pcm[i] / 32768f;
                preroll[prerollNext] = window;
                prerollNext = (prerollNext + 1) % preroll.length;

                int event = endpointer.push(vad.probability(window), GboardOfflineEndpointer.levelDb(pcm, read));
                if (++windows % 3 == 0) cbLevel(cb, endpointer.meter());
                if (event == GboardOfflineEndpointer.UTTERANCE_START) {
                    // Like Gboard's own on-device engine: start of speech for every utterance.
                    cbSpeech(cb);
                    current.clear();
                    for (int i = 0; i < preroll.length; i++) {
                        float[] previous = preroll[(prerollNext + i) % preroll.length];
                        if (previous != null) current.append(previous);
                    }
                    sincePartial = 0;
                } else if (event == GboardOfflineEndpointer.UTTERANCE_END) {
                    current.append(window);
                    cbListening(cb);
                    finishUtterance(cb, current.copy());
                    current.clear();
                } else if (event == GboardOfflineEndpointer.UTTERANCE_DROPPED) {
                    cbListening(cb);
                    dropUtterance();
                    current.clear();
                } else if (event == GboardOfflineEndpointer.SESSION_END) {
                    break;
                } else if (event == GboardOfflineEndpointer.NO_SPEECH) {
                    noSpeech = true;
                    break;
                } else if (endpointer.inUtterance()) {
                    current.append(window);
                    if (++sincePartial >= PARTIAL_EVERY_WINDOWS && !decodePending && endpointer.utteranceHasSpeech()) {
                        sincePartial = 0;
                        partial(cb, current.copy());
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Microphone failed", t);
            release(record);
            if (vad != null) vad.releaseVad();
            fail(cb, ERROR_AUDIO);
            return;
        }
        release(record);
        vad.releaseVad();
        if (cancelled) return;
        if (endpointer.utteranceHasSpeech() && current.size() > 0) finishUtterance(cb, current.copy());
        signalStopListening(cb);
        final boolean silent = noSpeech && !endpointer.heardSpeech();
        execute(() -> {
            if (cancelled || !finished.compareAndSet(false, true)) return;
            if (silent) cbError(cb, ERROR_NO_SPEECH);
            else cbStopRecognition(cb);
            GboardOfflineSpeechHost.CaptureSession old=shared;if(old!=null)old.close();
            decoder.shutdown();
        });
    }

    /** Too little speech to transcribe: forget it, including any text shown for it. */
    private void dropUtterance() {
        utterance++;
        final String shown = lastPartial;
        lastPartial = null;
        execute(()->{GboardOfflineSpeechHost.CaptureSession current=shared;if(current!=null)current.reset();});
        if (shown != null) Log.i(TAG, "Dropped a short utterance after showing a partial");
    }

    private void partial(Object cb, float[] audio) {
        final int id = utterance;
        decodePending = true;
        execute(() -> {
            try {
                if (cancelled || id != utterance) return;
                String text = shared.transcribe(audio, audio.length, false);
                if (!cancelled && id == utterance && !text.isEmpty()) {
                    lastPartial = text;
                    cbResult(cb, separated(text), false);
                }
            } catch (Throwable t) {
                decodeFailed(cb, t);
            } finally {
                decodePending = false;
            }
        });
    }

    private void finishUtterance(Object cb, float[] audio) {
        final int id = utterance;
        utterance = id + 1;
        execute(() -> {
            try {
                if (cancelled) return;
                String text = shared.transcribe(audio, audio.length, true);
                String partial = lastPartial;
                lastPartial = null;
                if (text.isEmpty()) text = partial == null ? "" : partial;
                if (!cancelled && !text.isEmpty()) {
                    String sent = separated(text);
                    cbResult(cb, sent, true);
                    committed++;
                }
            } catch (Throwable t) {
                decodeFailed(cb, t);
            }
        });
        if (id == 0) Log.i(TAG, "First utterance " + audio.length * 1000L / SAMPLE_RATE + " ms");
    }

    /** Decoder thread only. */
    private String separated(String text) {
        return committed > 0 ? " " + text : text;
    }

    private void decodeFailed(Object cb, Throwable t) {
        Log.w(TAG, "Local speech decoding failed", t);
        listening = false;
        fail(cb, ERROR_OTHER);
    }

    private void fail(Object cb, int kind) {
        if (cancelled || !finished.compareAndSet(false, true)) return;
        cancelled = true;
        cbError(cb, kind);
        decoder.shutdownNow();
        GboardOfflineSpeechHost.CaptureSession old=shared;if(old!=null)old.close();
    }

    private void signalStopListening(Object cb) {
        if (stopListeningSent.compareAndSet(false, true)) cbStopListening(cb);
    }

    private void execute(Runnable task) {
        try {
            decoder.execute(task);
        } catch (RuntimeException ignored) {
            // Shut down after cancellation; nothing more to deliver.
        }
    }

    private static int readFully(AudioRecord record, short[] buffer) {
        int offset = 0;
        while (offset < buffer.length) {
            int n = record.read(buffer, offset, buffer.length - offset);
            if (n <= 0) return offset > 0 ? offset : n;
            offset += n;
        }
        return offset;
    }

    private static void release(AudioRecord record) {
        if (record == null) return;
        try {
            if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop();
        } catch (RuntimeException ignored) {
            // Already stopped.
        }
        record.release();
    }

    /** Growable float array for one utterance. */
    static final class FloatBuffer {
        private float[] data = new float[SAMPLE_RATE * 4];
        private int size;

        void append(float[] samples) {
            if (size + samples.length > data.length) data = Arrays.copyOf(data, Math.max(data.length * 2, size + samples.length));
            System.arraycopy(samples, 0, data, size, samples.length);
            size += samples.length;
        }

        void clear() {
            size = 0;
        }

        int size() {
            return size;
        }

        float[] copy() {
            return Arrays.copyOf(data, size);
        }
    }

    // ---- Placeholders the patch replaces with Gboard callback calls ----

    static void cbReady(Object callback) {}

    static void cbListening(Object callback) {}

    static void cbSpeech(Object callback) {}

    static void cbLevel(Object callback, int level) {}

    static void cbResult(Object callback, String text, boolean isFinal) {}

    static void cbStopListening(Object callback) {}

    static void cbStopRecognition(Object callback) {}

    static void cbError(Object callback, int kind) {}
}
