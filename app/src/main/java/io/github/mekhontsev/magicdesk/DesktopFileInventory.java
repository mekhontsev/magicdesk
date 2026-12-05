package io.github.mekhontsev.magicdesk;

import android.os.Parcel;
import android.os.Parcelable;
import java.util.Objects;

public final class DesktopFileInventory implements Parcelable {
    final DesktopFileInfo[] files;

    DesktopFileInventory(DesktopFileInfo[] files) {
        this.files = Objects.requireNonNull(files);
    }

    @Override public void writeToParcel(Parcel dest, int flags) {
        ParcelInventory.write(dest, files, flags);
    }

    @Override public int describeContents() { return CONTENTS_FILE_DESCRIPTOR; }

    public static final Creator<DesktopFileInventory> CREATOR = new Creator<>() {
        @Override public DesktopFileInventory createFromParcel(Parcel source) {
            return new DesktopFileInventory(ParcelInventory.read(source, DesktopFileInfo.CREATOR));
        }

        @Override public DesktopFileInventory[] newArray(int size) { return new DesktopFileInventory[size]; }
    };
}
