package io.github.mekhontsev.magicdesk;

import android.os.BadParcelableException;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

/** Wire format for complete inventories of value-only parcelables (no Binder or FD members). */
final class ParcelInventory {
    private ParcelInventory() {}

    static <T extends Parcelable> void write(Parcel dest, T[] entries, int flags) {
        final Parcel data = Parcel.obtain();
        try {
            data.writeTypedArray(entries, flags);
            final boolean external = data.dataSize() > IBinder.getSuggestedMaxIpcSizeBytes() / 2;
            dest.writeBoolean(external);
            if (external) dest.writeBlob(data.marshall());
            else dest.appendFrom(data, 0, data.dataSize());
        } finally {
            data.recycle();
        }
    }

    static <T> T[] read(Parcel source, Parcelable.Creator<T> creator) {
        if (!source.readBoolean()) return readEntries(source, creator);
        final byte[] bytes = source.readBlob();
        if (bytes == null) throw new BadParcelableException("Missing inventory payload");
        final Parcel data = Parcel.obtain();
        try {
            data.unmarshall(bytes, 0, bytes.length);
            data.setDataPosition(0);
            return readEntries(data, creator);
        } finally {
            data.recycle();
        }
    }

    private static <T> T[] readEntries(Parcel data, Parcelable.Creator<T> creator) {
        final T[] entries = data.createTypedArray(creator);
        if (entries == null) throw new BadParcelableException("Missing inventory entries");
        return entries;
    }
}
