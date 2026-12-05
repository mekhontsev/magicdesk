package io.github.mekhontsev.magicdesk;

import java.util.function.Function;

/** Records self-test steps and controls required-step aborts. */
final class DesktopSelfTestSteps {
    private DesktopSelfTestSteps() {
    }

    static void scenario(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final Scenario operation,
            final CheckedSupplier<String> cleanup) throws AbortSelfTest {
        DesktopSelfTestRunState.checkpoint();
        try {
            operation.run();
        } catch (AbortSelfTest failed) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    code + "-REMAINING", label + " dependent checks",
                    "not reached after " + failed.code);
        }
        // Only a verified local cleanup permits another scenario. Cancellation
        // and fail-fast go directly to the controller's unconditional finalizer.
        require(result, code + "-CLEANUP", label + " cleanup", cleanup);
    }

    static <T> T require(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final CheckedSupplier<T> operation) throws AbortSelfTest {
        return require(result, code, label, operation, null);
    }

    static <T> T require(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final CheckedSupplier<T> operation,
            final String successDetail) throws AbortSelfTest {
        return execute(result, code, label, operation,
                successDetail == null ? String::valueOf : value -> successDetail);
    }

    /** Optional steps return their value or null on recorded failure; Stop always propagates. */
    static <T> T check(final DesktopSelfTestResult result, final String code,
            final String label, final CheckedSupplier<T> operation) {
        return check(result, code, label, operation, String::valueOf);
    }

    static <T> T check(final DesktopSelfTestResult result, final String code,
            final String label, final CheckedSupplier<T> operation,
            final Function<T, String> describe) {
        try {
            return execute(result, code, label, operation, describe);
        } catch (AbortSelfTest recorded) {
            return null;
        }
    }

    private static <T> T execute(final DesktopSelfTestResult result, final String code,
            final String label, final CheckedSupplier<T> operation,
            final Function<T, String> describe) throws AbortSelfTest {
        DesktopSelfTestRunState.checkpoint();
        DesktopSelfTestHostObserver.stage(code);
        DesktopSelfTestRunState.stage(result.runId(), code, label);
        final T value;
        final String detail;
        try {
            value = operation.run();
            detail = describe.apply(value);
        } catch (DesktopSelfTestRunState.Cancelled | DesktopSelfTestResult.StopAfterFirstFailure
                | AbortSelfTest stop) {
            throw stop;
        } catch (Exception error) {
            DesktopSelfTestRunState.checkpoint();
            result.add(DesktopSelfTestResult.State.FAIL, code, label, usefulMessage(error));
            throw new AbortSelfTest(code);
        }
        DesktopSelfTestRunState.checkpoint();
        result.add(DesktopSelfTestResult.State.PASS, code, label, detail);
        return value;
    }

    static void failAndAbort(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final String detail) throws AbortSelfTest {
        result.add(DesktopSelfTestResult.State.FAIL, code, label, detail);
        throw new AbortSelfTest(code);
    }

    static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }

    interface CheckedSupplier<T> {
        T run() throws Exception;
    }

    interface Scenario {
        void run() throws AbortSelfTest;
    }

    static final class AbortSelfTest extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        AbortSelfTest() {
            this("required prerequisite");
        }

        AbortSelfTest(final String code) {
            super(code);
            this.code = code;
        }
    }
}
