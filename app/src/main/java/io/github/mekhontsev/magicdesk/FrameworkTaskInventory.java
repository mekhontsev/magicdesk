package io.github.mekhontsev.magicdesk;

import android.os.Parcel;
import android.os.Parcelable;
import java.util.Objects;

/** Complete, ordered task snapshot from one query, including when it exceeds one Binder buffer. */
public final class FrameworkTaskInventory implements Parcelable {
    final FrameworkTaskSnapshot[] tasks;

    FrameworkTaskInventory(FrameworkTaskSnapshot[] tasks) {
        this.tasks = Objects.requireNonNull(tasks);
    }

    @Override public void writeToParcel(Parcel dest, int flags) {
        ParcelInventory.write(dest, tasks, flags);
    }

    @Override public int describeContents() { return CONTENTS_FILE_DESCRIPTOR; }

    public static final Creator<FrameworkTaskInventory> CREATOR = new Creator<>() {
        @Override public FrameworkTaskInventory createFromParcel(Parcel source) {
            return new FrameworkTaskInventory(ParcelInventory.read(source, FrameworkTaskSnapshot.CREATOR));
        }
        @Override public FrameworkTaskInventory[] newArray(int size) { return new FrameworkTaskInventory[size]; }
    };
}
