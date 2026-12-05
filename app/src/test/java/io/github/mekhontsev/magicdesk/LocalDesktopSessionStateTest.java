package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LocalDesktopSessionStateTest {
    @Test public void rejectedWriteDoesNotAdmitRecoveryOrLoseAnEarlierObligation() throws Exception {
        RuntimeSourceFixture.verify("""
                @interface SuppressLint { String value(); }
                static final String CLEANUP_PENDING = "pending", RECOVER_PHONE_TASKS = "recover";
                static class Context { final SharedPreferences store = new SharedPreferences(); }
                static SharedPreferences preferences(Context context) { return context.store; }
                static class SharedPreferences {
                    final Map<String,Boolean> values = new HashMap<>();
                    boolean writable;
                    boolean getBoolean(String k, boolean fallback) { return values.getOrDefault(k, fallback); }
                    Editor edit() { return new Editor(); }
                    class Editor {
                        final Map<String,Boolean> changes = new HashMap<>();
                        Editor putBoolean(String k, boolean v) { changes.put(k, v); return this; }
                        Editor remove(String k) { changes.put(k, null); return this; }
                        void apply() {
                            changes.forEach((k,v) -> { if (v == null) values.remove(k); else values.put(k,v); });
                        }
                        boolean commit() { apply(); return writable; }
                    }
                }
                static void reject(Context c, boolean recover) throws Exception {
                    c.store.writable = false;
                    try { markCleanupPending(c, recover); throw new AssertionError("accepted failed write"); }
                    catch (IOException expected) { }
                }
                public static void verify() throws Exception {
                    Context c = new Context();
                    reject(c, true);
                    check(!isCleanupPending(c) && !requiresTaskRecovery(c), "admitted unstarted session");
                    c.store.writable = true;
                    markCleanupPending(c, true);
                    reject(c, false);
                    check(isCleanupPending(c) && requiresTaskRecovery(c), "lost earlier recovery policy");
                    c.store.writable = true;
                    markCleanupPending(c, false);
                    check(isCleanupPending(c) && !requiresTaskRecovery(c), "failed to retry");
                    clearCleanupPending(c);
                    check(!isCleanupPending(c) && !requiresTaskRecovery(c), "failed to clear");
                }
                """ + RuntimeSourceFixture.methods("LocalDesktopSessionState", "markCleanupPending",
                        "isCleanupPending", "requiresTaskRecovery", "clearCleanupPending"));
    }
}
