package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Guest paths are stable. The host listener and the read-only binds live for one launch. */
final class VenusEnvironment {
    static final String ENDPOINT = "MAGICDESK_VENUS_ENDPOINT";
    static final String PROFILE = """
            unset LIBGL_ALWAYS_SOFTWARE
            export VN_DEBUG=vtest VTEST_SOCKET_NAME=/tmp/magicdesk-venus.sock
            export VK_DRIVER_FILES=/tmp/magicdesk-venus-icd.json VK_ICD_FILENAMES=/tmp/magicdesk-venus-icd.json
            export GALLIUM_DRIVER=zink MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=true
            """;
    // Advertise the ICD's API level, independent of the Vulkan header revision.
    private static final String MANIFEST = """
            {"file_format_version":"1.0.0","ICD":{"library_path":"/tmp/magicdesk-venus-icd.so","api_version":"1.4.0"}}
            """;

    static Path prepare(Path root) throws IOException {
        Path directory = root.resolve("venus");
        Files.createDirectories(directory);
        Files.setPosixFilePermissions(directory, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        ShellScriptFile.installReadable(directory.resolve("icd.json"), MANIFEST);
        ShellScriptFile.installReadable(directory.resolve("profile.sh"), PROFILE);
        return directory;
    }

    static String arguments() {
        return """
                if [ -n "${MAGICDESK_VENUS_ENDPOINT:-}" ]; then
                    set -- --socket-path /tmp/magicdesk-venus.sock "$MAGICDESK_VENUS_ENDPOINT" \
                      --bind-ro-create "${MAGICDESK_GUEST_LIBRARIES:?Missing helpers}/libmagicdesk_venus_icd.so" /tmp/magicdesk-venus-icd.so \
                      --bind-ro-create "$MAGICDESK_GUEST_LIBRARIES/libmagicdesk_venus_probe.so" /tmp/magicdesk-venus-probe.so \
                      --bind-ro-create "$md_venus/icd.json" /tmp/magicdesk-venus-icd.json \
                      --bind-ro-create "$md_venus/profile.sh" /etc/profile.d/magicdesk-graphics.sh \
                      --env MAGICDESK_SHROOT_VENUS=1 "$@"
                fi
                """;
    }

    private VenusEnvironment() { }
}
