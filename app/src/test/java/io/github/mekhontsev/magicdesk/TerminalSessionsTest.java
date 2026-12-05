package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public final class TerminalSessionsTest {
    @Test public void tmuxLookupReturnsClientMapFromTheSameObservationAndRejectsReusedIds() throws Exception {
        String provider="TmuxSessionProvider";
        RuntimeSourceFixture.verify(RuntimeSourceFixture.nestedClass(provider,"Session")
                + RuntimeSourceFixture.nestedClass(provider,"Snapshot")
                + RuntimeSourceFixture.nestedClass(provider,"Selection")
                + RuntimeSourceFixture.nestedClass(provider,"SessionCallback")
                + RuntimeSourceFixture.methods(provider,"resolve","prepare")
                + """
                static class Context {}
                static String normalizeName(String s) { return s; }
                static String createCommand(String name) { return name; }
                static boolean isSessionId(String id) { return "$0".equals(id); }
                static Queue<Snapshot> replies = new ArrayDeque<>();
                static int queries,creates;
                static void list(Context c,java.util.function.BiConsumer<Snapshot,Throwable> done) {
                    queries++; done.accept(replies.remove(),null);
                }
                static void run(Context c,String cmd,java.util.function.Consumer<Throwable> done) {
                    creates++; done.accept(null);
                }
                static Snapshot snapshot(String name,long created,long client) {
                    return new Snapshot(true,true,"",List.of(new Session("$0",name,1,1,created)),
                            Map.of(client,"$0"),Map.of(),Map.of());
                }
                public static void verify() {
                    var original=snapshot("old",100,12).sessions.get(0);
                    var renamed=snapshot("renamed",100,13);
                    var replacement=snapshot("old",101,14);
                    replies.add(replacement);
                    resolve(null,original,(value,error)->check(error instanceof IOException && value==null,"reused ID selected"));
                    replies.add(renamed);
                    resolve(null,original,(value,error)->check(error==null && value.snapshot()==renamed
                            && value.session()==renamed.sessions.get(0),"rename or live client mapping lost"));
                    replies.add(renamed);
                    prepare(null,"$0",null,(value,error)->check(error==null && value.snapshot()==renamed
                            && value.snapshot().clients.containsKey(13L),"existing session reread or lost client"));
                    var added=snapshot("new",103,16);
                    replies.add(renamed); replies.add(added);
                    prepare(null,null,"new",(value,error)->check(error==null && value.session()==added.sessions.get(0)
                            && value.snapshot()==added,"new session not returned with creation observation"));
                    check(queries==5 && creates==1 && replies.isEmpty(),"unnecessary lookup or creation");
                }
                """);
    }

    @Test public void resumeReusesCapturedSessionAndChoosesOnlyWhenMissing() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Activity {
                    boolean finishing,destroyed,focused=true;
                    boolean isFinishing(){return finishing;}
                    boolean isDestroyed(){return destroyed;}
                    boolean hasWindowFocus(){return focused;}
                    void runOnUiThread(Runnable action){action.run();}
                }
                static class ConsoleTerminalRegistry {
                    record Snapshot(String id,String backend) { }
                    static Snapshot session;
                    static Snapshot mostRecent(){return session;}
                    static Snapshot status(String id){return session!=null && session.id.equals(id)?session:null;}
                }
                static class CommandConsoleActivity {
                    static Object attachIntent(Activity activity,ConsoleTerminalRegistry.Snapshot session){return session;}
                }
                static class TerminalSessionsDialog {
                    static int choices;
                    static void create(Activity activity){choices++;}
                }
                static class DesktopRuntimeBridge {
                    static Object resolveToolTarget(String placement,int display){
                        check(placement.equals("auto") && display==0,"resume not placed on phone");return new Object();
                    }
                }
                static class ShellAccess { static String usefulMessage(Throwable error){return error.toString();} }
                static class Toast {
                    static final int LENGTH_LONG=1;static int errors;
                    static Toast makeText(Activity activity,String message,int duration){return new Toast();}
                    void show(){errors++;}
                }
                static int opens;
                static java.util.function.Consumer<Throwable> completion;
                static void open(Activity activity,Object intent,Object target,String uniqueId,
                        java.util.function.Consumer<Throwable> callback){
                    check(intent==ConsoleTerminalRegistry.session,"new session or changed identity");
                    opens++;completion=callback;
                }
                public static void verify() {
                    var activity=new Activity();resumeMostRecent(activity);
                    check(TerminalSessionsDialog.choices==1 && opens==0,"missing session did not open chooser");
                    for(String backend:List.of("app","shell","termux")) {
                        ConsoleTerminalRegistry.session=new ConsoleTerminalRegistry.Snapshot(backend,backend);
                        resumeMostRecent(activity);completion.accept(null);
                    }
                    check(opens==3 && TerminalSessionsDialog.choices==1,"success created session or chooser");
                    completion.accept(new IOException("placement refused"));
                    check(Toast.errors==1 && TerminalSessionsDialog.choices==1,"placement error replaced a live session");
                    ConsoleTerminalRegistry.session=null;completion.accept(new IOException("expired"));
                    check(TerminalSessionsDialog.choices==2,"expired session did not open chooser");
                    activity.focused=false;completion.accept(new IOException("expired"));
                    check(TerminalSessionsDialog.choices==2,"late callback displayed background dialog");
                }
                """ + RuntimeSourceFixture.methods("TerminalSessions", "resumeMostRecent")
                        .replace("android.view.Display.DEFAULT_DISPLAY", "0"));
    }

    private static ConsoleTerminalRegistry.Snapshot terminal(String id, String tmux, long pid, boolean ready, int task) {
        return new ConsoleTerminalRegistry.Snapshot(id, task, task < 0 ? -1 : 0, false, ready,
                pid, 80, 24, "/home", "program", "termux", TerminalProcessInfo.unknown(), "", tmux, 100, "", 1);
    }

    private static TmuxSessionProvider.Snapshot sessions(String clients) {
        return TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n"
                + "$0\twork\t2\t1\t100\n$1\tlogs\t1\t0\t200\n" + clients);
    }

    @Test public void tmuxAndItsClientAreOneItemButOrdinaryShellsRemainIndependent() {
        final var client = terminal("terminal-a", "$0", 42, true, 9);
        final var ordinary = terminal("terminal-b", "", 43, true, -1);
        final var items = TerminalSessions.merge(List.of(client, ordinary), sessions("CLIENT\t42\t$0\nCLIENT\t43\t$0\n"));
        assertEquals(3, items.size());
        assertSame(client, items.get(0).terminal());
        assertNull(items.get(1).terminal());
        assertSame(ordinary, items.get(2).terminal());
    }

    @Test public void switchingInsideTmuxUsesCurrentClientMapping() {
        final var client = terminal("terminal-a", "$0", 42, true, 9);
        final var items = TerminalSessions.merge(List.of(client), sessions("CLIENT\t42\t$1\n"));
        assertEquals(2, items.size());
        assertNull(items.get(0).terminal());
        assertSame(client, items.get(1).terminal());
    }

    @Test public void loadingAndUnavailableTmuxDoNotHideRetainedTerminals() {
        final var client = terminal("terminal-a", "$0", 42, true, 9);
        for (final var snapshot : new TmuxSessionProvider.Snapshot[]{null, TmuxSessionProvider.Snapshot.unavailable("missing")}) {
            assertSame(client, TerminalSessions.merge(List.of(client), snapshot).get(0).terminal());
        }
    }

    @Test public void absentClientCannotBeMistakenForNewSessionWithReusedId() {
        final var stale = terminal("terminal-a", "$0", 42, true, 9);
        assertEquals(3, TerminalSessions.merge(List.of(stale), sessions("")).size());
        final var starting = terminal("terminal-b", "$0", -1, false, 10);
        assertEquals(2, TerminalSessions.merge(List.of(starting), sessions("")).size());
        final var reusedId = terminal("terminal-c", "$1", -1, false, 10);
        assertEquals(3, TerminalSessions.merge(List.of(reusedId), sessions("")).size());
    }

    @Test public void multipleOwnedClientsAreNotDuplicateSessionRows() {
        final var first = terminal("terminal-a", "$0", 42, true, -1);
        final var visible = terminal("terminal-b", "$0", 43, true, 9);
        final var items = TerminalSessions.merge(List.of(first, visible), sessions("CLIENT\t42\t$0\nCLIENT\t43\t$0\n"));
        assertEquals(2, items.size());
        assertSame(visible, items.get(0).terminal());
        var clients = sessions("CLIENT\t42\t$0\nCLIENT\t43\t$0\n");
        assertSame(first, TerminalSessions.merge(List.of(first, visible), clients, first.id).get(0).terminal());
        assertSame(first, TerminalSessions.merge(List.of(visible, first), clients, first.id).get(0).terminal());
    }

    @Test public void currentMarkerTracksPtyAcrossTypesNotOpenWindowOrFocus() {
        var ordinary = terminal("shell", "", 12, true, 15);
        var client = terminal("client", "$0", 42, true, 16);
        var servers = sessions("CLIENT\t42\t$1\n");
        for (String current : List.of(ordinary.id, client.id)) {
            var rows = TerminalSessions.merge(List.of(ordinary,client), servers, current);
            var marked = rows.stream().filter(item -> item.isCurrent(current)).toList();
            assertEquals(1, marked.size());
            assertEquals(current, marked.get(0).terminal().id);
            assertTrue(rows.stream().noneMatch(item -> item.isCurrent(null)));
        }
    }

    @Test public void customNameIsNotOverwrittenByOscTitle() {
        final var session = new ConsoleTerminalRegistry.Snapshot("terminal-a", -1, -1, false, true, 42,
                80, 24, "/home", "program OSC", "shell", TerminalProcessInfo.unknown(), "Work", "", 0, "", 1);
        assertEquals("Work : Shell", session.taskLabel("Shell"));
    }

    @Test public void toolbarAndPickerCanLabelEveryTerminalWithoutAWindowOrFocus() {
        for (String type : List.of("User", "Shell", "Termux")) {
            var shell = new ConsoleTerminalRegistry.Snapshot("a",-1,-1,false,true,10,80,24,"/","",
                    "app",TerminalProcessInfo.unknown(),"","",0,"",3);
            assertEquals("#3 : " + type, shell.taskLabel(type));
        }
        var guest = new ConsoleTerminalRegistry.Snapshot("b",-1,-1,false,true,12,80,24,"/","host",
                "app",TerminalProcessInfo.unknown(),"","",0,"Debian",2);
        var tmux = new ConsoleTerminalRegistry.Snapshot("c",-1,-1,false,true,11,80,24,"/","unrelated",
                "termux",TerminalProcessInfo.unknown(),"","$1",20,"main",4);
        assertEquals("Debian : User",guest.taskLabel("User"));
        assertEquals("main : tmux",tmux.taskLabel("Termux Console"));
    }
}
