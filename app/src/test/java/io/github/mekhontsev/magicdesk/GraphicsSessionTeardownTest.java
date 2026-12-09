package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class GraphicsSessionTeardownTest {
    @Test public void bothProtocolsDrainEverySessionAndPreserveTheFirstError() throws Exception {
        String backend = """
                static class Session {
                    final String id; Session(String id) { this.id=id; }
                    interface Presentation { void close(); }
                    final Presentation presentation = () -> { close("present"); };
                    void close() { close("stop"); }
                    void close(String kind) {
                        calls.add(kind+id);
                        if (id.endsWith("1")) throw new IllegalStateException(kind+id);
                    }
                }
                """;
        var fixture = new StringBuilder("static final List<String> calls = new ArrayList<>();");
        for (String protocol : java.util.List.of("X11Sessions", "WaylandSessions")) {
            fixture.append("static class ").append(protocol).append("{").append(backend)
                    .append("static List<Session> list() {return List.of(new Session(\"").append(protocol)
                    .append("1\"), new Session(\"").append(protocol).append("2\"));}")
                    .append(RuntimeSourceFixture.topLevelMethods(protocol, "prepareForExit", "closeAll")).append("}");
        }
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", fixture
                + RuntimeSourceFixture.topLevelMethods("GraphicalSessions", "prepareForExit", "closeAll") + """
                public static void verify() {
                    for (String kind : List.of("present", "stop")) {
                        calls.clear();
                        try {
                            if ("present".equals(kind)) prepareForExit(); else closeAll();
                            throw new AssertionError("missing failure");
                        } catch (IllegalStateException error) {
                            check(error.getMessage().equals(kind+"X11Sessions1"), "wrong primary failure");
                            check(error.getSuppressed().length == 1, "lost Wayland failure");
                        }
                        check(calls.equals(List.of(kind+"X11Sessions1",kind+"X11Sessions2",
                                kind+"WaylandSessions1",kind+"WaylandSessions2")), "skipped owner: "+calls);
                    }
                }
                """, "ResourceCleanup");
    }

    @Test public void terminalWaylandSessionReleasesIndependentOwnersDespiteListenerFailure() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", RuntimeSourceFixture.methods("WaylandSessions", "end")
                + """
                String state = "READY", error;
                static final List<String> events = new ArrayList<>();
                static final Map<String, Fixture> SESSIONS = new HashMap<>();
                static final String timeout = "timeout", applicationTimeout = "app-timeout";
                String id() { return "s"; }
                boolean stopped() { return !state.equals("READY"); }
                static class MAIN { static void removeCallbacks(String name) { events.add(name); } }
                static class DesktopAutomationEventJournal {
                    static void record(String a, String b, boolean ok, String m) { events.add("journal"); }
                }
                interface Owner { void close(); }
                Owner presentation = () -> { events.add("presentation"); throw new IllegalStateException("presentation"); };
                Owner offscreen = () -> events.add("offscreen"), renderer = () -> events.add("renderer");
                Owner resources = () -> events.add("resources");
                Owner notifications = () -> events.add("notifications"), tray = () -> events.add("tray");
                void unregister() { events.add("admission"); throw new IllegalArgumentException("admission"); }
                void changed() { events.add("changed"); }
                public static void verify() {
                    var old = new Fixture(); var replacement = new Fixture();
                    SESSIONS.put(old.id(), replacement);
                    try { old.end("FAILED", "device lost"); throw new AssertionError("failure lost"); }
                    catch (IllegalStateException e) {
                        check(e.getMessage().equals("presentation"), "first failure replaced");
                    }
                    check(events.containsAll(List.of("admission", "timeout", "app-timeout", "notifications", "tray", "offscreen",
                            "renderer", "resources", "journal", "changed")), "independent release skipped: "+events);
                    check(SESSIONS.get(old.id()) == replacement, "another registration was removed");
                    check(old.state.equals("FAILED") && old.error.equals("device lost"), "terminal reason lost");
                    int count = events.size(); old.end("CLOSED", "");
                    check(count == events.size(), "cleanup repeated");
                }
                """, "ResourceCleanup");
    }
}
