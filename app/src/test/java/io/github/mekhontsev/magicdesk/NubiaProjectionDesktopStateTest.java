package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class NubiaProjectionDesktopStateTest {
    @Test public void ownsTheExternalSessionGroupAndRecoversWithoutDesktop() throws Exception {
        RuntimeSourceFixture.verify("""
                enum Transport { NONE, WIRED, WIRELESS }
                private Set<Transport> mTransports = Set.of();
                private Boolean mSessionEnabled;
                private boolean mExiting;
                private boolean mLastSuccess = true;
                private String mError = "";
                static final List<String> events = new ArrayList<>();
                static boolean configured = true, failRelease, failCaption;
                boolean isEnabled() { return configured; }
                static class NubiaProjectionPackageLease {
                    void release() throws IOException {
                        events.add("release");
                        if (failRelease) throw new IOException("unavailable");
                    }
                    void acquire() { events.add("acquire"); }
                }
                static NubiaProjectionPackageLease lease() { return new NubiaProjectionPackageLease(); }
                static class NubiaCaptionVisibilityManager {
                    static boolean setTransports(Set<Transport> targets) { events.add("captions"); return !failCaption; }
                    static void restoreReleased(Set<Transport> targets) { events.add("fallback:" + targets); }
                }
                static class CompatibilityDiagnostics { static void record(Object... args) {} }
                public static void verify() {
                    Fixture f = new Fixture();
                    var wired = Set.of(Transport.WIRED);
                    var both = Set.of(Transport.WIRED, Transport.WIRELESS);
                    check(f.setTransports(wired), "acquire failed");
                    check(events.equals(List.of("release", "captions", "acquire")), "provider ordering");
                    events.clear(); configured = false;
                    f.setTransports(wired); f.recover();
                    check(events.isEmpty(), "reconciliation/reconnect reset a live lease");
                    f.setTransports(both);
                    check(events.equals(List.of("release", "captions", "acquire")), "session option changed early");
                    events.clear(); f.setTransports(wired);
                    check(events.contains("acquire"), "last remaining transport lost protection");
                    events.clear(); f.setTransports(Set.of());
                    check(events.equals(List.of("release", "captions")), "final release ordering");
                    events.clear(); f.setTransports(wired);
                    check(events.equals(List.of("release", "captions")), "next-session opt out ignored");
                    failCaption = true; events.clear();
                    check(!f.setTransports(both), "caption failure reported success");
                    failCaption = false; events.clear(); f.recover();
                    check(events.equals(List.of("release", "captions")), "failed active session not retried");
                    failRelease = true; events.clear();
                    check(!f.setTransports(wired), "stuck package reported success");
                    check(events.equals(List.of("release", "fallback:[WIRED]")), "lost active transport");
                    events.clear();
                    check(!f.setTransports(Set.of()), "failure reported success");
                    check(events.equals(List.of("release", "fallback:[]")), "failed close skipped journal recovery");
                    failRelease = false; events.clear(); f.recover();
                    check(events.equals(List.of("release", "captions")), "failed close not recovered");
                    events.clear(); new Fixture().recover();
                    check(events.equals(List.of("release", "captions")), "startup acquired a new session");

                    configured = true;
                    for (boolean unavailable : List.of(false, true)) {
                        Fixture exiting = new Fixture();
                        check(exiting.setTransports(wired), "failed to start before exit");
                        events.clear(); failRelease = unavailable;
                        check(exiting.releaseForExit() == !unavailable, "wrong exit result");
                        check(events.equals(unavailable ? List.of("release", "fallback:[]") : List.of("release", "captions")),
                                "exit skipped a live transport or restored captions too early");
                        events.clear(); failRelease = false;
                        check(!exiting.setTransports(both) && events.isEmpty(), "late start acquired a lease");
                        if (unavailable) {
                            exiting.recover();
                            check(events.equals(List.of("release", "captions")), "exit blocked recovery");
                        }
                    }
                }
                """ + RuntimeSourceFixture.methods("platform/nubia/NubiaProjectionDesktopState",
                        "setTransports", "recover", "releaseForExit"));
    }
}
