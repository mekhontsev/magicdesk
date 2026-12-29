package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Guest paths are stable. The host listener and the read-only binds live for one launch. */
final class VenusEnvironment {
    static final String ENDPOINT = "MAGICDESK_VENUS_ENDPOINT";
    static final String PROFILE = """
            # This launch replaces the guest graphics profile, not its Zink provider.
            if [ -r /etc/magicdesk/mesa-prefix ] && IFS= read -r _md_mesa < /etc/magicdesk/mesa-prefix; then
                _md_egl=$_md_mesa/share/glvnd/egl_vendor.d/50_mesa.json
                case $_md_mesa in
                    *:*) ;;
                    /*) if [ -r "$_md_mesa/lib/libGLX_shrootkit.so.0" ] && [ -r "$_md_egl" ]; then
                        export MAGICDESK_MESA_PREFIX="$_md_mesa"
                        case ":${LD_LIBRARY_PATH:-}:" in
                            *:"$_md_mesa/lib":*) ;;
                            *) export LD_LIBRARY_PATH="$_md_mesa/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" ;;
                        esac
                        export LIBGL_DRIVERS_PATH="$_md_mesa/lib/dri" GBM_BACKENDS_PATH="$_md_mesa/lib/gbm"
                        export __GLX_VENDOR_LIBRARY_NAME=${__GLX_VENDOR_LIBRARY_NAME-shrootkit}
                        export __EGL_VENDOR_LIBRARY_FILENAMES="$_md_egl"
                    fi ;;
                esac
                unset _md_mesa _md_egl
            fi
            unset LIBGL_ALWAYS_SOFTWARE
            export VN_DEBUG=vtest VTEST_SOCKET_NAME=/tmp/magicdesk-venus.sock
            export VK_DRIVER_FILES=/etc/magicdesk-venus.json VK_ICD_FILENAMES=/etc/magicdesk-venus.json
            export GALLIUM_DRIVER=zink MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=true
            """;
    // Advertise the ICD's API level, independent of the Vulkan header revision.
    private static final String MANIFEST = String.format(java.util.Locale.ROOT, """
            {"file_format_version":"1.0.0","ICD":{"library_path":"%s/libmagicdesk_venus_icd.so","api_version":"1.4.0"}}
            """, GuestGraphicalConnection.HELPERS);

    static Path prepare(Path root) throws IOException {
        Path directory = root.resolve("venus");
        Files.createDirectories(directory);
        Files.setPosixFilePermissions(directory, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        ShellScriptFile.installReadable(directory.resolve("icd.json"), MANIFEST);
        ShellScriptFile.installReadable(directory.resolve("profile.sh"), PROFILE);
        return directory;
    }

    static String arguments() {
        return String.format(java.util.Locale.ROOT, """
                if [ -n "${MAGICDESK_VENUS_ENDPOINT:-}" ]; then
                    if [ -z "${MAGICDESK_MOUNTED_HELPERS:-}" ]; then
                        set --%s "$@"
                    fi
                    set -- --socket-path /tmp/magicdesk-venus.sock "$MAGICDESK_VENUS_ENDPOINT" \
                      --bind-ro-create "$md_venus/icd.json" /etc/magicdesk-venus.json \
                      --bind-ro-create "$md_venus/profile.sh" /etc/profile.d/magicdesk-graphics.sh \
                      --env MAGICDESK_SHROOT_VENUS=1 "$@"
                fi
                """, GuestGraphicalConnection.APK_HELPERS);
    }

    private VenusEnvironment() { }
}
