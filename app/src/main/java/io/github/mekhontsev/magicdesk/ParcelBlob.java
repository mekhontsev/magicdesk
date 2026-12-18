package io.github.mekhontsev.magicdesk;

import android.os.BadParcelableException;
import android.os.Build;
import android.os.Parcel;
import android.os.SharedMemory;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.nio.ByteBuffer;

/** Both ends of the private Binder protocol run on the same Android release. */
final class ParcelBlob {
    private ParcelBlob() { }

    static void write(Parcel parcel, byte[] bytes) {
        if (Build.VERSION.SDK_INT >= 33) parcel.writeBlob(bytes);
        else writeLegacy(parcel, bytes);
    }

    static byte[] read(Parcel parcel) {
        byte[] bytes = Build.VERSION.SDK_INT >= 33 ? parcel.readBlob() : readLegacy(parcel);
        if (bytes == null) throw new BadParcelableException("Missing Binder payload");
        return bytes;
    }

    static void writeLegacy(Parcel parcel, byte[] bytes) {
        boolean external = bytes.length > 16 * 1024;
        parcel.writeBoolean(external);
        if (!external) {
            parcel.writeByteArray(bytes);
            return;
        }
        try (SharedMemory memory = SharedMemory.create("MagicDesk", bytes.length)) {
            ByteBuffer output = memory.mapReadWrite();
            try { output.put(bytes); }
            finally { SharedMemory.unmap(output); }
            if (!memory.setProtect(OsConstants.PROT_READ))
                throw new BadParcelableException("Cannot seal Binder payload");
            memory.writeToParcel(parcel, 0);
        } catch (ErrnoException error) { throw new BadParcelableException(error); }
    }

    static byte[] readLegacy(Parcel parcel) {
        if (!parcel.readBoolean()) return parcel.createByteArray();
        try (SharedMemory memory = SharedMemory.CREATOR.createFromParcel(parcel)) {
            ByteBuffer input = memory.mapReadOnly();
            try {
                byte[] bytes = new byte[input.remaining()];
                input.get(bytes);
                return bytes;
            } finally { SharedMemory.unmap(input); }
        } catch (ErrnoException error) { throw new BadParcelableException(error); }
    }
}
