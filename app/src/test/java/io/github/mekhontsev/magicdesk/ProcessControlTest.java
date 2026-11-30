package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static io.github.mekhontsev.magicdesk.ProcessControl.Executor.*;
import org.junit.Test;

public class ProcessControlTest {
    @Test public void processTreesUseTheSelectedExecutorAndNeverSubstituteAnotherUid() {
        assertEquals(10123, TaskManagerApplications.processUid(DesktopExecBackend.APP, 10123, 2000, 10456));
        assertEquals(2000, TaskManagerApplications.processUid(DesktopExecBackend.SHELL, 10123, 2000, 10456));
        assertEquals(-1, TaskManagerApplications.processUid(DesktopExecBackend.TERMUX, 10123, 2000, -1));
        assertEquals(10456, TaskManagerApplications.processUid(DesktopExecBackend.TERMUX, 10123, 2000, 10456));
    }
    private static ProcessControl.Executor executor(int pid, int uid, long start, int service, int termux) {
        return ProcessControl.executor(new SystemProcessSnapshot(pid, uid, 1, start, 0, 0, "label", "S"),
                10123, 0, service, termux);
    }

    @Test public void signalsRequireAnExecutorWithAuthorityOverThePid() {
        assertEquals(NONE, executor(55, 10999, 7, 2000, 10456));
        assertEquals(SERVICE, executor(55, 2000, 7, 2000, -1));
        assertEquals(SERVICE, executor(55, 10999, 7, 0, -1));
        assertEquals(TERMUX, executor(55, 10456, 7, -1, 10456));
        assertEquals(NONE, executor(55, 2000, 7, -1, -1));
    }

    @Test public void neitherRootNorTermuxOverridesProtectedTargets() {
        for (int uid : new int[]{0, 1000, 10123, 1010456}) {
            assertEquals(NONE, executor(55, uid, 7, 0, uid));
        }
        assertEquals(NONE, executor(1, 10456, 7, 0, 10456));
        assertEquals(NONE, executor(55, 10456, 0, 0, 10456));
    }
}
