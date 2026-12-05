package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import org.junit.Test;

public final class FrameworkSurfaceCommitTest {
    static String source() throws IOException {
        return "static class EventDrivenWaits { enum Reason { WINDOW_TRANSITION_COMMIT }"
                + " static void noteFrameworkWait(Reason reason) {} }"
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
