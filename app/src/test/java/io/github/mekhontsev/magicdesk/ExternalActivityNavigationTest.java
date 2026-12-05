package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ExternalActivityNavigationTest {
    @Test public void dispatchesOnceAndReportsOnlyExpectedExternalFailures() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK = 16;
                    int flags;
                    Intent() {}
                    Intent(Intent other) { flags = other.flags; }
                    int getFlags() { return flags; }
                    Intent addFlags(int next) { flags |= next; return this; }
                }
                static class ActivityNotFoundException extends RuntimeException {}
                static class Context {
                    Intent sent;
                    RuntimeException failure;
                    int calls;
                    void startActivity(Intent intent) { sent = intent; calls++; if (failure != null) throw failure; }
                    String getString(int id) { return "resource:" + id; }
                }
                static class Activity extends Context {}
                static class R { static class string { static int file_manager_no_handler = 7; } }
                static class Toast {
                    static final int LENGTH_LONG = 1;
                    static String shown;
                    final String text;
                    Toast(String text) { this.text = text; }
                    static Toast makeText(Context c, String text, int duration) { return new Toast(text); }
                    static Toast makeText(Context c, int res, int duration) { return new Toast(c.getString(res)); }
                    void show() { shown = text; }
                }
                public static void verify() {
                    Intent original = new Intent().addFlags(2);
                    Context app = new Context();
                    check(open(app, original) && app.sent.flags == 18 && original.flags == 2, "app context or original flags");
                    Activity activity = new Activity();
                    check(open(activity, original) && activity.sent == original && Toast.shown == null, "Activity task changed");
                    activity.failure = new ActivityNotFoundException();
                    check(!open(activity, original, 9) && "resource:9".equals(Toast.shown), "missing handler");
                    activity.failure = new SecurityException("denied by policy");
                    check(!open(activity, original) && "denied by policy".equals(Toast.shown), "denial");
                    activity.failure = new SecurityException();
                    check(!open(activity, original) && "resource:7".equals(Toast.shown), "empty denial");
                    activity.failure = new IllegalStateException("caller bug");
                    try { open(activity, original); throw new AssertionError("masked unrelated exception"); }
                    catch (IllegalStateException error) { check(error == activity.failure, "wrong exception"); }
                    check(app.calls == 1 && activity.calls == 5, "unexpected dispatch count");
                }
                """ + RuntimeSourceFixture.methods("ExternalActivityNavigation", "open"));
    }
}
