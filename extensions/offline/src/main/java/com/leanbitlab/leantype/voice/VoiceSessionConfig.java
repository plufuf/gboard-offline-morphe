package com.leanbitlab.leantype.voice;

import android.os.Parcel;
import android.os.Parcelable;

public final class VoiceSessionConfig implements Parcelable {
    public final String sessionId;
    public final String mode;
    public final String languageTag;
    public final int sampleRate;
    public final boolean enablePartial;
    public final int maxSegmentMs;
    public final int hybridTimeoutMs;
    public final boolean hybridFallbackToVosk;
    public final int cpuThreads;
    public final String customPrompt;

    public VoiceSessionConfig(String sessionId, String mode, String languageTag, int sampleRate,
                              boolean enablePartial, int maxSegmentMs, int hybridTimeoutMs,
                              boolean hybridFallbackToVosk, int cpuThreads, String customPrompt) {
        this.sessionId = sessionId;
        this.mode = mode;
        this.languageTag = languageTag;
        this.sampleRate = sampleRate;
        this.enablePartial = enablePartial;
        this.maxSegmentMs = maxSegmentMs;
        this.hybridTimeoutMs = hybridTimeoutMs;
        this.hybridFallbackToVosk = hybridFallbackToVosk;
        this.cpuThreads = cpuThreads;
        this.customPrompt = customPrompt;
    }

    private VoiceSessionConfig(Parcel in) {
        sessionId = in.readString();
        mode = in.readString();
        languageTag = in.readString();
        sampleRate = in.readInt();
        enablePartial = in.readInt() != 0;
        maxSegmentMs = in.readInt();
        hybridTimeoutMs = in.readInt();
        hybridFallbackToVosk = in.readInt() != 0;
        cpuThreads = in.readInt();
        customPrompt = in.readString();
    }

    @Override public void writeToParcel(Parcel out, int flags) {
        out.writeString(sessionId);
        out.writeString(mode);
        out.writeString(languageTag);
        out.writeInt(sampleRate);
        out.writeInt(enablePartial ? 1 : 0);
        out.writeInt(maxSegmentMs);
        out.writeInt(hybridTimeoutMs);
        out.writeInt(hybridFallbackToVosk ? 1 : 0);
        out.writeInt(cpuThreads);
        out.writeString(customPrompt);
    }

    @Override public int describeContents() { return 0; }

    public static final Creator<VoiceSessionConfig> CREATOR = new Creator<VoiceSessionConfig>() {
        @Override public VoiceSessionConfig createFromParcel(Parcel in) { return new VoiceSessionConfig(in); }
        @Override public VoiceSessionConfig[] newArray(int size) { return new VoiceSessionConfig[size]; }
    };
}
