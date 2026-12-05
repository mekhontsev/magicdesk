package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

public final class FrameworkInputSnapshotSourceTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void acceptsTheWholeSnapshotUpToItsOwnLimitAndRejectsPartialEvidence() throws Exception {
        Path file = temporary.newFile().toPath();
        byte[] expected = new byte[1024 * 1024];
        expected[expected.length - 1] = 42;
        Files.write(file, expected);
        assertArrayEquals(expected, FrameworkInputSnapshotSource.collect(cat(file)).bytes);
        Files.write(file, new byte[]{1}, java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> FrameworkInputSnapshotSource.collect(cat(file)));
    }

    @Test public void failedCommandIsNotAnEmptyOrPartialSnapshot() {
        assertThrows(IOException.class, () -> FrameworkInputSnapshotSource.collect(
                cat(temporary.getRoot().toPath().resolve("absent"))));
    }

    private static Process cat(Path path) throws IOException {
        return new ProcessBuilder("cat", path.toString()).redirectErrorStream(true).start();
    }
}
