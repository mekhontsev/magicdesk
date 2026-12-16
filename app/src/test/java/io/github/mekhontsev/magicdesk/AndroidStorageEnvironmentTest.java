package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class AndroidStorageEnvironmentTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private Path home() { return temp.getRoot().toPath(); }

    private Path option(Path store) throws Exception {
        Path file = home().resolve(GuestLaunchSettings.DIR + store + ".storage");
        Files.createDirectories(file.getParent());
        return file;
    }

    private List<String> launch(Path store, String storage, int expected) throws Exception {
        String shell = Files.isExecutable(Path.of("/system/bin/sh")) ? "/system/bin/sh" : "/bin/sh";
        var builder = new ProcessBuilder(shell, "-c", "md_store=$1; shift; " + GuestLaunchSettings.arguments()
                + FixtureCommand.PRINT_ARGUMENTS, "fixture", store.toString(), "--", "original")
                .redirectErrorStream(true);
        builder.environment().put("HOME", home().toString());
        builder.environment().remove(AndroidStorageEnvironment.ENV);
        if (storage != null) builder.environment().put(AndroidStorageEnvironment.ENV, storage);
        String output = FixtureCommand.output(builder, expected, 5000);
        return expected == 0 ? FixtureCommand.arguments(output) : output.lines().toList();
    }

    @Test public void optInIsPerStoreAndCoexistsWithPickerGrants() throws Exception {
        Path store = home().resolve("library name/instances/one");
        String storage = temp.newFolder("phone ' $(false)").toString();
        List<String> untouched = List.of("--", "original");
        assertEquals(untouched, launch(store, storage, 0));
        Path setting = option(store);
        Files.writeString(setting, "READ_ONLY\n");
        assertEquals(List.of("--bind-ro-create", storage, "/sdcard", "--", "original"),
                launch(store, storage, 0));
        assertEquals(untouched, launch(store.resolveSibling("two"), storage, 0));
        Files.writeString(setting, "READ_WRITE\n");
        Path folders = home().resolve(GuestLaunchSettings.DIR + store + ".folders");
        Files.writeString(folders, "--bind-fuse-ro\n@peer\n/mnt/android/Work\nend\n");
        assertEquals(List.of("--bind-create", storage, "/sdcard", "--bind-fuse-ro", "@peer",
                "/mnt/android/Work", "--", "original"), launch(store, storage, 0));
        Files.delete(setting);
        assertEquals(List.of("--bind-fuse-ro", "@peer", "/mnt/android/Work", "--", "original"),
                launch(store, storage, 0));
    }

    @Test public void noMountWithoutBothAccessAndAValidChoice() throws Exception {
        Path store = home().resolve("instances/example");
        Path setting = option(store);
        Files.writeString(setting, "READ_WRITE\n");
        for (String storage : new String[]{null, "", home().resolve("missing").toString()})
            assertEquals(List.of("--", "original"), launch(store, storage, 0));
        Files.writeString(setting, "unrecognized\n");
        assertEquals(List.of("Invalid phone storage setting"), launch(store, home().toString(), 1));
        Files.writeString(setting, "READ_WRITE");
        assertTrue(launch(store, home().toString(), 1).isEmpty());
    }

    @Test public void inheritedStorageDoesNotAuthorizeUserExecution() {
        var environment = new HashMap<>(Map.of(AndroidStorageEnvironment.ENV, "/inherited"));
        AndroidStorageEnvironment.apply(environment, 10_046);
        assertFalse(environment.containsKey(AndroidStorageEnvironment.ENV));
        assertFalse(AndroidStorageEnvironment.accessible(10_046));
        assertTrue(AndroidStorageEnvironment.accessible(ShellAccess.SHELL_UID));
        assertTrue(AndroidStorageEnvironment.accessible(ShellAccess.ROOT_UID));
    }
}
