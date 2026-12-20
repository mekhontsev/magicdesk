package android.security.keystore2;

/** Compile-only bootstrap for app_process on Android 12 and later. */
public final class AndroidKeyStoreProvider {
    public static native void install();
}
