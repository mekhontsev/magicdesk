package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class WaylandApplicationIdentityTest {
    @Test public void applicationLifetimeFollowsWindowsWhileManagerSessionsRemainRetained() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class WaylandSession {
                record Window(long id, boolean mapped, long parent) {
                    Window(long id, boolean mapped) { this(id,mapped,0); }
                }
            }
            static class Looper {
                static Object getMainLooper() { return null; }
                static Object myLooper() { return null; }
            }
            static class Main {
                void post(Runnable action) { action.run(); }
            }
            interface Listener { void changed(); }
            static class Presentation {
                Set<Long> retained=Set.of(); List<Long> presented=new ArrayList<>();
                void retain(Set<Long> ids) { retained=ids; presented.clear(); }
                void present(long id) { presented.add(id); }
            }
            Main MAIN=new Main();
            Object recentScope=new Object();
            int recorded;
            boolean closed;
            final HostedApplicationLifetime applicationLifetime;
            Fixture(HostedApplicationLifetime.Owner owner) {
                applicationLifetime=new HostedApplicationLifetime(owner);
            }
            String id() { return "session"; }
            static class GraphicalSessions {
                static class Session { int refreshes; void refresh() { refreshes++; } }
                static Session current;
                static Session find(String id) { check(id.equals("session"), "wrong session"); return current; }
                static void changed(String id, String operation) { }
            }
            boolean ready() { return !closed; }
            void recordUse(Object scope) { recorded++; }
            void close() { closed=true; }
            List<WaylandSession.Window> catalog=List.of();
            List<WaylandSession.Window> windows() { return catalog; }
            List<Listener> listeners=new ArrayList<>();
            Presentation presentation=new Presentation();
            static class FullscreenOwners {
                List<Long> retained=List.of();
                void retain(List<Long> ids) { retained=ids; }
            }
            FullscreenOwners windowControlOwners=new FullscreenOwners();
            public static void verify() {
                Fixture f=new Fixture(HostedApplicationLifetime.Owner.CLIENT);
                f.changed();
                check(!f.closed && !f.applicationLifetime.hadWindows() && f.recorded==0,"pending launch closed or recorded too early");
                GraphicalSessions.current=new GraphicalSessions.Session();
                f.catalog=List.of(new WaylandSession.Window(1,true)); f.changed();
                check(GraphicalSessions.current.refreshes==1,"registered session was not refreshed");
                check(f.applicationLifetime.hadWindows() && f.recorded==1,"first window did not complete launch");
                f.catalog=List.of(new WaylandSession.Window(1,true),new WaylandSession.Window(2,true)); f.changed();
                check(f.recorded==1 && f.presentation.presented.equals(List.of(1L,2L)),"child window restarted launch");
                f.catalog=List.of(new WaylandSession.Window(1,false)); f.changed();
                check(!f.closed && f.presentation.retained.equals(Set.of(1L)) && f.presentation.presented.isEmpty(),
                        "unmapping destroyed an existing client");
                check(f.windowControlOwners.retained.equals(List.of(1L)),"unmapped client lost its window control owner");
                f.catalog=List.of(); f.changed();
                check(!f.closed,"window destruction interrupted command cleanup");
                f.applicationLifetime.completeLaunch(""); f.changed();
                check(f.closed,"last destroyed window left an application session running");
                Fixture manager=new Fixture(HostedApplicationLifetime.Owner.MANAGER);
                manager.applicationLifetime.windows(true,true); manager.applicationLifetime.completeLaunch(""); manager.changed();
                check(!manager.closed,"empty manager session was stopped");
                Fixture desktop=new Fixture(HostedApplicationLifetime.Owner.CLIENT);
                desktop.catalog=List.of(new WaylandSession.Window(1,true)); desktop.changed();
                desktop.applicationLifetime.completeLaunch(""); desktop.changed();
                check(!desktop.closed,"nested compositor still had its window");
                desktop.catalog=List.of(); desktop.changed();
                check(desktop.closed,"logout left an empty nested Wayland desktop alive");
                Fixture temporary=new Fixture(HostedApplicationLifetime.Owner.CLIENT);
                temporary.catalog=List.of(new WaylandSession.Window(1,true,2)); temporary.changed();
                temporary.applicationLifetime.completeLaunch(""); temporary.catalog=List.of(); temporary.changed();
                check(!temporary.closed && temporary.recorded==0,"a parented window consumed the pending recipe");
            }
            """ + RuntimeSourceFixture.methods("WaylandSessions", "role", "changed"),
                "HostedApplicationLifetime", "HostedLaunchWindows");
    }

    @Test public void pendingAndHostlessApplicationsKeepOneRecipeAndDeletedLaunchersStayDeleted() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class WaylandSession {
                record Window(long id, boolean mapped, long parent) {
                    Window(long id, boolean mapped) { this(id, mapped, 0); }
                }
            }
            record Recipe(String key, String termuxPackage, String sourcePath) { }
            static class Presentation { Set<Long> claimed=new HashSet<>(); void claim(long id) { claimed.add(id); } }
            Recipe recipe=new Recipe("editor", "com.termux", "/editor.desktop");
            Map<Integer,Long> hosts=new LinkedHashMap<>();
            Presentation presentation=new Presentation();
            boolean closed;
            HostedApplicationLifetime applicationLifetime=new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
            boolean stopped() { return closed; }
            List<WaylandSession.Window> catalog=List.of();
            List<WaylandSession.Window> windows() { return catalog; }
            public static void verify() {
                Fixture f=new Fixture();
                check(f.recipeWindow("other")==-1,"wrong recipe reused");
                check(f.recipeWindow("editor")==0,"pending launch lost");
                f.host(100,0,false);
                check(f.hostTaskId(0)==100,"pending task not reused");
                f.catalog=List.of(new WaylandSession.Window(1,true),new WaylandSession.Window(2,true));
                f.applicationLifetime.windows(true,true); f.host(100,1,false); f.host(200,2,false);
                check(f.recipeWindow("editor")==1 && f.hostTaskId(1)==100,"application identity lost");
                f.catalog=List.of(new WaylandSession.Window(3,true,1), new WaylandSession.Window(1,true), new WaylandSession.Window(2,true));
                check(f.windowRecipe(3)==null && f.windowRecipe(1)==f.recipe && f.windowRecipe(99)==null,
                        "child or unknown window acquired application geometry identity");
                check(f.recipeWindow("editor")==1,"launcher selected a child instead of the application");
                f.releaseHost(100);
                check(f.recipeWindow("editor")==1 && f.hostTaskId(1)==-1,"hostless client cannot reopen");
                f.forgetRecipe("other.termux","/editor.desktop");
                check(f.recipe!=null,"another executor deleted identity");
                f.forgetRecipe("com.termux","/editor.desktop");
                check(f.recipe==null && f.recipeWindow("editor")==-1,"deleted recipe resurrected");
                check(f.hostTaskId(2)==200 && !f.closed,"shortcut deletion affected live clients");
                f.recipe=new Recipe("editor","com.termux","/editor.desktop");
                f.catalog=List.of();
                check(f.recipeWindow("editor")==-1,"finished application became pending");
                f.closed=true;
                check(f.recipeWindow("editor")==-1,"closed session reused");
            }
            """ + RuntimeSourceFixture.methods("WaylandSessions", "recipeWindow", "windowRecipe", "host", "hostTaskId", "releaseHost", "forgetRecipe")
                    .replace("RecentApplicationStore.Entry", "Recipe"),
                "HostedApplicationLifetime");
    }
}
