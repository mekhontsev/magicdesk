package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class VenusEnvironmentTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void venusChangesVulkanWithoutReplacingTheSelectedZink() throws Exception {
        Path root = temp.getRoot().toPath();
        Path mesa = temp.newFolder("mesa").toPath();
        Path marker = root.resolve("mesa-prefix");
        String profile = VenusEnvironment.PROFILE.replace("/etc/magicdesk/mesa-prefix", marker.toString());
        var pb = new ProcessBuilder("sh", "-eu", "-c", """
                export LD_LIBRARY_PATH=/other VK_DRIVER_FILES=/old LIBGL_ALWAYS_SOFTWARE=1
                """ + profile + profile + """
                test "$VK_DRIVER_FILES" = /etc/magicdesk-venus.json
                test "$VK_ICD_FILENAMES" = "$VK_DRIVER_FILES"
                test "$GALLIUM_DRIVER" = zink
                test -z "${LIBGL_ALWAYS_SOFTWARE-}"
                printf '%s|%s|%s|%s' "$LD_LIBRARY_PATH" "${__GLX_VENDOR_LIBRARY_NAME-}" "${__EGL_VENDOR_LIBRARY_FILENAMES-}" "${MAGICDESK_MESA_PREFIX-}"
                """);
        pb.environment().remove("MAGICDESK_MESA_PREFIX");
        pb.environment().remove("__GLX_VENDOR_LIBRARY_NAME");
        pb.environment().remove("__EGL_VENDOR_LIBRARY_FILENAMES");
        assertEquals("/other|||", FixtureCommand.output(pb, 0, 5000));
        Files.writeString(marker, mesa + "\n");
        assertEquals("/other|||", FixtureCommand.output(pb, 0, 5000));
        Files.createFile(Files.createDirectories(mesa.resolve("lib")).resolve("libGLX_shrootkit.so.0"));
        Path egl = Files.createFile(Files.createDirectories(mesa.resolve("share/glvnd/egl_vendor.d")).resolve("50_mesa.json"));
        assertEquals(mesa + "/lib:/other|shrootkit|" + egl + "|" + mesa, FixtureCommand.output(pb, 0, 5000));
    }

    @Test public void explicitRouteAddsOnlyItsOwnArgumentsAndReadOnlyFiles() throws Exception {
        Path dir = VenusEnvironment.prepare(temp.getRoot().toPath());
        assertTrue(Files.readString(dir.resolve("icd.json")).contains(
                GuestGraphicalConnection.HELPERS + "/libmagicdesk_venus_icd.so"));
        assertEquals(VenusEnvironment.PROFILE, Files.readString(dir.resolve("profile.sh")));
        var command = List.of("sh", "-c", VenusEnvironment.arguments() + "printf '%s\\n' \"$@\"", "sh", "--", "one argument");
        var pb = new ProcessBuilder(command);
        pb.environment().remove(VenusEnvironment.ENDPOINT);
        pb.environment().remove("MAGICDESK_MOUNTED_HELPERS");
        pb.environment().remove("MAGICDESK_GUEST_LIBRARIES");
        assertEquals("--\none argument\n", FixtureCommand.output(pb,0,5000));
        pb.environment().put(VenusEnvironment.ENDPOINT, "unique endpoint");
        pb.environment().put("MAGICDESK_GUEST_LIBRARIES", "/apk/a ' b");
        pb.environment().put("md_venus", dir.toString());
        String output = FixtureCommand.output(pb,0,5000);
        assertEquals(List.of("--socket-path", "/tmp/magicdesk-venus.sock", "unique endpoint",
                "--bind-ro-create", dir.resolve("icd.json").toString(), "/etc/magicdesk-venus.json",
                "--bind-ro-create", dir.resolve("profile.sh").toString(), "/etc/profile.d/magicdesk-graphics.sh",
                "--env", "MAGICDESK_SHROOT_VENUS=1",
                "--bind-ro-create", "/apk/a ' b", "/etc/magicdesk-helpers", "--", "one argument"), output.lines().toList());
    }
}
