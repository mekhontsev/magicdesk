package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayConfigServiceIdentityTest {
    @Test public void timingIndexBelongsToTheServiceReceivingTheCommand() throws Exception {
        String file = "soc/qualcomm/QualcommDisplayConfigBridge";
        RuntimeSourceFixture.verify("""
                static final int EXTERNAL_DISPLAY = 2, MAX_CONFIGS = 64,
                    TRANSACTION_IS_DISPLAY_CONNECTED = 1, TRANSACTION_GET_CONFIG_COUNT = 4,
                    TRANSACTION_GET_ACTIVE_CONFIG = 5, TRANSACTION_SET_ACTIVE_CONFIG = 6;
                static final String DESCRIPTOR = "display";
                static class RemoteException extends Exception {}
                record IBinder(int wantedIndex) {}
                static final IBinder original = new IBinder(1), replacement = new IBinder(0);
                static int lookups, writes;
                static IBinder getService() { return lookups++ == 0 ? original : replacement; }
                static int transactInt(IBinder service, int txn, int arg, String name) {
                    return switch (txn) { case 1 -> 1; case 4 -> 2; case 5 -> 0; default -> throw new AssertionError(); };
                }
                static Config readAttributes(IBinder s, int index) {
                    return new Config(index, 1920, 1080, index == s.wantedIndex() ? 60 : 30);
                }
                static class Parcel {
                    int value; static Parcel obtain() { return new Parcel(); }
                    void writeInt(int i) { value = i; }
                    void writeInterfaceToken(String name) {} void recycle() {} void readException() {}
                }
                static void transact(IBinder service, int txn, Parcel request, Parcel reply) throws RemoteException {
                    check(txn == TRANSACTION_SET_ACTIVE_CONFIG && service == original && request.value == 1,
                            "mode index sent to the wrong service");
                    writes++;
                }
                public static void verify() throws Exception {
                    applyDirect("1920x1080@60");
                    check(lookups == 1 && writes == 1, "timing resolved on a replacement service");
                }
                """ + RuntimeSourceFixture.topLevelMethods(file, "applyDirect", "queryDirect", "operationFailure",
                        "usefulMessage", "isTimingKey") + RuntimeSourceFixture.nestedClass(file, "Config")
                        + RuntimeSourceFixture.nestedClass(file, "Snapshot"));
    }
}
