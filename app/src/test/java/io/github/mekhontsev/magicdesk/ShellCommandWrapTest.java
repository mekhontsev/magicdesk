package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellCommandWrapTest {
    @Test public void trailingBackslashCannotJoinTheStatusAssignment() throws Exception {
        RuntimeSourceFixture.verify("""
                final String mMarker = "M1";
                boolean mDirectoryChangePending;
                String mWorkingDirectory = "/";
                static class ShellCommandLine {""" + RuntimeSourceFixture.methods("ShellCommandLine", "quote") + """
                }
                """ + RuntimeSourceFixture.methods("ShellCommandSession", "wrap") + """
                public static void verify() throws Exception {
                    String script = new Fixture().wrap("echo a \\\\", false);
                    Process process = new ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start();
                    String output = new String(process.getInputStream().readAllBytes());
                    check(process.waitFor() == 0, output);
                    check(output.startsWith("a\\n"), "command output: " + output);
                    check(!output.contains("__magicdesk_status"), "status leaked into arguments: " + output);
                    check(output.contains("M10\\t"), "status not reported as 0: " + output);
                }
                """);
    }
}
