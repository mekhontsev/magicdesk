package io.github.mekhontsev.magicdesk;

import android.os.BadParcelableException;
import android.os.Parcel;
import android.os.Parcelable;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** A bounded producer's bytes; Parcel keeps large blobs outside the Binder transaction. */
public final class BinderPayload implements Parcelable {
    final byte[] bytes;

    BinderPayload(byte[] bytes) {
        this.bytes = Objects.requireNonNull(bytes);
    }

    static BinderPayload fromText(String text) {
        return new BinderPayload(text.getBytes(StandardCharsets.UTF_8));
    }

    String text() {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeBlob(bytes);
    }

    @Override public int describeContents() { return CONTENTS_FILE_DESCRIPTOR; }

    public static final Creator<BinderPayload> CREATOR = new Creator<>() {
        @Override public BinderPayload createFromParcel(Parcel source) {
            byte[] bytes = source.readBlob();
            if (bytes == null) throw new BadParcelableException("Missing Binder payload");
            return new BinderPayload(bytes);
        }

        @Override public BinderPayload[] newArray(int size) { return new BinderPayload[size]; }
    };
}
