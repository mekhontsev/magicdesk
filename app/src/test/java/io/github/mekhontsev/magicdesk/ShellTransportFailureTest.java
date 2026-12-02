package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellTransportFailureTest {
    @Test public void oversizedRequestsDoNotTearDownAHealthyService() throws Exception {
        RuntimeSourceFixture.verify("""
                static class RemoteException extends Exception {}
                static class android { static class os {
                    static class TransactionTooLargeException extends RemoteException {}
                    static class DeadObjectException extends RemoteException {}
                } }
                """ + RuntimeSourceFixture.methods("ShellAccess", "isServiceTransportFailure") + """
                public static void verify() {
                    check(!isServiceTransportFailure(new android.os.TransactionTooLargeException()), "large parcel killed service");
                    check(isServiceTransportFailure(new android.os.DeadObjectException()), "dead service retained");
                    check(isServiceTransportFailure(new RemoteException()), "transport failure ignored");
                    check(!isServiceTransportFailure(new IllegalStateException()), "local error treated as transport");
                }
                """);
    }
}
