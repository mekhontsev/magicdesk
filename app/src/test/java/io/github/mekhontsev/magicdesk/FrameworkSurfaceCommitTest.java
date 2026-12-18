package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import org.junit.Test;

public final class FrameworkSurfaceCommitTest {
    static String source() throws IOException {
        return "static class EventDrivenWaits { enum Reason { WINDOW_TRANSITION_COMMIT }"
                + " static void noteFrameworkWait(Reason reason) {} }"
                + "static class Build { static class VERSION { static int SDK_INT = 35; } }"
                + "static class FrameworkSurfaceCommit {"
                + RuntimeSourceFixture.methods("FrameworkSurfaceCommit", "apply") + "}";
    }

    @Test public void missingCompositorReceiptIsNotSuccessOrASecondSubmission() throws Exception {
        RuntimeSourceFixture.verify("""
                static int submissions;
                static class SurfaceControl {
                    static class Transaction {
                        void addTransactionCommittedListener(Executor executor, Runnable callback) {}
                        void apply() { submissions++; }
                    }
                }
                public static void verify() {
                    Build.VERSION.SDK_INT = 30;
                    try {
                        FrameworkSurfaceCommit.apply(new SurfaceControl.Transaction(), "ordering");
                        throw new AssertionError("submitted without receipt support");
                    } catch (UnsupportedOperationException expected) { }
                    check(submissions == 0, "unsupported transaction changed the display");
                    Build.VERSION.SDK_INT = 35;
                    try {
                        FrameworkSurfaceCommit.apply(new SurfaceControl.Transaction(), "ordering");
                        throw new AssertionError("missing acknowledgement accepted");
                    } catch (IllegalStateException expected) {
                        check(expected.getMessage().equals("ordering commit timed out"), "wrong cause");
                    }
                    check(submissions == 1, "timeout resubmitted the operation");
                }
                """ + source());
    }
}
