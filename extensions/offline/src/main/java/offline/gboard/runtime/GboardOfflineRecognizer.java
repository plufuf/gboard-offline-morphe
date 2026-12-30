package offline.gboard.runtime;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gboard-native recognizer adapter backed by the upstream LeanType Whisper companion.
 * Gboard retains the microphone key, listening UI, editor and result callback. Whisper.cpp
 * receives the captured 16 kHz PCM stream through the companion's AIDL service.
 */
public final class GboardOfflineRecognizer {
    private static final String TAG = "GboardOfflineWhisper";
    private static final int SAMPLE_RATE = 16000;
    static final int ERROR_AUDIO = 0;
    static final int ERROR_NO_SPEECH = 1;
    static final int ERROR_OTHER = 2;

    private final Context context;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AtomicBoolean stopListeningSent = new AtomicBoolean();
    private volatile GboardOfflineSpeechHost.CaptureSession speech;
    private volatile AudioRecord activeRecord;
    private volatile Thread captureThread;
    private volatile Object callback;
    private volatile boolean listening;
    private volatile boolean cancelled;

    private GboardOfflineRecognizer(Context context) {
        this.context = context;
    }

    public static GboardOfflineRecognizer create(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        return new GboardOfflineRecognizer(app != null ? app : context);
    }

    public void start(Object callback) {
        if (!started.compareAndSet(false, true)) return;
        this.callback = callback;
        listening = true;
        Thread thread = new Thread(this::capture, "GboardLeanTypeWhisper");
        thread.setPriority(Thread.MAX_PRIORITY);
        captureThread = thread;
        thread.start();
    }

    /** Called by Gboard when the microphone key is tapped again. */
    public void stopListening() {
        listening = false;
        AudioRecord record = activeRecord;
        if (record != null) {
            try {
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop();
            } catch (RuntimeException ignored) {}
        }
    }

    /** Cancellation is different from stop: discard audio and never insert a result. */
    public void stopRecognition() {
        cancelled = true;
        listening = false;
        AudioRecord record = activeRecord;
        if (record != null) {
            try {
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop();
            } catch (RuntimeException ignored) {}
        }
        GboardOfflineSpeechHost.CaptureSession current = speech;
        if (current != null) current.cancel();
    }

    public void shutdown() {
        stopRecognition();
    }

    public void retry(Object callback) {
        cbStopRecognition(callback);
    }

