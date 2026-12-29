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

    @Test public void explicitRouteAddsOnlyItsOwnArgumentsAndReadOnlyFiles() throws Exception {
        Path dir = VenusEnvironment.prepare(temp.getRoot().toPath());
        assertTrue(Files.readString(dir.resolve("icd.json")).contains("/tmp/magicdesk-venus-icd.so"));
        assertEquals(VenusEnvironment.PROFILE, Files.readString(dir.resolve("profile.sh")));
        var command = List.of("sh", "-c", VenusEnvironment.arguments() + "printf '%s\\n' \"$@\"", "sh", "--", "one argument");
        var pb = new ProcessBuilder(command);
        pb.environment().remove(VenusEnvironment.ENDPOINT);
        pb.environment().remove("MAGICDESK_GUEST_LIBRARIES");
        assertEquals("--\none argument\n", FixtureCommand.output(pb,0,5000));
        pb.environment().put(VenusEnvironment.ENDPOINT, "unique endpoint");
        pb.environment().put("MAGICDESK_GUEST_LIBRARIES", "/apk/a ' b");
        pb.environment().put("md_venus", dir.toString());
        String output = FixtureCommand.output(pb,0,5000);
        assertEquals(List.of("--socket-path", "/tmp/magicdesk-venus.sock", "unique endpoint",
                "--bind-ro-create", "/apk/a ' b/libmagicdesk_venus_icd.so", "/tmp/magicdesk-venus-icd.so",
                "--bind-ro-create", "/apk/a ' b/libmagicdesk_venus_probe.so", "/tmp/magicdesk-venus-probe.so",
                "--bind-ro-create", dir.resolve("icd.json").toString(), "/tmp/magicdesk-venus-icd.json",
                "--bind-ro-create", dir.resolve("profile.sh").toString(), "/etc/profile.d/magicdesk-graphics.sh",
                "--env", "MAGICDESK_SHROOT_VENUS=1", "--", "one argument"), output.lines().toList());
    }
}
