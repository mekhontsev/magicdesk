package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class LinuxAddressRequestsTest {
    @Test public void webAndMailAddressesAreNormalized() {
        assertEquals("https://example.org/a?b=1#c", LinuxAddressRequests.normalize("https://example.org/a?b=1#c"));
        assertEquals("http://example.org:8080/", LinuxAddressRequests.normalize("HTTP://example.org:8080/"));
        assertEquals("https://example.org/%C3%A9", LinuxAddressRequests.normalize("https://example.org/é"));
        assertEquals("mailto:someone@example.org?subject=Hi",
                LinuxAddressRequests.normalize("MailTo:someone@example.org?subject=Hi"));
        assertEquals("https://[::1]/", LinuxAddressRequests.normalize("https://[::1]/"));
    }

    @Test public void otherDestinationsAreRejected() {
        for (String refused : new String[] {null, "", "file:///etc/passwd", "javascript:alert(1)",
                "intent://example.org#Intent;scheme=https;end", "content://media/1", "https:///path",
                "https://user@example.org/", "https://user:secret@example.org/", "https://exa mple.org/",
                "https://example.org/\n", "https://example.org/\u0085", "mailto:", "mailto://", "https:example.org",
                "//example.org/", "https://example.org/%", "https://" + "a".repeat(LinuxAddressRequests.MAX_LENGTH)}) {
            assertThrows(String.valueOf(refused), IllegalArgumentException.class,
                    () -> LinuxAddressRequests.normalize(refused));
        }
        String longest = "https://example.org/" + "a".repeat(LinuxAddressRequests.MAX_LENGTH - 20);
        assertEquals(longest, LinuxAddressRequests.normalize(longest));
        // The encoded form must remain within the helper's limit too.
        assertThrows(IllegalArgumentException.class, () -> LinuxAddressRequests.normalize(
                "https://example.org/" + "é".repeat(LinuxAddressRequests.MAX_LENGTH / 4)));
    }

    @Test public void burstsAreBoundedAndRefill() {
        var burst = new LinuxAddressRequests.Burst();
        for (int i = 0; i < LinuxAddressRequests.BURST; i++) assertTrue(burst.admit(1_000));
        assertFalse(burst.admit(1_000));
        assertTrue(burst.admit(1_000 + LinuxAddressRequests.REFILL_MILLIS));
        assertFalse(burst.admit(1_000 + LinuxAddressRequests.REFILL_MILLIS));
        assertFalse(burst.admit(1_000 + 2 * LinuxAddressRequests.REFILL_MILLIS - 1));
        // An earlier clock reading never adds requests.
        assertFalse(burst.admit(0));
        long later = 1_000 + LinuxAddressRequests.REFILL_MILLIS * 100;
        for (int i = 0; i < LinuxAddressRequests.BURST; i++) assertTrue(burst.admit(later));
        assertFalse(burst.admit(later));
    }

    @Test public void eachRequestReportsWhetherAndroidDispatchedIt() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final String TAG = "LinuxAddress";
                static final int MAX_LENGTH = 8192, BURST = 3;
                static final long REFILL_MILLIS = 2_000;
                interface Consumer<T> { void accept(T value); }
                static final class Log { static void w(String tag, String message) {} }
                static final class SystemClock { static long now = 10_000; static long elapsedRealtime() { return now; } }
                static final class Uri {
                    final String value; Uri(String value) { this.value = value; }
                    static Uri parse(String value) { return new Uri(value); }
                }
                static final class Intent {
                    static final String ACTION_VIEW = "view", CATEGORY_BROWSABLE = "browsable";
                    final String action; final Uri data; final List<String> categories = new ArrayList<>();
                    Intent(String action, Uri data) { this.action = action; this.data = data; }
                    Intent addCategory(String category) { categories.add(category); return this; }
                }
                static final class DesktopLaunchPresentation { static Object automatic() { return "automatic"; } }
                static final class AndroidIntegrationRequest {
                    static Intent activity(Intent intent, String name, Object presentation, boolean chooser,
                            String title, boolean result) {
                        check(name.equals("Session") && !chooser && !result, "activity request");
                        return intent;
                    }
                }
                static final class AndroidDesktopAction {
                    static Intent request(String id, String source, Intent request) {
                        check(id.equals("open-uri") && source.equals("linux"), "action source");
                        return request;
                    }
                }
                static final class DesktopAutomationResult {
                    final boolean success; final String message;
                    DesktopAutomationResult(boolean success, String message) { this.success = success; this.message = message; }
                }
                static final class AndroidDesktopActionDispatcher {
                    interface Callback { void onComplete(DesktopAutomationResult result); }
                    static final List<String> dispatched = new ArrayList<>();
                    static boolean succeed = true;
                    static void dispatch(Object context, Intent action, int display, Callback callback) {
                        check(action.action.equals(Intent.ACTION_VIEW)
                                && action.categories.equals(List.of(Intent.CATEGORY_BROWSABLE)), "view intent");
                        dispatched.add(display + " " + action.data.value);
                        callback.onComplete(new DesktopAutomationResult(succeed, succeed ? "" : "no handler"));
                    }
                }
                final Object context = new Object();
                final String sessionName = "Session";
                final Burst burst = new Burst();
                """ + RuntimeSourceFixture.nestedClass("LinuxAddressRequests", "Burst")
                + RuntimeSourceFixture.methods("LinuxAddressRequests", "open", "normalize")
                        .replace("URISyntaxException", "java.net.URISyntaxException")
                        .replace("URI uri", "java.net.URI uri").replace("new URI(", "new java.net.URI(") + """
                List<Boolean> request(String value, int display) {
                    List<Boolean> results = new ArrayList<>();
                    open(value, display, results::add);
                    return results;
                }
                public static void verify() {
                    var addresses = new Fixture();
                    var dispatched = AndroidDesktopActionDispatcher.dispatched;
                    check(addresses.request("file:///etc/passwd", 3).equals(List.of(false)), "rejected address");
                    check(addresses.request("https://example.org/", -1).equals(List.of(false)), "no visible host");
                    check(dispatched.isEmpty(), "declined before dispatch");
                    check(addresses.request("HTTPS://example.org/a", 3).equals(List.of(true)), "dispatched");
                    check(dispatched.equals(List.of("3 https://example.org/a")), "normalized display request");
                    AndroidDesktopActionDispatcher.succeed = false;
                    check(addresses.request("mailto:a@example.org", 4).equals(List.of(false)), "failed dispatch");
                    AndroidDesktopActionDispatcher.succeed = true;
                    check(addresses.request("https://example.org/b", 3).equals(List.of(true)), "last of burst");
                    check(addresses.request("https://example.org/c", 3).equals(List.of(false)), "rate limit");
                    check(dispatched.size() == 3, "rate limit before dispatch");
                    SystemClock.now += REFILL_MILLIS;
                    check(addresses.request("https://example.org/d", 3).equals(List.of(true)), "refilled");
                }
                """);
    }
}
