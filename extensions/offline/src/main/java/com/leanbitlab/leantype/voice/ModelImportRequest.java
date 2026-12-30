package com.leanbitlab.leantype.voice;

import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Parcelable;

public final class ModelImportRequest implements Parcelable {
    public final String engineType;
    public final String language;
    public final String sha256;
    public final long sizeBytes;
    public final ParcelFileDescriptor file;

    public ModelImportRequest(String engineType, String language, String sha256,
                              long sizeBytes, ParcelFileDescriptor file) {
        this.engineType = engineType;
        this.language = language;
        this.sha256 = sha256;
        this.sizeBytes = sizeBytes;
        this.file = file;
    }

    private ModelImportRequest(Parcel in) {
        engineType = in.readString();
        language = in.readString();
        sha256 = in.readString();
        sizeBytes = in.readLong();
        file = in.readParcelable(ParcelFileDescriptor.class.getClassLoader());
    }

    @Override public void writeToParcel(Parcel out, int flags) {
        out.writeString(engineType);
        out.writeString(language);
        out.writeString(sha256);
        out.writeLong(sizeBytes);
        out.writeParcelable(file, flags);
    }

    @Override public int describeContents() { return file != null ? file.describeContents() : 0; }

    public static final Creator<ModelImportRequest> CREATOR = new Creator<ModelImportRequest>() {
        @Override public ModelImportRequest createFromParcel(Parcel in) { return new ModelImportRequest(in); }
        @Override public ModelImportRequest[] newArray(int size) { return new ModelImportRequest[size]; }
    };
}
