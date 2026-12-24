package io.github.mekhontsev.magicdesk;

import java.util.List;
import static org.junit.Assert.assertNotEquals;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class TmuxSessionProviderTest {
    @Test public void completedListDoesNotRedeliverWhenItsConsumerThrows() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Context { Context getApplicationContext(){return this;} }
                static class Snapshot { static Snapshot unavailable(String detail){return new Snapshot();} }
                interface Callback { void onResult(Snapshot snapshot,Throwable error); }
                static class TermuxIntegration {
                    static class Endpoint {
                        boolean installed=true; String homeDirectory="",packageName="",error="";
                        boolean available(){return true;}
                    }
                    static class Result {
                        String stdout="valid"; boolean success(){return true;} String usefulMessage(){return "";}
                    }
                    static java.util.function.BiConsumer<Result,Throwable> deliver;
                    static Endpoint inspect(Context c){return new Endpoint();}
                    static void runBackgroundShellCommandForResult(Context c,Endpoint e,String cmd,String name,
                            String dir,long timeout,java.util.function.BiConsumer<Result,Throwable> callback){deliver=callback;}
                }
                static final String LIST_COMMAND=""; static final long RESULT_TIMEOUT_MILLIS=5000;
                static Snapshot parse(String text){
                    if (!text.equals("valid")) throw new IllegalArgumentException("bad record");
                    return new Snapshot();
                }
                static void reconcileFiles(TermuxIntegration.Endpoint e,Snapshot s){}
                """ + RuntimeSourceFixture.methods("TmuxSessionProvider","list") + """
                public static void verify() {
                    int[] deliveries={0};
                    list(new Context(),(value,error)->{ deliveries[0]++; throw new IllegalArgumentException("consumer"); });
                    var response=new TermuxIntegration.Result();
                    try { TermuxIntegration.deliver.accept(response,null); throw new AssertionError("swallowed"); }
                    catch(IllegalArgumentException expected){ check(expected.getMessage().equals("consumer"),"wrong failure"); }
                    check(deliveries[0]==1,"consumer called "+deliveries[0]+" times");
                    list(new Context(),(value,error)->{
                        check(value==null && error instanceof IllegalArgumentException,"missing parse failure"); deliveries[0]++;
                    });
                    response.stdout="invalid"; TermuxIntegration.deliver.accept(response,null);
                    check(deliveries[0]==2,"parse failure not delivered once");
                }
                """);
    }

    @Test public void realServerRetainsFieldSeparatorsInCLocale() throws Exception {
        var available = new ProcessBuilder("sh", "-c", "command -v tmux >/dev/null");
        org.junit.Assume.assumeTrue("tmux not installed on build host", FixtureCommand.run(available, 5000).exitCode == 0);
        var dir = java.nio.file.Files.createTempDirectory("md-tmux-");
        String socket = dir.resolve("server").toString();
        try {
            var command = new ProcessBuilder("sh", "-c", """
                    socket=$1
                    tmux() { command tmux -S "$socket" -f /dev/null "$@"; }
                    tmux new-session -d -s 'locale test' 'sleep 30' || exit 1
                    """ + TmuxSessionProvider.SESSIONS_COMMAND, "sh", socket).redirectErrorStream(true);
            command.environment().remove("TMUX");
            command.environment().put("LC_ALL", "C");
            String output = FixtureCommand.output(command, 0, 10_000);
            var list = TmuxSessionProvider.parse(output);
            assertTrue(list.complete);
            assertEquals("locale test", list.sessions.get(0).name);
        } finally {
            FixtureCommand.run(new ProcessBuilder("tmux", "-S", socket, "kill-server"), 5000);
            java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(socket));
            java.nio.file.Files.deleteIfExists(dir);
        }
    }
    @Test public void renameEndsOptionsBeforeANameStartingWithADash() throws Exception {
        var session = new TmuxSessionProvider.Session("$1", "main", 1, 0, 42);
        assertTrue(TmuxSessionProvider.renameCommand(session, "-x").endsWith("tmux rename-session -t '$1' -- '-x'"));
        var available = new ProcessBuilder("sh", "-c", "command -v tmux >/dev/null").start();
        org.junit.Assume.assumeTrue("tmux not installed on build host", available.waitFor() == 0);
        var dir = java.nio.file.Files.createTempDirectory("md-tmux-rename-");
        try {
            var process = new ProcessBuilder("sh", "-c", """
                    tmux() { command tmux -S "$0" -f /dev/null "$@"; }
                    tmux new-session -d -s main
                    tmux rename-session -t main -- -x
                    tmux list-sessions -F '#{session_name}'
                    tmux kill-server
                    """, dir.resolve("server").toString()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes()).trim();
            assertEquals(0, process.waitFor());
            assertEquals("-x", output);
        } finally {
            try (var paths = java.nio.file.Files.walk(dir)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
            }
        }
    }

    @Test public void guestDiscoveryUsesClientTtyNotHostPidOrSessionName() {
        var catalog = TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n"
                + "$0\tmain\t1\t1\t1234\nTTY\t/dev/pts/4\t$0\n__MAGICDESK_TMUX_COMPLETE__\n");
        assertEquals("main", catalog.find(catalog.terminals.get("/dev/pts/4")).name);
        assertTrue(catalog.clients.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> TmuxSessionProvider.parse(
                "__MAGICDESK_TMUX_AVAILABLE__\nTTY\t/dev/pts/4\tbad-id\n"));
    }

    @Test public void guestOperationsRetainStoreExecutorAndCreationIdentity() {
        var session = new TmuxSessionProvider.Session("$1", "same name", 1, 0, 42);
        var attach = GuestTmux.Target.attach(session);
        assertEquals(attach, GuestTmux.Target.decode(attach.encode()));
        var create = GuestTmux.Target.create("team's work");
        assertEquals(create, GuestTmux.Target.decode(create.encode()));
        assertThrows(IllegalArgumentException.class, () -> GuestTmux.Target.decode(new String[]{"$1", "-1", "bad"}));
        for (var backend : DesktopExecBackend.values()) {
            var entry = new GuestEnvironmentCatalog.Entry("a", "id", "src", "/store with spaces", backend);
            var guest = new GuestEnvironmentCatalog.Account(entry, "");
            String prefix = GuestEnvironmentCatalog.storeCommand(entry, "exec");
            assertTrue(GuestTmux.query(guest).startsWith(prefix + " '--network' 'none' "));
            assertTrue(attach.command(guest).startsWith(prefix + " '--' "));
            assertTrue(attach.command(guest).contains("#{session_created}"));
            assertTrue(create.command(guest).contains("new-session -s"));
            var alice = new GuestEnvironmentCatalog.Account(entry, "alice");
            var bob = new GuestEnvironmentCatalog.Account(entry, "bob");
            assertNotEquals(alice, bob);
            for (var account : List.of(alice, bob)) {
                var asUser = prefix + " '--user' '" + account.user() + "' ";
                assertTrue(GuestTmux.query(account).startsWith(asUser + "'--network' 'none' "));
                assertTrue(attach.command(account).startsWith(asUser + "'--' "));
                assertTrue(create.command(account).startsWith(asUser + "'--' "));
            }
        }
    }
    @Test public void explicitEndRecordsRequestBeforeExecutionAndDistinguishesFailure() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Context { }
                static class Session { String id="$1"; long createdSeconds=12; }
                record FilesKey(String packageName, int uid, String id, long created) { }
                static class ConsoleSessionFiles { boolean closed; void close() { closed=true; } }
                static class TermuxIntegration {
                    static class Endpoint { String packageName="com.termux"; int uid=123; }
                    static Endpoint inspect(Context context) { return new Endpoint(); }
                }
                static class TmuxSessionProvider { }
                static class ShellCommandLine { static String quote(String text) { return "'"+text+"'"; } }
                static class ShellAccess { static String usefulMessage(Throwable error) { return error.getMessage(); } }
                static class DesktopAutomationEventJournal {
                    static List<String> events=new ArrayList<>();
                    static void record(String type,String op,boolean ok,String detail) { events.add(op+":"+ok+":"+detail); }
                }
                static Map<FilesKey,ConsoleSessionFiles> FILES=new HashMap<>();
                static Throwable failure;
                static String sessionCommand(Session session,String command) { return command; }
                static void run(Context context,String command,java.util.function.Consumer<Throwable> callback) {
                    check(DesktopAutomationEventJournal.events.get(0).equals(
                            "end-requested:true:tmuxSessionId=$1 createdSeconds=12"), "request logged after execution");
                    check(command.equals("tmux kill-session -t '$1'"), "wrong tmux session selected");
                    callback.accept(failure);
                }
                """ + RuntimeSourceFixture.methods("TmuxSessionProvider", "end") + """
                public static void verify() {
                    var files=new ConsoleSessionFiles();
                    FILES.put(new FilesKey("com.termux",123,"$1",12),files);
                    failure=new IOException("test refusal");
                    end(new Context(),new Session(),error -> check(error==failure,"failure swallowed"));
                    check(!files.closed && FILES.size()==1,"failed end removed session files");
                    check(DesktopAutomationEventJournal.events.get(1).equals(
                            "end-result:false:tmuxSessionId=$1 createdSeconds=12 error=test refusal"), "failed result not recorded");
                    DesktopAutomationEventJournal.events.clear();failure=null;
                    end(new Context(),new Session(),error -> check(error==null,"successful end failed"));
                    check(files.closed && FILES.isEmpty(),"successful end did not release files");
                    check(DesktopAutomationEventJournal.events.get(1).equals(
                            "end-result:true:tmuxSessionId=$1 createdSeconds=12"), "successful result not recorded");
                }
                """);
    }

    @Test public void onlySuccessfulDiscoveryCanRetireSessionFiles() {
        assertFalse(TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n").complete);
        assertFalse(TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n$0\twork\t1\t0\t1\n").complete);
        assertTrue(TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n__MAGICDESK_TMUX_COMPLETE__\n").complete);
    }
    @Test public void retainedPanesKeepTheirSessionButHaveNoProcess() {
        var snapshot = TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n"
                + "$1\tfinished\t1\t0\t1234\n$2\twork\t2\t1\t1235\n"
                + "__MAGICDESK_TMUX_COMPLETE__\nCLIENT\t33\t$2\n"
                + "PANE\t\t$1\nPANE\t\t$2\nPANE\t42\t$2\n");
        assertTrue(snapshot.complete);
        assertEquals("finished", snapshot.find("$1").name);
        assertEquals("work", snapshot.find(snapshot.clients.get(33L)).name);
        assertEquals(java.util.Map.of("$2", java.util.Set.of(42)), snapshot.panes);
        assertThrows(IllegalArgumentException.class, () -> TmuxSessionProvider.parse(
                "__MAGICDESK_TMUX_AVAILABLE__\nPANE\t\tbad-id\n"));
    }

    @Test public void paneRootsAreDeduplicatedAndOwnedBySession() {
        final var snapshot = TmuxSessionProvider.parse("__MAGICDESK_TMUX_AVAILABLE__\n"
                + "$0\twork\t2\t1\t1234\n$1\tother\t1\t0\t1235\n"
                + "PANE\t42\t$0\nPANE\t42\t$0\nPANE\t43\t$0\nPANE\t44\t$1\n");
        assertEquals(java.util.Set.of(42,43), snapshot.panes.get("$0"));
        assertEquals(java.util.Set.of(44), snapshot.panes.get("$1"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.panes.get("$0").add(100));
        assertThrows(IllegalArgumentException.class, () -> TmuxSessionProvider.parse(
                "__MAGICDESK_TMUX_AVAILABLE__\nPANE\t0\t$0\n"));
    }
    @Test
    public void unavailableTmuxIsAValidEmptySnapshot() {
        final TmuxSessionProvider.Snapshot snapshot =
                TmuxSessionProvider.parse(
                        "__MAGICDESK_TMUX_UNAVAILABLE__\n");

        assertFalse(snapshot.available);
        assertTrue(snapshot.sessions.isEmpty());
        assertEquals("tmux is not installed", snapshot.detail);
    }

    @Test
    public void parsesAvailableSessionsAndAttachmentState() {
        final TmuxSessionProvider.Snapshot snapshot =
                TmuxSessionProvider.parse(
                        "__MAGICDESK_TMUX_AVAILABLE__\n"
                                + "$0\twork\t2\t1\t1234\n"
                                + "$3\tserver logs\t1\t0\t5678\n"
                                + "CLIENT\t42\t$0\n");

        assertTrue(snapshot.available);
        assertEquals(2, snapshot.sessions.size());
        assertEquals("work", snapshot.sessions.get(0).name);
        assertEquals(2, snapshot.sessions.get(0).windows);
        assertTrue(snapshot.sessions.get(0).attached());
        assertEquals("$3", snapshot.sessions.get(1).id);
        assertFalse(snapshot.sessions.get(1).attached());
        assertEquals(5678L, snapshot.sessions.get(1).createdSeconds);
        assertEquals("$0", snapshot.clients.get(42L));
    }

    @Test
    public void availableTmuxMayHaveNoServerOrSessions() {
        final TmuxSessionProvider.Snapshot snapshot =
                TmuxSessionProvider.parse(
                        "__MAGICDESK_TMUX_AVAILABLE__\n");

        assertTrue(snapshot.available);
        assertTrue(snapshot.sessions.isEmpty());
    }

    @Test
    public void rejectsMalformedSessionRecords() {
        assertThrows(
                IllegalArgumentException.class,
                () -> TmuxSessionProvider.parse(
                        "__MAGICDESK_TMUX_AVAILABLE__\n"
                                + "work\twork\t1\t0\t1\n"));
    }

    @Test
    public void attachAdvertisesHyperlinksOnlyForItsClient() {
        assertEquals(
                "exec tmux -T hyperlinks attach-session -t '$12'",
                TmuxSessionProvider.attachCommand("$12"));
    }

    @Test
    public void createQuotesValidatedNamesWithoutChangingTerminalFeatures() {
        assertEquals(
                "tmux new-session -d -s 'team'\"'\"'s work'",
                TmuxSessionProvider.createCommand("team's work"));
    }

    @Test
    public void rejectsTmuxSeparatorsAndInvalidIdentifiers() {
        assertThrows(
                IllegalArgumentException.class,
                () -> TmuxSessionProvider.createCommand("work.dev"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TmuxSessionProvider.createCommand("work:1"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TmuxSessionProvider.attachCommand("work"));
    }

    @Test
    public void sessionActionsCheckCreationIdentityBeforeUsingRecycledId() {
        final var session = new TmuxSessionProvider.Session("$12", "work", 1, 0, 1234);
        assertEquals("test \"$(tmux display-message -p -t '$12' '#{session_created}' 2>/dev/null)\" = '1234'"
                        + " || { printf 'tmux session no longer exists\\n' >&2; exit 1; }\n"
                        + "exec tmux -T hyperlinks attach-session -t '$12'",
                TmuxSessionProvider.sessionCommand(session, TmuxSessionProvider.attachCommand(session.id)));
    }
}
