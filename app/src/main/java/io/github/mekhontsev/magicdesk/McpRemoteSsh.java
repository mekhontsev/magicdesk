package io.github.mekhontsev.magicdesk;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A private SSH home, never a console identity, shell command or ambient agent. */
final class McpRemoteSsh {
    private final Path binary;
    private final Path home;
    private final Path key;

    McpRemoteSsh(Path binary, Path home) {
        this.binary = binary;
        this.home = home;
        this.key = home.resolve("phone");
    }

    private ProcessBuilder command(String... args) {
        var argv = new ArrayList<String>();
        argv.add(binary.toString());
        argv.addAll(List.of(args));
        var builder = new ProcessBuilder(argv).directory(home.toFile());
        builder.environment().clear();
        builder.environment().put("HOME", home.toString());
        builder.redirectInput(new File("/dev/null"));
        builder.redirectError(new File("/dev/null"));
        return builder;
    }

    String publicKey() throws IOException, InterruptedException {
        synchronized (McpRemoteSsh.class) {
            Files.createDirectories(home);
            var generate = !Files.exists(key);
            var builder = generate ? command("dropbearkey", "-t", "ed25519", "-f", key.toString())
                    : command("dropbearkey", "-y", "-f", key.toString());
            var process = builder.start();
            try (var output = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.US_ASCII))) {
                String line, result = null;
                while ((line = output.readLine()) != null) {
                    if (line.startsWith("ssh-ed25519 ")) result = line.split(" ", 3)[1];
                }
                if (process.waitFor() != 0 || result == null) throw new IOException("SSH key unavailable");
                return "ssh-ed25519 " + result;
            } finally { if (process.isAlive()) process.destroyForcibly(); }
        }
    }

    ProcessBuilder forward(McpRemotePair pair, int localPort, int owner) throws IOException {
        if (!Files.isRegularFile(key)) throw new IOException("Missing SSH identity");
        var hosts = home.resolve(".ssh/known_hosts");
        Files.createDirectories(hosts.getParent());
        Files.write(hosts, (pair.host + " " + pair.hostKey + "\n").getBytes(StandardCharsets.US_ASCII));
        var builder = command("ssh", "-N", "-T", "-K", "45", "-o", "BatchMode=yes",
                "-o", "StrictHostKeyChecking=yes", "-o", "ExitOnForwardFailure=yes",
                "-o", "PasswordAuthentication=no", "-i", key.toString(),
                "-R", "127.0.0.1:" + pair.forward + ":127.0.0.1:" + localPort,
                "-p", Integer.toString(pair.port), "-l", pair.user, pair.host);
        builder.environment().put("MAGICDESK_SSH_PARENT", Integer.toString(owner));
        return builder;
    }
}
