package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class NubiaCaptionProviderTest {
    @Test public void privilegedReaderUsesTheMatchingTransportAndRejectsMissingResults() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Bundle extends HashMap<String,Object> {
                void putBoolean(String key,boolean value) { put(key,value); }
            }
            interface PlatformProjectionDriver {
            """ + RuntimeSourceFixture.nestedClass("PlatformProjectionDriver", "Transport")
                + RuntimeSourceFixture.nestedClass("PlatformProjectionDriver", "Provider") + "}\n"
                + RuntimeSourceFixture.nestedClass("platform/nubia/NubiaProjectionPrivacy", "NubiaProjectionPrivacy") + """
            public static void verify() throws Exception {
                PlatformProjectionDriver.Provider provider = (authority,method,argument,request) -> {
                    check(authority.equals("cn.nubia.touping.TouPingProvider") && method.equals("MagicDesk"), "wrong provider");
                    boolean wired = argument.equals("CALL_5");
                    check(wired || argument.equals("CALL_4"), "unexpected provider argument");
                    check(request.equals(Map.of(wired ? "BURYINGPOINT_WIRE_CALL5" : "BURYINGPOINT_WIRELESS_CALL4", true)),
                            "wrong request");
                    Bundle reply = new Bundle();
                    reply.put(wired ? "CALL_5_KEY3" : "CALL_4_KEY12", wired ? "on" : "turn_off");
                    return reply;
                };
                var wired = NubiaProjectionPrivacy.forTransport(PlatformProjectionDriver.Transport.WIRED);
                var wireless = NubiaProjectionPrivacy.forTransport(PlatformProjectionDriver.Transport.WIRELESS);
                check(wired.read(provider) && !wireless.read(provider), "mixed up privacy preferences");
                try { wired.read((a,m,k,r) -> new Bundle()); throw new AssertionError("missing key treated as off"); }
                catch (IOException expected) {}
                try { wireless.read((a,m,k,r) -> null); throw new AssertionError("null treated as off"); }
                catch (IOException expected) {}
                try { NubiaProjectionPrivacy.forTransport(PlatformProjectionDriver.Transport.NONE); throw new AssertionError(); }
                catch (IllegalArgumentException expected) {}
            }
            """);
    }

    @Test public void onlyShellReadsAndWritesAndInterruptedCleanupRetainsOwnership() throws Exception {
        RuntimeSourceFixture.verify("""
            enum Transport { NONE, WIRED, WIRELESS }
            static final Map<Transport,String> lastAction = new EnumMap<>(Transport.class);
            static final String TAG="test", PREFS="test", RESTORE_PREFIX="restore_";
            static class Log { static void w(String tag,String s,Throwable... errors) {} }
            static class CompatibilityDiagnostics { static void record(String code,String summary,String detail) {} }
            static class MagicDeskApplication { static Context applicationContext() { return new Context(); } }
            static SharedPreferences journal = new SharedPreferences();
            static class Context {
                static final int MODE_PRIVATE = 0;
                SharedPreferences getSharedPreferences(String name, int mode) { return journal; }
            }
            static class SharedPreferences {
                Map<String,Integer> saved = new HashMap<>();
                boolean writable = true;
                boolean contains(String key) { return saved.containsKey(key); }
                int getInt(String key,int fallback) { return saved.getOrDefault(key,fallback); }
                SharedPreferences edit() { return this; }
                SharedPreferences putInt(String key, int value) { saved.put(key,value); return this; }
                SharedPreferences remove(String key) { saved.remove(key); return this; }
                boolean commit() { return writable; }
                void apply() {}
            }
            static class ShellAccess {
                static Map<Transport,Boolean> values = new HashMap<>(), applied = new HashMap<>();
                static boolean disconnected;
                static boolean readProjectionPrivacy(Transport t) throws IOException {
                    if (disconnected || !values.containsKey(t)) throw new IOException("provider unavailable");
                    return values.get(t);
                }
                static void setProjectionFilter(Transport t,boolean privacy) throws IOException {
                    check(journal.contains("restore_" + t), "unowned write");
                    if (disconnected) throw new IOException("service disconnected");
                    applied.put(t,privacy);
                }
            }
            """ + RuntimeSourceFixture.methods("platform/nubia/NubiaCaptionVisibilityManager",
                    "setTransports", "restoreReleased", "reconcile", "acquire", "restore", "restoreValue", "recordFailure") + """
            public static void verify() {
                Transport wired=Transport.WIRED, wireless=Transport.WIRELESS;
                ShellAccess.values.put(wired,true);
                journal.writable=false;
                check(!setTransports(Set.of(wired)), "accepted failed journal write");
                check(!setTransports(Set.of(wired)) && ShellAccess.applied.isEmpty(), "unrecorded override after retry");
                journal.writable=true;
                check(!setTransports(Set.of(wired,wireless)), "missing wireless setting reported success");
                check(ShellAccess.applied.equals(Map.of(wired,false)), "unknown value changed filter");
                check(journal.saved.equals(Map.of("restore_WIRED",1)), "lost readable wired preference");
                ShellAccess.values.put(wireless,false);
                check(setTransports(Set.of(wired,wireless)), "reacquisition failed");
                check(lastAction.get(wireless).equals("provider=false; requested=false"), "missing request detail");
                ShellAccess.values.put(wired,false);
                restoreReleased(Set.of(wireless));
                check(ShellAccess.applied.equals(Map.of(wired,true,wireless,false)), "did not use journal alone");
                check(journal.saved.equals(Map.of("restore_WIRELESS",0)), "released active transport");
                ShellAccess.values.put(wired,true);
                check(setTransports(Set.of(wired,wireless)), "reacquisition after partial release failed");
                ShellAccess.disconnected=true;
                check(!setTransports(Set.of()) && journal.saved.size()==2, "lost pending recovery");
                ShellAccess.disconnected=false;
                ShellAccess.values.clear();
                ShellAccess.values.put(wireless,true);
                check(setTransports(Set.of()), "recovery failed");
                check(ShellAccess.applied.equals(Map.of(wired,true,wireless,true)), "ignored saved or newer preference");
                check(journal.saved.isEmpty(), "restored ownership retained");
            }
            """);
    }
}
