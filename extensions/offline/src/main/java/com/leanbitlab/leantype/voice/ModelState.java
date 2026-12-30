package com.leanbitlab.leantype.voice;

import android.os.Parcel;
import android.os.Parcelable;

public final class ModelState implements Parcelable {
    public static final int STATE_MISSING = 0;
    public static final int STATE_LOADING = 1;
    public static final int STATE_READY = 2;
    public static final int STATE_ERROR = 3;

    public final String engineType;
    public final int state;
    public final String message;

    public ModelState(String engineType, int state, String message) {
        this.engineType = engineType;
        this.state = state;
        this.message = message;
    }

    private ModelState(Parcel in) {
        engineType = in.readString();
        state = in.readInt();
        message = in.readString();
    }

    @Override public void writeToParcel(Parcel out, int flags) {
        out.writeString(engineType);
        out.writeInt(state);
        out.writeString(message);
    }

    @Override public int describeContents() { return 0; }

    public static final Creator<ModelState> CREATOR = new Creator<ModelState>() {
        @Override public ModelState createFromParcel(Parcel in) { return new ModelState(in); }
        @Override public ModelState[] newArray(int size) { return new ModelState[size]; }
    };
}