    private void capture() {
        final Object cb = callback;
        AudioRecord record = null;
        GboardOfflineSpeechHost.CaptureSession session = null;
        GboardOfflineEndpointer endpointer = new GboardOfflineEndpointer();
        boolean noSpeech = false;
        try {
            if (context == null ||
                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                fail(cb, ERROR_AUDIO);
                return;
            }

            // Connect and validate the imported Whisper model before opening the microphone.
            session = GboardOfflineSpeechHost.open(context);
            speech = session;
            if (cancelled) return;

            int minimum = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IllegalStateException("Android returned an invalid microphone buffer size.");

            record = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minimum * 2, SAMPLE_RATE)
            );
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException("Android could not initialize the microphone.");
            }
            if (cancelled) return;
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("Android did not start microphone recording.");
            }
            activeRecord = record;

            cbReady(cb);
            cbListening(cb);

            short[] pcm = new short[GboardOfflineEndpointer.WINDOW_SAMPLES];
            int windows = 0;
            long startedAt = android.os.SystemClock.elapsedRealtime();
            while (listening && !cancelled) {
                int read = record.read(pcm, 0, pcm.length, AudioRecord.READ_BLOCKING);
                if (read <= 0) {
                    if (!listening || cancelled) break;
                    throw new IllegalStateException("Microphone read failed: " + read);
                }
                if (cancelled) break;

                session.append(pcm, read);
                float[] normalized = new float[read];
                for (int i = 0; i < read; i++) normalized[i] = pcm[i] / 32768f;
                int event = endpointer.push(
                    GboardOfflineSpeechHost.probability(normalized),
                    GboardOfflineEndpointer.levelDb(pcm, read)
                );

                if (++windows % 3 == 0) cbLevel(cb, endpointer.meter());
                if (event == GboardOfflineEndpointer.UTTERANCE_START) {
                    cbSpeech(cb);
                } else if (event == GboardOfflineEndpointer.UTTERANCE_END ||
                           event == GboardOfflineEndpointer.UTTERANCE_DROPPED) {
                    cbListening(cb);
                } else if (event == GboardOfflineEndpointer.NO_SPEECH) {
                    noSpeech = true;
                    break;
                } else if (event == GboardOfflineEndpointer.SESSION_END) {
                    break;
                }

                // Hard safety bound; the upstream Whisper engine also has a bounded audio buffer.
                if (android.os.SystemClock.elapsedRealtime() - startedAt > 180000L) break;
            }
        } catch (Throwable error) {
            if (!cancelled) {
                Log.e(TAG, "Whisper voice capture failed", error);
                showErrorMessage(error.getMessage());
                cleanup(record, session);
                fail(cb, error instanceof SecurityException ? ERROR_OTHER : ERROR_AUDIO);
            }
            return;
        }

        cleanupRecord(record);
        if (cancelled) {
            if (session != null) session.close();
            return;
        }

        signalStopListening(cb);
        try {
            // The upstream plugin decodes at EOF and returns its actual Whisper transcription.
            String text = session.finish();
            if (cancelled) return;
            if (text == null || text.trim().isEmpty() || (noSpeech && !endpointer.heardSpeech())) {
                finishError(cb, ERROR_NO_SPEECH);
            } else if (finished.compareAndSet(false, true)) {
                cbResult(cb, text.trim(), true);
                cbStopRecognition(cb);
            }
        } catch (Throwable error) {
            if (!cancelled) {
                Log.e(TAG, "Upstream Whisper transcription failed", error);
                showErrorMessage(error.getMessage());
                fail(cb, ERROR_OTHER);
            }
        } finally {
            if (session != null) session.close();
            speech = null;
        }
    }

    private void cleanup(AudioRecord record, GboardOfflineSpeechHost.CaptureSession session) {
        cleanupRecord(record);
        if (session != null) session.close();
        speech = null;
    }

    private void cleanupRecord(AudioRecord record) {
        if (record == null) return;
        if (activeRecord == record) activeRecord = null;
        try {
            if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop();
        } catch (RuntimeException ignored) {}
        try { record.release(); } catch (RuntimeException ignored) {}
    }

    private void showErrorMessage(String message) {
        if (context == null || message == null || message.trim().isEmpty()) return;
        new Handler(Looper.getMainLooper()).post(() ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        );
    }

    private void finishError(Object cb, int kind) {
        if (finished.compareAndSet(false, true)) {
            cbError(cb, kind);
            cbStopRecognition(cb);
        }
    }

    private void fail(Object cb, int kind) {
        if (cancelled || !finished.compareAndSet(false, true)) return;
        cancelled = true;
        listening = false;
        cbError(cb, kind);
        GboardOfflineSpeechHost.CaptureSession current = speech;
        if (current != null) current.cancel();
    }

    private void signalStopListening(Object cb) {
        if (stopListeningSent.compareAndSet(false, true)) cbStopListening(cb);
    }

    // The Morphe patch resolves these callback roles against the exact Gboard 18.8.3 interface.
    static void cbReady(Object callback) {}
    static void cbListening(Object callback) {}
    static void cbSpeech(Object callback) {}
    static void cbLevel(Object callback, int level) {}
    static void cbResult(Object callback, String text, boolean isFinal) {}
    static void cbStopListening(Object callback) {}
    static void cbStopRecognition(Object callback) {}
    static void cbError(Object callback, int kind) {}
}
