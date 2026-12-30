package offline.gboard.runtime;

/** Splits a 16 kHz microphone stream into utterances using Local Model Host VAD. */
final class GboardOfflineEndpointer {
    static final int WINDOW_SAMPLES = 512;
    static final int NONE = 0;
    static final int UTTERANCE_START = 1;
    static final int UTTERANCE_END = 2;
    static final int SESSION_END = 3;
    static final int NO_SPEECH = 4;
    static final int UTTERANCE_DROPPED = 5;
    static final int PREROLL_WINDOWS = 10;
    private static final int START_WINDOWS = 3;
    private static final int END_WINDOWS = 22;
    private static final int MAX_UTTERANCE_WINDOWS = 625;
    private static final int MIN_SPEECH_WINDOWS = 8;
    private static final int NO_SPEECH_WINDOWS = 188;
    private static final int TRAILING_WINDOWS = 156;
    private static final float SPEECH = 0.5f;
    private static final float QUIET = 0.35f;

    private int windows;
    private int speechRun;
    private int quietRun;
    private int utteranceWindows;
    private int utteranceSpeech;
    private int sinceLastUtterance;
    private boolean inUtterance;
    private boolean heardSpeech;
    private float lastLevel = -100f;

    int push(float probability, float levelDb) {
        lastLevel = levelDb;
        windows++;
        if (inUtterance) {
            utteranceWindows++;
            if (probability >= SPEECH) utteranceSpeech++;
            quietRun = probability < QUIET ? quietRun + 1 : 0;
            if (quietRun >= END_WINDOWS || utteranceWindows >= MAX_UTTERANCE_WINDOWS) {
                inUtterance = false;
                speechRun = 0;
                sinceLastUtterance = 0;
                return utteranceSpeech >= MIN_SPEECH_WINDOWS ? UTTERANCE_END : UTTERANCE_DROPPED;
            }
            return NONE;
        }
        sinceLastUtterance++;
        speechRun = probability >= SPEECH ? speechRun + 1 : 0;
        if (speechRun >= START_WINDOWS) {
            inUtterance = true;
            heardSpeech = true;
            utteranceWindows = speechRun;
            utteranceSpeech = speechRun;
            quietRun = 0;
            return UTTERANCE_START;
        }
        if (!heardSpeech && windows >= NO_SPEECH_WINDOWS) return NO_SPEECH;
        if (heardSpeech && sinceLastUtterance >= TRAILING_WINDOWS) return SESSION_END;
        return NONE;
    }

    boolean inUtterance() { return inUtterance; }
    boolean heardSpeech() { return heardSpeech; }
    boolean utteranceHasSpeech() { return inUtterance && utteranceSpeech >= MIN_SPEECH_WINDOWS; }

    int meter() {
        float scaled = (lastLevel + 60f) / 45f;
        return Math.round(Math.max(0f, Math.min(1f, scaled)) * 100f);
    }

    static float levelDb(short[] samples, int count) {
        if (count <= 0) return -100f;
        double sum = 0;
        for (int i = 0; i < count; i++) {
            double sample = samples[i] / 32768.0;
            sum += sample * sample;
        }
        double rms = Math.sqrt(sum / count);
        return rms <= 1e-5 ? -100f : (float) (20 * Math.log10(rms));
    }
}
