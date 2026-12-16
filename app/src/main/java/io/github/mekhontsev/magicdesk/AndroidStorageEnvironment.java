package io.github.mekhontsev.magicdesk;

import android.os.Environment;

import java.util.Map;

/** Direct access to the current executor's primary shared storage. A named environment
 * must also opt in before the Shroot launcher adds a mount. */
final class AndroidStorageEnvironment {
    static final String ENV = "MAGICDESK_ANDROID_STORAGE";
    enum Access { OFF, READ_ONLY, READ_WRITE }

    private AndroidStorageEnvironment() { }

    /** Names the storage in an executor's environment, or removes an inherited name. */
    static void apply(final Map<String, String> environment, final int uid) {
        environment.remove(ENV);
        final String storage = accessible(uid) ? storagePath() : null;
        if (storage != null && storage.startsWith("/")) environment.put(ENV, storage);
    }

    /** Whether an executor running as {@code uid} in this process can read and write all of the storage. */
    static boolean accessible(final int uid) {
        if (uid == ShellAccess.ROOT_UID || uid == ShellAccess.SHELL_UID) return true;
        try {
            return Environment.isExternalStorageManager();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String storagePath() {
        try {
            return Environment.getExternalStorageDirectory().getAbsolutePath();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static String shrootArguments() {
        return """
                if [ -f "$md_launch_file.storage" ]; then
                    IFS= read -r md_access < "$md_launch_file.storage" || exit 1
                    case "$md_access" in
                      READ_ONLY) md_bind=--bind-ro-create ;;
                      READ_WRITE) md_bind=--bind-create ;;
                      *) echo 'Invalid phone storage setting' >&2; exit 1 ;;
                    esac
                    if [ -n "${MAGICDESK_ANDROID_STORAGE:-}" ] && [ -d "$MAGICDESK_ANDROID_STORAGE" ]; then
                        set -- "$md_bind" "$MAGICDESK_ANDROID_STORAGE" /sdcard "$@"
                    fi
                fi
                """;
    }
}
