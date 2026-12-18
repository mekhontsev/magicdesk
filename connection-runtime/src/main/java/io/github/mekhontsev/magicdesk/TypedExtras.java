package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import java.util.AbstractList;
import java.util.List;

/** Type checks for both external Intents and saved state, including pre-typed Parcel APIs. */
@SuppressWarnings("deprecation")
public final class TypedExtras {
    private TypedExtras() { }

    static List<android.net.Uri> streams(Intent intent) {
        return Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())
                ? list(intent, Intent.EXTRA_STREAM, android.net.Uri.class)
                : java.util.Collections.singletonList(get(intent, Intent.EXTRA_STREAM, android.net.Uri.class));
    }

    public static <T extends Parcelable> T get(Intent intent, String key, Class<T> type) {
        return Build.VERSION.SDK_INT >= 34 ? intent.getParcelableExtra(key, type)
                : checked(intent.getParcelableExtra(key), type);
    }

    public static <T extends Parcelable> T get(Bundle state, String key, Class<T> type) {
        return Build.VERSION.SDK_INT >= 34 ? state.getParcelable(key, type)
                : checked(state.getParcelable(key), type);
    }

    public static <T extends Parcelable> List<T> list(Intent intent, String key, Class<T> type) {
        return Build.VERSION.SDK_INT >= 34 ? intent.getParcelableArrayListExtra(key, type)
                : checkedList(intent.getParcelableArrayListExtra(key), type);
    }

    public static <T extends Parcelable> List<T> list(Bundle state, String key, Class<T> type) {
        return Build.VERSION.SDK_INT >= 34 ? state.getParcelableArrayList(key, type)
                : checkedList(state.getParcelableArrayList(key), type);
    }

    private static <T> T checked(Object value, Class<T> type) {
        return type.isInstance(value) ? type.cast(value) : null;
    }

    private static <T> List<T> checkedList(List<?> values, Class<T> type) {
        // Incoming shares are consumed up to a caller-owned limit; do not scan the tail here.
        return values == null ? null : new AbstractList<>() {
            @Override public int size() { return values.size(); }
            @Override public T get(int index) { return checked(values.get(index), type); }
        };
    }
}
