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
import java.util.Locale;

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
        assertEquals("apps", debian.gui().get(0));
        assertTrue(debian.gui().contains(debian.defaultGui()));
        assertTrue(debian.packageOptions());
        assertFalse(debian.description().isEmpty());
        assertNotNull(catalog.find("steamos"));
        for (var distribution : catalog.distributions()) {
            assertTrue(distribution.id(), distribution.gui().contains(distribution.defaultGui()));
        }
    }

    @Test public void listingRejectsOtherFormatsAndSkipsUnknownProfiles() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> LinuxInstallCatalog.parse(
                "{\"format\":2,\"distributions\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> LinuxInstallCatalog.parse(
                "{\"format\":1,\"distributions\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> LinuxInstallCatalog.parse(
                "{\"format\":1,\"distributions\":[{\"id\":\"../x\",\"version\":\"1\",\"gui\":[\"apps\"],"
                        + "\"defaultGui\":\"apps\",\"defaultGpu\":\"keep\",\"supportsPackageOptions\":true}]}"));
        final var catalog = LinuxInstallCatalog.parse("{\"format\":1,\"distributions\":["
                + "{\"id\":\"a\",\"version\":\"1\",\"gui\":[\"future\",\"none\",\"apps\"],\"defaultGui\":\"apps\","
                + "\"defaultGpu\":\"keep\",\"supportsPackageOptions\":false},"
                + "{\"id\":\"b\",\"version\":\"1\",\"gui\":[\"future\"],\"defaultGui\":\"future\","
                + "\"defaultGpu\":\"keep\",\"supportsPackageOptions\":true}]}");
        assertEquals(List.of("apps", "none"), catalog.find("a").gui());
        assertFalse(catalog.find("a").packageOptions());
        assertNull("a distribution whose default this version cannot offer", catalog.find("b"));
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

    @Test public void cjkLanguagesDefaultToCjkFonts() {
        assertEquals("cjk", LinuxInstallCatalog.defaultFonts(Locale.SIMPLIFIED_CHINESE));
        assertEquals("cjk", LinuxInstallCatalog.defaultFonts(Locale.JAPAN));
        assertEquals("cjk", LinuxInstallCatalog.defaultFonts(Locale.KOREA));
        assertEquals("basic", LinuxInstallCatalog.defaultFonts(Locale.GERMANY));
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
        assertEquals(List.of("--distro", "steamos", "--name", "deck", "--gui", "plasma", "--gpu", "auto",
                        "--protocol", "wayland", "--create-user", "alex"),
                LinuxInstallActivity.arguments(plain, false, "deck", "plasma", "auto", "wayland", "cjk",
                        "alex", "git"));
        final var options = new LinuxInstallCatalog.Distribution("debian", "13", "", List.of("apps", "none"),
                "apps", "keep", true);
        assertEquals(List.of("--name", "work", "--resume", "--gui", "none", "--fonts", "basic",
                        "--package", "git", "--package", "htop"),
                LinuxInstallActivity.arguments(options, true, "work", "none", "keep", "both", "basic", "",
                        " git  htop "));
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
        final String command = LinuxInstallOperation.command("/nonexistent/curl", "sh", installer.toString(),
                List.of("--name", "it's me", "--package", "$(touch pwned)"));
        final Process process = new ProcessBuilder("sh", "-c", command).directory(directory.toFile())
                .redirectErrorStream(false).start();
        final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(23, process.waitFor());
        // The two streams interleave only at line boundaries.
        final List<String> lines = List.of(output.split("\n", -1));
        assertTrue(output, lines.contains("|[--events][--yes][--name][it's me][--package][$(touch pwned)]"));
        assertTrue(output, lines.contains("@@shrootkit stage packages"));
        assertTrue(output, lines.contains("@@shrootkit result failed stage=packages status=23 retained=yes resume=yes"));
        assertTrue(output, lines.contains("|downloading 10%\rdownloading 99%"));
        assertFalse("an argument was evaluated", Files.exists(directory.resolve("pwned")));
    }

    @Test public void missingInstallerIsDownloadedAgainAndADownloadFailureStops() throws Exception {
        final Path directory = Files.createTempDirectory("linux-install-download");
        final Path curl = directory.resolve("curl");
        Files.writeString(curl, "echo 'curl: (6) Could not resolve host' >&2; exit 6\n");
        curl.toFile().setExecutable(true);
        final Path installer = directory.resolve("shrootkit");
        final String command = LinuxInstallOperation.command(curl.toString(), "sh", installer.toString(), List.of());
        final Process process = new ProcessBuilder("sh", "-c", command).directory(directory.toFile()).start();
        final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(6, process.waitFor());
        assertTrue(output, List.of(output.split("\n")).contains("|curl: (6) Could not resolve host"));
        assertFalse("a partial download was kept", Files.exists(installer));
        try (var left = Files.list(directory)) {
            assertTrue(left.noneMatch(path -> path.getFileName().toString().contains(".download.")));
        }
    }
}
