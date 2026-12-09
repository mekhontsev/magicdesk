package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** The production lease methods run against in-memory secure settings and journal. */
public final class DesktopShortcutFilterLeaseTest {
    private static final String OURS = "app/io.github.mekhontsev.magicdesk.DesktopShortcutService";
    private static final String OTHER = "other/.Reader";

    @Test public void anUnretainedSessionRestoresTheOriginalSettings() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.settings.put("enabled_accessibility_services", "%s");
                    f.settings.put("accessibility_enabled", "0");
                    f.acquire(false);
                    check(f.settings.get("enabled_accessibility_services").equals("%s:%s"), "filter not added");
                    check("1".equals(f.settings.get("accessibility_enabled")), "accessibility not enabled");
                    f.release();
                    check(f.settings.get("enabled_accessibility_services").equals("%s"), "other service lost");
                    check(f.journal == null, "journal kept");
                }
                """.formatted(OTHER, OTHER, OURS, OTHER));
    }

    @Test public void aRetainedFilterIsEnabledOnceAndRestoredWhenRetentionEnds() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.acquire(true);
                    f.release();
                    check("%s".equals(f.settings.get("enabled_accessibility_services")), "retained filter removed");
                    final int writes = f.serviceWrites;
                    f.acquire(true);
                    f.release();
                    check(f.serviceWrites == writes, "retained filter was enabled again");
                    // The next session carries the original settings, not the retained ones.
                    f.acquire(false);
                    f.release();
                    check("".equals(f.settings.get("enabled_accessibility_services")), "filter not restored");
                    check(!f.settings.containsKey("accessibility_enabled"), "previous enablement not restored");
                    check(f.journal == null, "journal kept");
                }
                """.formatted(OURS));
    }

    @Test public void endingRetentionRestoresAtOnceOnlyWithoutASession() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.acquire(true);
                    f.release();
                    f.setRetained(false, true);
                    check("%s".equals(f.settings.get("enabled_accessibility_services")), "active session lost filter");
                    f.release();
                    check("".equals(f.settings.get("enabled_accessibility_services")), "session end kept filter");
                    f.acquire(true);
                    f.release();
                    f.setRetained(false, false);
                    check("".equals(f.settings.get("enabled_accessibility_services")), "idle filter kept");
                    f.setRetained(true, false);
                    check(f.journal == null, "retention without a filter created ownership");
                }
                """.formatted(OURS));
    }

    @Test public void aFilterTheUserEnabledIsNeverRemoved() throws Exception {
        RuntimeSourceFixture.verify(fixture() + """
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.settings.put("enabled_accessibility_services", "%s");
                    f.settings.put("accessibility_enabled", "1");
                    f.acquire(true);
                    f.setRetained(false, false);
                    check("%s".equals(f.settings.get("enabled_accessibility_services")), "user filter removed");
                    check("1".equals(f.settings.get("accessibility_enabled")), "user enablement changed");
                }
                """.formatted(OURS, OURS));
    }

    private static String fixture() throws Exception {
        return """
                static class ComponentName {
                    final String value;
                    ComponentName(String value) { this.value = value; }
                    String flattenToString() { return value; }
                    static ComponentName unflattenFromString(String value) {
                        return value.contains("/") ? new ComponentName(value) : null;
                    }
                }
                static class Settings { static class Secure {
                    static final String ACCESSIBILITY_ENABLED = "accessibility_enabled";
                    static final String ENABLED_ACCESSIBILITY_SERVICES = "enabled_accessibility_services";
                } }
                static class JSONException extends Exception { }
                static class JSONObject {
                    static final Object NULL = new Object();
                    final Map<String, Object> values = new HashMap<>();
                    JSONObject put(String key, Object value) throws JSONException { values.put(key, value); return this; }
                    boolean getBoolean(String key) throws JSONException { return (Boolean) values.get(key); }
                    boolean optBoolean(String key) { return Boolean.TRUE.equals(values.get(key)); }
                    boolean isNull(String key) { return values.get(key) == null || values.get(key) == NULL; }
                    String getString(String key) throws JSONException { return (String) values.get(key); }
                    JSONObject copy() { JSONObject copy = new JSONObject(); copy.values.putAll(values); return copy; }
                }
                static final ComponentName COMPONENT = new ComponentName("%s");
                final Map<String, String> settings = new HashMap<>();
                JSONObject journal;
                int serviceWrites;
                String get(String key) { return settings.get(key); }
                void put(String key, String value) {
                    if (key.equals(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)) serviceWrites++;
                    if (value == null) settings.remove(key); else settings.put(key, value);
                }
                JSONObject readJournal() { return journal == null ? null : journal.copy(); }
                void writeJournal(JSONObject record) { journal = record.copy(); }
                class Journal { void delete() { journal = null; } }
                Journal journal() { return new Journal(); }
                """.formatted(OURS) + RuntimeSourceFixture.methods("DesktopShortcutFilterLease",
                        "acquire", "release", "setRetained", "restore", "readServices", "writeServices",
                        "nullable");
    }
}
