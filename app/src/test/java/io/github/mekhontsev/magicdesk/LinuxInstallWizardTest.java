package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

public final class LinuxInstallWizardTest {
    private static final Path SHROOTKIT = Path.of("..", "vendor", "shrootkit", "shrootkit");

    @Test public void everyStageOfThePinnedShrootKitHasItsOwnTitle() throws Exception {
        final String installer = Files.readString(SHROOTKIT, StandardCharsets.UTF_8);
        final String titles = RuntimeSourceFixture.methods("LinuxInstallActivity", "stageTitle");
        final java.util.regex.Matcher stage = java.util.regex.Pattern
                .compile("(?m)^\\s*set_stage ([a-z][a-z-]*)").matcher(installer);
        final java.util.Set<String> stages = new java.util.TreeSet<>();
        while (stage.find()) stages.add(stage.group(1));
        assertTrue("no stages found", stages.contains("download") && stages.contains("complete"));
        for (final String name : stages) {
            assertTrue("no title for stage " + name, titles.contains("case \"" + name + "\" ->"));
        }
    }

    @Test public void pinnedShrootKitListingParsesWithEveryDefaultAvailable() throws Exception {
        final Process process = new ProcessBuilder("sh", SHROOTKIT.toString(), "--list-json")
                .redirectError(ProcessBuilder.Redirect.to(new java.io.File("/dev/null"))).start();
        final String json = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor());
        final var catalog = LinuxInstallCatalog.parse(json);
        final var debian = catalog.find("debian");
        assertNotNull(debian);
        assertTrue(debian.gui().contains("apps"));
        assertTrue(catalog.gpu().containsAll(List.of("keep", "software")));
        assertTrue(catalog.fonts().contains("keep"));
        assertTrue(debian.gui().contains(debian.defaultGui()));
        assertTrue(debian.packageOptions());
        assertFalse(debian.description().isEmpty());
        assertNotNull(catalog.find("steamos"));
        for (var distribution : catalog.distributions()) {
            assertTrue(distribution.id(), distribution.gui().contains(distribution.defaultGui()));
        }
    }

    @Test public void listingRejectsOtherFormatsButPreservesNewRecipeChoices() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> LinuxInstallCatalog.parse(
                "{\"format\":2,\"distributions\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> LinuxInstallCatalog.parse(
                "{\"format\":1,\"distributions\":[],\"gpu\":[],\"fonts\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> LinuxInstallCatalog.parse(
                "{\"format\":1,\"distributions\":[{\"id\":\"../x\",\"version\":\"1\",\"gui\":[\"apps\"],"
                        + "\"defaultGui\":\"apps\",\"defaultGpu\":\"keep\",\"supportsPackageOptions\":true}]}"));
        final var catalog = LinuxInstallCatalog.parse("{\"format\":1,\"distributions\":["
                + "{\"id\":\"a\",\"version\":\"1\",\"gui\":[\"future\",\"none\",\"apps\"],\"defaultGui\":\"apps\","
                + "\"defaultGpu\":\"keep\",\"supportsPackageOptions\":false},"
                + "{\"id\":\"b\",\"version\":\"1\",\"gui\":[\"future\"],\"defaultGui\":\"future\","
                + "\"defaultGpu\":\"keep\",\"supportsPackageOptions\":true}],\"gpu\":[\"keep\",\"newgpu\"],\"fonts\":[\"keep\"]}");
        assertEquals(List.of("future", "none", "apps"), catalog.find("a").gui());
        assertEquals(List.of("keep", "newgpu"), catalog.gpu());
        assertFalse(catalog.find("a").packageOptions());
        assertEquals("future", catalog.find("b").defaultGui());
    }

    @Test public void wizardValidationMatchesTheInstaller() {
        assertTrue(LinuxInstallCatalog.validName("debian") && LinuxInstallCatalog.validName("work-2.x_y"));
        for (String name : new String[] {null, "", "-x", ".x", "a b", "a/b", "x".repeat(65)}) {
            assertFalse(String.valueOf(name), LinuxInstallCatalog.validName(name));
        }
        assertTrue(LinuxInstallCatalog.validUser("") && LinuxInstallCatalog.validUser("alex")
                && LinuxInstallCatalog.validUser("_svc-1"));
        assertFalse(LinuxInstallCatalog.validUser("root") || LinuxInstallCatalog.validUser("Alex")
                || LinuxInstallCatalog.validUser("1x"));
        assertTrue(LinuxInstallCatalog.validPackages("") && LinuxInstallCatalog.validPackages("git htop")
                && LinuxInstallCatalog.validPackages("g++  libc6-dev"));
        assertFalse(LinuxInstallCatalog.validPackages("--yes") || LinuxInstallCatalog.validPackages("git;rm")
                || LinuxInstallCatalog.validPackages("$(id)"));
    }


    @Test public void recordsFollowTheShrootKitContract() {
        assertEquals("packages", LinuxInstallOperation.Event.parse("@@shrootkit stage packages").stage());
        assertEquals("build-dependencies",
                LinuxInstallOperation.Event.parse("@@shrootkit stage build-dependencies").stage());
        assertEquals(LinuxInstallOperation.Outcome.OK, LinuxInstallOperation.Event.parse("@@shrootkit result ok").outcome());
        final var cancelled = LinuxInstallOperation.Event.parse("@@shrootkit result cancelled");
        assertEquals(LinuxInstallOperation.Outcome.CANCELLED, cancelled.outcome());
        assertEquals(LinuxInstallOperation.Retained.NO, cancelled.retained());
        final var failed = LinuxInstallOperation.Event.parse(
                "@@shrootkit result failed stage=packages status=23 retained=yes resume=yes");
        assertEquals(LinuxInstallOperation.Outcome.FAILED, failed.outcome());
        assertEquals("packages", failed.failedStage());
        assertEquals(23, failed.status());
        assertEquals(LinuxInstallOperation.Retained.YES, failed.retained());
        assertTrue(failed.resume());
        final var unknown = LinuxInstallOperation.Event.parse(
                "@@shrootkit result failed stage=image status=1 retained=unknown resume=no");
        assertEquals(LinuxInstallOperation.Retained.UNKNOWN, unknown.retained());
        assertFalse(unknown.resume());
        assertNull(LinuxInstallOperation.Event.parse("installing @@shrootkit stage x"));
        assertNull(LinuxInstallOperation.Event.parse("@@shrootkit stage Bad;Stage"));
        assertNull(LinuxInstallOperation.Event.parse("@@magicdesk stage packages"));
        assertNull(LinuxInstallOperation.Event.parse("@@shrootkit result maybe"));
    }

    @Test public void successNeedsTheOkRecordAndStatusZero() {
        final var ok = LinuxInstallOperation.Event.parse("@@shrootkit result ok");
        final var cancelled = LinuxInstallOperation.Event.parse("@@shrootkit result cancelled");
        final var failed = LinuxInstallOperation.Event.parse("@@shrootkit result failed stage=x status=1 retained=no resume=no");
        assertEquals(LinuxInstallOperation.State.COMPLETED, LinuxInstallOperation.outcome(false, ok, 0, ""));
        assertEquals(LinuxInstallOperation.State.FAILED, LinuxInstallOperation.outcome(false, ok, 1, ""));
        assertEquals(LinuxInstallOperation.State.FAILED, LinuxInstallOperation.outcome(false, null, 0, ""));
        assertEquals(LinuxInstallOperation.State.FAILED, LinuxInstallOperation.outcome(false, ok, 0, "lost stream"));
        assertEquals(LinuxInstallOperation.State.FAILED, LinuxInstallOperation.outcome(false, failed, 1, ""));
        assertEquals(LinuxInstallOperation.State.CANCELLED, LinuxInstallOperation.outcome(false, cancelled, 0, ""));
        assertEquals(LinuxInstallOperation.State.CANCELLED, LinuxInstallOperation.outcome(true, null, -1, ""));
    }

    @Test public void packageOptionsAndGraphicsFollowTheirOwnCatalogFields() {
        final var plain = new LinuxInstallCatalog.Distribution("steamos", "1", "", List.of("plasma"), "plasma",
                "auto", false);
        assertEquals(List.of("--gui", "plasma", "--gpu", "auto", "--protocol", "wayland", "--create-user", "alex"),
                LinuxInstallActivity.setupArguments(plain, "plasma", "auto", "wayland", "cjk", "alex", "git"));
        final var options = new LinuxInstallCatalog.Distribution("debian", "13", "", List.of("apps", "none"),
                "apps", "keep", true);
        assertEquals(List.of("--gui", "none", "--fonts", "basic", "--package", "git", "--package", "htop"),
                LinuxInstallActivity.setupArguments(options, "none", "keep", "both", "basic", "", " git  htop "));
    }

    @Test public void preflightCanChangeDnsButResumeKeepsTheInstalledResolver() {
        var preflight = LinuxInstallOperation.Event.parse("@@shrootkit result failed stage=preflight status=1 retained=no resume=no");
        var packages = LinuxInstallOperation.Event.parse("@@shrootkit result failed stage=packages status=1 retained=yes resume=yes");
        var interrupted = LinuxInstallOperation.Event.parse("@@shrootkit result failed stage=image status=1 retained=unknown resume=no");
        var setup = List.of("--gui", "none", "--package", "git");
        var fresh = new LinuxInstallOperation.Request("test", "", setup, new LinuxInstallOperation.Image("alpine", "auto"));
        assertNull(fresh.retry(interrupted));
        assertNull(fresh.retry(null));
        assertNull(fresh.retry(LinuxInstallOperation.Event.parse("@@shrootkit result cancelled")));
        var existing = new LinuxInstallOperation.Request("test", "", setup, null);
        assertEquals(List.of("--name", "test", "--resume", "--gui", "none", "--package", "git"), existing.arguments());
        for (String policy : List.of("auto", "preserve", "192.0.2.1,2001:db8::1")) {
            var retry = fresh.retry(preflight).withDns(policy);
            assertEquals(List.of("--name", "test", "--distro", "alpine", "--dns", policy, "--gui", "none",
                    "--package", "git"), retry.arguments());
            assertEquals(existing, retry.retry(packages));
            assertEquals(existing, retry.retry(packages).retry(packages));
        }
        assertEquals("auto", fresh.image().dns());
    }

    @Test public void manualDnsAcceptsNumericAddressesOnly() {
        var policy = GuestDnsConfiguration.manualPolicy(" 192.0.2.1, 2001:db8::1 ,192.0.2.1 ");
        assertEquals(GuestDnsConfiguration.servers(List.of("192.0.2.1", "2001:db8::1")),
                GuestDnsConfiguration.servers(List.of(policy.split(","))));
        assertEquals(2, policy.split(",").length);
        for (String invalid : List.of("", "auto", "preserve", "example.org", "1.2.3", ":::", "256.1.1.1",
                "1.1.1.1,", "1.1.1.1,,::1", "1.1.1.1;echo", "::1,::2,::3,::4")) {
            assertThrows(invalid, IllegalArgumentException.class, () -> GuestDnsConfiguration.manualPolicy(invalid));
        }
    }

    /** Runs the generated wrapper against a stand-in installer that speaks the contract. */
    @Test public void commandSeparatesRecordsFromTheLogAndKeepsTheStatus() throws Exception {
        final Path directory = Files.createTempDirectory("linux-install-command");
        final Path installer = directory.resolve("shrootkit");
        Files.writeString(installer, String.join("\n",
                "for a in \"$@\"; do printf '[%s]' \"$a\" >&2; done; echo >&2",
                "printf 'downloading 10%%\\rdownloading 99%%\\n' >&2",
                "echo '@@shrootkit stage packages'",
                "echo '@@shrootkit result failed stage=packages status=23 retained=yes resume=yes'",
                "exit 23", ""));
        final String command = LinuxInstallOperation.command("sh", installer.toString(),
                List.of("--name", "it's me", "--package", "$(touch pwned)"));
        final Process process = new ProcessBuilder("sh", "-c", command).directory(directory.toFile())
                .redirectErrorStream(false).start();
        final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(23, process.waitFor());
        // The two streams interleave only at line boundaries.
        final List<String> lines = List.of(output.split("\n", -1));
        final String log = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(log, log.contains("[--events][--yes][--name][it's me][--package][$(touch pwned)]"));
        assertTrue(output, lines.contains("@@shrootkit stage packages"));
        assertTrue(output, lines.contains("@@shrootkit result failed stage=packages status=23 retained=yes resume=yes"));
        assertTrue(log, log.contains("downloading 10%\rdownloading 99%"));
        assertFalse("an argument was evaluated", Files.exists(directory.resolve("pwned")));
    }

    @Test public void downloadFailurePreservesTheExistingInstaller() throws Exception {
        final Path directory = Files.createTempDirectory("linux-install-download");
        final Path curl = directory.resolve("curl");
        Files.writeString(curl, "echo 'curl: (6) Could not resolve host' >&2; exit 6\n");
        curl.toFile().setExecutable(true);
        final Path installer = directory.resolve("shrootkit");
        Files.writeString(installer, "previous");
        final String command = LinuxInstallCatalog.downloadCommand(curl.toString(), installer.toString());
        final Process process = new ProcessBuilder("sh", "-c", command).directory(directory.toFile()).start();
        final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(6, process.waitFor());
        assertTrue(output, new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8)
                .contains("curl: (6) Could not resolve host"));
        assertEquals("previous", Files.readString(installer));
        try (var left = Files.list(directory)) {
            assertTrue(left.noneMatch(path -> path.getFileName().toString().contains(".download.")));
        }
    }
}
