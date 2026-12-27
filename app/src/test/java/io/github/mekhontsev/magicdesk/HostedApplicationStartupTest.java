package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HostedApplicationStartupTest {
    @Test public void catalogAdmissionAndRedirectHaveNoPlaceholderActivity() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            enum GraphicalProtocol { X11, WAYLAND }
            static class HostedLaunchDiagnostics {
                boolean discarded;
                String failure;
                String localDetail() {
                    check(!discarded && failure == null, "command output was already released");
                    return "startup detail";
                }
                void failed(GraphicalProtocol protocol, String reason) {
                    check(!discarded && failure == null, "launch diagnostics arrived too late");
                    failure=protocol+":"+reason;
                }
                void discard() { discarded=true; }
            }
            record NativeWindow(long id, boolean mapped, String role) { }
            record Application(Session session, long window) { }
            enum RecentLaunchScope {
                INDEPENDENT;
                static RecentLaunchScope of(Object destination) { return INDEPENDENT; }
            }
            static class Session {
                boolean ready, stopped, failCleanup;
                int closed, released;
                Object id() { return this; }
                void unlisten(Runnable listener) { }
                void close() {
                    stopped=true; closed++;
                    if (failCleanup) throw new IllegalStateException("cleanup failed");
                }
                Session presentation() { return this; }
                void endLaunch() { released++; }
                long recordedWindow;
                Application redirect;
                String error="";
                HostedApplicationLifetime lifetime=new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
                HostedApplicationLifetime lifetime() { return lifetime; }
                GraphicalProtocol protocol=GraphicalProtocol.X11;
                List<NativeWindow> windows=List.of();
                Application redirect() { return redirect; }
                boolean ready() { return ready; }
                boolean stopped() { return stopped; }
                String error() { return error; }
                GraphicalProtocol protocol() { return protocol; }
                List<HostedLaunchWindows.Window> launchWindows() {
                    return windows.stream().map(w -> new HostedLaunchWindows.Window(w.id(), w.mapped(),
                            HostedLaunchWindows.Role.valueOf(w.role().toUpperCase(Locale.ROOT)))).toList();
                }
                void recordUse(long window, RecentLaunchScope scope) { recordedWindow=window; }
            }
            static class Graphics { boolean desktop; boolean desktop() { return desktop; } }
            static class Exec { Graphics graphics=new Graphics(); }
            static class Request { Exec exec=new Exec(); }
            static class Host {
                boolean unavailable;
                boolean isUnavailable() { return unavailable; }
                Host cancellation() { return null; }
                void setOnCancelListener(Runnable listener) { }
                void onFailure(Request request, Throwable error) { throw new AssertionError(error); }
            }
            record DesktopActivityLaunchResult(String error) {
                interface Completion { void onComplete(DesktopActivityLaunchResult result); }
                boolean succeeded() { return error.isEmpty(); }
                static DesktopActivityLaunchResult failed(String error) { return new DesktopActivityLaunchResult(error); }
                static DesktopActivityLaunchResult failed(String error, String detail) {
                    check(detail.equals("startup detail"), "local launch error lost");
                    return failed(error);
                }
                static DesktopActivityLaunchResult failed(Exception error) { return failed(error.getMessage()); }
            }
            static class GraphicalApplicationLaunch {
                static Application reopened;
                static String error="";
                static void reopen(Host host, Request request, Application application,
                        java.util.function.Consumer<DesktopActivityLaunchResult> done) {
                    reopened=application; done.accept(new DesktopActivityLaunchResult(error));
                }
            }
            static class Startup {
                static class Clock {
                    Runnable pending;
                    void postDelayed(Runnable task, long millis) {
                        check(pending == null && millis > 0, "window deadline reset");
                        pending=task;
                    }
                    void removeCallbacks(Runnable task) { if (pending == task) pending=null; }
                }
                Clock MAIN=new Clock();
                Runnable deadline=this::windowReadinessExpired;
            """ + RuntimeSourceFixture.nestedClass("HostedApplicationStartup","Phase") + """
                Phase phase=Phase.SERVER;
                static final Map<Object,Startup> PENDING=new HashMap<>();
                Runnable listener=this::changed;
                List<DesktopActivityLaunchResult.Completion> completions=new ArrayList<>();
                DesktopActivityLaunchResult outcome;
                boolean ended;
                Session session=new Session();
                Host host=new Host(); Request request=new Request();
                Object destination=new Object();
                HostedLaunchWindows windows=new HostedLaunchWindows();
                HostedLaunchDiagnostics diagnostics=new HostedLaunchDiagnostics();
                List<HostedLaunchWindows.Offer> launches=new ArrayList<>();
                DesktopActivityLaunchResult result;
                Startup() {
                    PENDING.put(session.id(),this);
                    completions.add(value -> { check(!ended,"duplicate result"); result=value; ended=true; });
                }
                void launch(long id, boolean primary, boolean replacing) {
                    if(primary) advance(Phase.HOST);
                    launches.add(new HostedLaunchWindows.Offer(id,primary,replacing));
                }
            """ + RuntimeSourceFixture.methods("HostedApplicationStartup", "changed", "advance", "windowReadinessExpired", "complete") + """
            }
            public static void verify() {
                var startup=new Startup();
                startup.changed(); check(startup.launches.isEmpty(), "server startup opened a placeholder Activity");
                startup.session.ready=true; startup.changed();
                check(startup.launches.isEmpty(), "server readiness is not application readiness");
                startup.session.windows=List.of(new NativeWindow(1,true,"splash")); startup.changed();
                check(startup.launches.size()==1 && !startup.launches.get(0).primary(), "splash consumed main presentation");
                startup.session.windows=List.of(); startup.changed();
                check(!startup.ended && startup.launches.size()==1, "gap between splash and main ended startup");
                startup.session.windows=List.of(new NativeWindow(2,true,"application")); startup.changed(); startup.changed();
                check(startup.launches.size()==2 && startup.launches.get(1).id()==2
                        && startup.launches.get(1).primary() && startup.MAIN.pending==null, "main launch was duplicated or lost");
                startup.session.lifetime.completeLaunch("late exit"); startup.changed();
                check(!startup.ended, "a late launcher failure revoked the submitted window");

                var redirected=new Startup(); redirected.session.stopped=true;
                redirected.session.redirect=new Application(new Session(), 55);
                redirected.changed();
                check(GraphicalApplicationLaunch.reopened.window()==55 && redirected.result.error().isEmpty(),
                        "closed single-instance source lost the exact redirected document");
                check(redirected.session.redirect.session().recordedWindow==55 && redirected.session.recordedWindow==0,
                        "redirect must record the target document, not the discarded startup session");
                var rejected=new Startup(); rejected.session.redirect=new Application(new Session(), 56);
                GraphicalApplicationLaunch.error="placement failed"; rejected.changed();
                check(rejected.ended && rejected.session.redirect.session().recordedWindow==0,
                        "failed redirect was recorded as a successful launch");
                GraphicalApplicationLaunch.error="";

                var failed=new Startup(); failed.session.stopped=true; failed.session.error="client crashed"; failed.changed();
                check(failed.ended && failed.result.error().equals("client crashed"), "startup failure was hidden");
                for (boolean whole : List.of(false,true)) {
                    var exited=new Startup(); exited.request.exec.graphics.desktop=whole;
                    List<DesktopActivityLaunchResult> joined=new ArrayList<>();
                    exited.completions.add(joined::add);
                    exited.session.protocol=GraphicalProtocol.WAYLAND; exited.session.ready=true; exited.changed();
                    exited.session.lifetime.completeLaunch("Wayland command exited (37): test-startup-failed");
                    exited.session.error="unrelated subsequent error"; exited.changed();
                    check(exited.ended && exited.launches.isEmpty() && exited.result.error().contains("(37)") && exited.MAIN.pending==null,
                            "failed startup retained a window wait or lost the initial command error");
                    check(exited.diagnostics.failure.equals("WAYLAND:command failed"),"failed command lost diagnostics");
                    exited.changed(); exited.deadline.run(); exited.complete(DesktopActivityLaunchResult.failed("late cancel"));
                    check(exited.session.closed==1 && exited.session.released==1 && joined.equals(List.of(exited.result))
                            && !Startup.PENDING.containsKey(exited.session.id()),"failed startup leaked or released a joined launch twice");
                }
                var slow=new Startup(); slow.request.exec.graphics.desktop=true;
                slow.session.protocol=GraphicalProtocol.WAYLAND; slow.session.ready=true; slow.changed();
                slow.session.lifetime.completeLaunch(""); slow.session.error="later command"; slow.changed();
                check(!slow.ended && slow.MAIN.pending!=null,"successful launcher exit was mistaken for a failed startup");
                slow.session.windows=List.of(new NativeWindow(15,true,"dialog")); slow.changed();
                slow.MAIN.pending.run();
                check(slow.ended && slow.result.error().contains("window"), "dialog consumed the primary deadline");
                check(slow.diagnostics.failure.contains("after launcher exit"),"lost clean launcher exit");
                var stopped=new Startup(); stopped.session.ready=true;
                stopped.session.windows=List.of(new NativeWindow(11,true,"application")); stopped.changed();
                stopped.session.stopped=true; stopped.changed();
                check(stopped.ended && !stopped.result.succeeded(),"stopped server left launch awaiting Android");
                for (var protocol : GraphicalProtocol.values()) {
                    var hung=new Startup(); hung.session.protocol=protocol; hung.session.ready=true; hung.changed();
                    hung.MAIN.pending.run();
                    check(hung.session.closed==1 && hung.diagnostics.discarded
                            && hung.diagnostics.failure.equals(protocol+":window timeout before launcher completion"),
                            "window timeout must capture diagnostics before closing the session");
                    var broken=new Startup(); broken.session.protocol=protocol; broken.session.ready=true; broken.changed();
                    check(broken.MAIN.pending!=null,"missing window deadline");
                    broken.session.failCleanup=true;
                    List<DesktopActivityLaunchResult> receipts=new ArrayList<>();
                    broken.completions.add(value -> { throw new IllegalArgumentException("broken observer"); });
                    broken.completions.add(receipts::add);
                    try {
                        broken.complete(DesktopActivityLaunchResult.failed("cancelled"));
                        throw new AssertionError("lost cleanup failure");
                    } catch (IllegalStateException error) {
                        check(error.getMessage().equals("cleanup failed") && error.getSuppressed().length==1,
                                "cleanup failure replaced");
                    }
                    check(broken.MAIN.pending==null && broken.session.released==1 && receipts.equals(List.of(broken.result)),
                            "cleanup interrupted deadline release or joined receipts");
                    check(broken.diagnostics.discarded && broken.diagnostics.failure==null,"cancel recorded a client failure");
                }
                var unavailable=new Startup(); unavailable.session.ready=true; unavailable.host.unavailable=true;
                unavailable.changed(); check(unavailable.ended && unavailable.launches.isEmpty(), "closed host accepted a window");

                var desktop=new Startup(); desktop.request.exec.graphics.desktop=true; desktop.session.ready=true;
                desktop.changed(); check(desktop.launches.get(0).id()==0, "whole X11 desktop needs its root output");
                var wayland=new Startup(); wayland.session.protocol=GraphicalProtocol.WAYLAND; wayland.session.ready=true;
                wayland.changed(); check(wayland.launches.isEmpty(), "Wayland opened before its first mapped toplevel");
                wayland.session.windows=List.of(new NativeWindow(9,true,"application")); wayland.changed();
                check(wayland.launches.get(0).id()==9 && wayland.launches.get(0).primary(), "Wayland bypassed common admission");
            }
            """, "HostedApplicationLifetime", "HostedLaunchWindows", "ResourceCleanup");
    }
}
