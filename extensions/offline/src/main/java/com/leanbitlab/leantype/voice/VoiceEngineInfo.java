package com.leanbitlab.leantype.voice;

import android.os.Parcel;
import android.os.Parcelable;

public final class VoiceEngineInfo implements Parcelable {
    public final int contractVersion;
    public final String pluginId;
    public final String displayName;
    public final boolean supportsVosk;
    public final boolean supportsWhisper;
    public final boolean supportsHybrid;

    public VoiceEngineInfo(int contractVersion, String pluginId, String displayName,
                           boolean supportsVosk, boolean supportsWhisper, boolean supportsHybrid) {
        this.contractVersion = contractVersion;
        this.pluginId = pluginId;
        this.displayName = displayName;
        this.supportsVosk = supportsVosk;
        this.supportsWhisper = supportsWhisper;
        this.supportsHybrid = supportsHybrid;
    }

    private VoiceEngineInfo(Parcel in) {
        contractVersion = in.readInt();
        pluginId = in.readString();
        displayName = in.readString();
        supportsVosk = in.readInt() != 0;
        supportsWhisper = in.readInt() != 0;
        supportsHybrid = in.readInt() != 0;
    }

    @Override public void writeToParcel(Parcel out, int flags) {
        out.writeInt(contractVersion);
        out.writeString(pluginId);
        out.writeString(displayName);
        out.writeInt(supportsVosk ? 1 : 0);
        out.writeInt(supportsWhisper ? 1 : 0);
        out.writeInt(supportsHybrid ? 1 : 0);
    }

    @Override public int describeContents() { return 0; }

    public static final Creator<VoiceEngineInfo> CREATOR = new Creator<VoiceEngineInfo>() {
        @Override public VoiceEngineInfo createFromParcel(Parcel in) { return new VoiceEngineInfo(in); }
        @Override public VoiceEngineInfo[] newArray(int size) { return new VoiceEngineInfo[size]; }
    };
}
