package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LinuxInstallWizardTest {
    @Test public void bundledRecipeListingParsesWithEveryDefaultAvailable() throws Exception {
        java.nio.file.Path script = java.nio.file.Path.of("..", "scripts", "install_linux.sh");
        final Process process = new ProcessBuilder("sh", script.toString(), "--list-json").start();
        final String json = new String(process.getInputStream().readAllBytes());
        org.junit.Assert.assertEquals(0, process.waitFor());
        final var catalog = LinuxInstallCatalog.parse(json);
        org.junit.Assert.assertNotNull(catalog.find("debian"));
        org.junit.Assert.assertNotNull(catalog.find("steamos"));
        org.junit.Assert.assertEquals("apps", catalog.find("debian").gui().get(0));
        org.junit.Assert.assertTrue(catalog.find("fedora").gui().contains("gnome"));
        org.junit.Assert.assertFalse(catalog.find("ubuntu").gui().contains("plasma"));
        org.junit.Assert.assertFalse(catalog.find("steamos").options());
        org.junit.Assert.assertTrue(catalog.stages().contains("packages"));
    }

    @Test public void wizardValidationMatchesTheInstaller() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("LinuxInstallCatalog",
                "validName", "validUser", "validPackages") + """
                public static void verify() {
                    check(validName("debian") && validName("work-2.x_y"), "valid name rejected");
                    for (String name : new String[]{null, "", "-x", ".x", "a b", "a/b", "x".repeat(65)}) {
                        check(!validName(name), "invalid name accepted: " + name);
                    }
                    check(validUser("") && validUser("alex") && validUser("_svc-1"), "valid user rejected");
                    check(!validUser("root") && !validUser("Alex") && !validUser("1x"), "invalid user accepted");
                    check(validPackages("") && validPackages("git htop") && validPackages("g++  libc6-dev"), "packages rejected");
                    check(!validPackages("--yes") && !validPackages("git;rm") && !validPackages("$(id)"), "unsafe packages accepted");
                }
                """);
    }

    @Test public void progressRecordsAreRecognisedOnlyInTheirExactForm() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.nestedClass("LinuxInstallOperation", "Event") + """
                public static void verify() {
                    check(Event.parse("@@magicdesk stage packages").stage().equals("packages"), "stage lost");
                    check(Event.parse("@@magicdesk result ok name=a distro=b gui=c").ok(), "success lost");
                    Event failed = Event.parse("@@magicdesk result failed stage=build exit=23 retained=yes");
                    check(!failed.ok() && failed.failedStage().equals("build") && failed.retained(), "failure lost");
                    check(!Event.parse("@@magicdesk result failed stage=image exit=1 retained=no").retained(), "retained");
                    check(Event.parse("installing @@magicdesk stage x") == null, "embedded record parsed");
                    check(Event.parse("@@magicdesk stage Bad;Stage") == null, "malformed stage parsed");
                }
                """);
    }

    @Test public void cjkLanguagesDefaultToCjkFonts() {
        org.junit.Assert.assertEquals("cjk", LinuxInstallActivity.defaultFonts("basic", java.util.Locale.SIMPLIFIED_CHINESE));
        org.junit.Assert.assertEquals("cjk", LinuxInstallActivity.defaultFonts("basic", java.util.Locale.JAPAN));
        org.junit.Assert.assertEquals("cjk", LinuxInstallActivity.defaultFonts("basic", java.util.Locale.KOREA));
        org.junit.Assert.assertEquals("basic", LinuxInstallActivity.defaultFonts("basic", java.util.Locale.GERMANY));
        // SteamOS keeps its supplied fonts regardless of language.
        org.junit.Assert.assertEquals("keep", LinuxInstallActivity.defaultFonts("keep", java.util.Locale.CHINA));
    }

    @Test public void downloadLinesBecomeBoundedProgress() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("LinuxInstallOperation", "downloadProgress") + """
                public static void verify() {
                    long[] value = downloadProgress("Downloaded 827392 / 35092106 bytes");
                    check(value[0] == 827392 && value[1] == 35092106, "progress lost");
                    check(downloadProgress("Downloaded 5 / 0 bytes") == null, "zero total accepted");
                    check(downloadProgress("Downloaded 9 / 5 bytes") == null, "overflowing progress accepted");
                    check(downloadProgress("Saved 5 bytes") == null, "other line parsed");
                }
                """);
    }

    @Test public void commandRunsTheApkRecipeWithQuotedArguments() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("LinuxInstallOperation", "command")
                + "static class ShellCommandLine {" + RuntimeSourceFixture.methods("ShellCommandLine", "quote") + "}\n"
                + "static class CommandShellEnvironment { static final String APK_ENV = \"MAGICDESK_COMMAND_APK\"; }\n"
                + "static class LinuxInstallCatalog { static final String ASSET = \"linux/install_linux.sh\"; }\n" + """
                public static void verify() throws Exception {
                    Path directory = Files.createTempDirectory("linux-install-command");
                    Path apk = directory.resolve("app.apk");
                    try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(apk))) {
                        zip.putNextEntry(new java.util.zip.ZipEntry("assets/linux/install_linux.sh"));
                        zip.write("for a in \\"$@\\"; do printf '[%s]' \\"$a\\"; done\\n".getBytes());
                    }
                    ProcessBuilder builder = new ProcessBuilder("sh", "-c",
                            command(List.of("--name", "it's me", "--package", "$(touch pwned)")));
                    builder.environment().put("MAGICDESK_COMMAND_APK", apk.toString());
                    builder.environment().put("TMPDIR", directory.toString());
                    builder.directory(directory.toFile());
                    Process process = builder.start();
                    String output = new String(process.getInputStream().readAllBytes()).trim();
                    check(process.waitFor() == 0, "command failed");
                    check(output.equals("[--yes][--events][--name][it's me][--package][$(touch pwned)]"), output);
                    check(!Files.exists(directory.resolve("pwned")), "argument was evaluated");
                    try (var left = Files.list(directory)) {
                        check(left.noneMatch(path -> path.getFileName().toString().startsWith("magicdesk-install")),
                                "extracted recipe left behind");
                    }
                }
                """);
    }
}
