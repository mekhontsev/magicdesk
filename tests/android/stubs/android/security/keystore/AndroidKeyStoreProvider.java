package android.security.keystore;

/** Compile-only bootstrap for app_process on Android 11. */
public final class AndroidKeyStoreProvider {
    public static native void install();
}
