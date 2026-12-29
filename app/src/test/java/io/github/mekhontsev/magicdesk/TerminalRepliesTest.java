package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class TerminalRepliesTest {
    static final class Clock implements TerminalReplies.Host {
        Runnable scheduled;
        final List<Integer> delays = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        @Override public void event(String operation, String detail) {
            events.add(detail.isEmpty() ? operation : operation + " " + detail);
        }
        final List<ReplySequence.Input> sent = new ArrayList<>();
        List<String> values() { return sent.stream().map(key -> key.local(false)).toList(); }
        @Override public void post(Runnable action) { action.run(); }
        @Override public Runnable later(Runnable action, int millis) {
            assertNull(scheduled);
            scheduled = action;
            delays.add(millis);
            return () -> scheduled = null;
        }
        boolean deferred;
        Runnable completion;
        @Override public void send(ReplySequence.Input key, Runnable complete) {
            sent.add(key);
            if (deferred) completion = complete;
            else complete.run();
        }
        void tick() {
            var next = scheduled;
            assertNotNull(next);
            scheduled = null;
            next.run();
        }
    }

    private final Clock clock = new Clock();
    private static TerminalReplies.Rule rule(String expression, String reply) {
        return new TerminalReplies.Rule("id", expression, new ReplySequence(reply));
    }

    private final TerminalReplies.Rule rule = rule("Proceed [0-9]+\\?", "да\n🌍{enter}");
    private final TerminalReplies bot = new TerminalReplies(List.of(rule), clock, Runnable::run);

    @Test public void noReplayOnReattachAndLiteralRunsAreAtomic() {
        bot.frame("Proceed 1?");
        bot.frame("prefix\nProceed 1?\n");
        assertNull(clock.scheduled);
        bot.frame("prefix\nProceed 1?\nProce");
        assertNull(clock.scheduled);
        bot.frame("prefix\nProceed 1?\nProceed 1?");
        clock.tick();
        bot.frame("Proceed 1?да");
        for (int i = 0; i < 3; i++) clock.tick();
        assertEquals(List.of("да", "\r", "🌍", "\r"), clock.values());
        assertNull(clock.scheduled);
        assertTrue(clock.delays.get(0) >= 2000 && clock.delays.get(0) <= 4000);
        for (int delay : clock.delays.subList(1, 4)) assertTrue(delay >= 250 && delay <= 500);
    }

    @Test public void scrollingAwayAndBackDoesNotReplayAnAnswer() {
        var pane = new TerminalReplies(List.of(rule("Continue", "ok")), clock, Runnable::run);
        pane.frame("");
        pane.frame("output\nContinue");
        clock.tick();
        pane.manualInput(true);
        pane.frame("older lines");
        pane.manualInput(true);
        pane.frame("more lines");
        pane.frame("output\nContinue\nstatus changed");
        assertNull(clock.scheduled);

        pane.frame("working");
        pane.frame("Continue");
        clock.tick();
        assertEquals(List.of("ok", "ok"), clock.values());
    }

    @Test public void scrollingDoesNotHideNewQuestions() {
        var pane = new TerminalReplies(List.of(rule("Proceed [0-9]+", "ok")), clock, Runnable::run);
        pane.frame("");
        pane.frame("Proceed 1");
        clock.tick();
        pane.manualInput(true);
        pane.frame("Proceed 1\nProceed 1");
        clock.tick();
        pane.manualInput(true);
        pane.frame("");
        pane.frame("Proceed 2");
        clock.tick();
        assertEquals(List.of("ok", "ok", "ok"), clock.values());
    }

    @Test public void interruptionPromptLossAndTeardown() {
        bot.frame("");
        bot.frame("Proceed 2?");
        bot.frame("busy");
        assertNull(clock.scheduled);
        bot.frame("Proceed 2?");
        bot.interrupt();
        bot.frame("Proceed 2? ");
        assertNull(clock.scheduled);
        bot.frame("Proceed 3?");
        clock.tick();
        bot.interrupt();
        assertNull(clock.scheduled);
        assertEquals(List.of("да"), clock.values());
        bot.frame("Proceed 4?");
        bot.close();
        assertNull(clock.scheduled);
    }

    @Test public void journalDistinguishesTimerFromTransportWithoutRecordingContent() {
        var jobs = new ArrayList<Runnable>();
        var bot = new TerminalReplies(List.of(rule), clock, jobs::add);
        bot.frame("");
        jobs.remove(0).run();
        bot.frame("Proceed 42?");
        jobs.remove(0).run();
        bot.frame("unrelated output\nProceed 42?");
        clock.deferred = true;
        clock.tick();
        assertTrue(clock.sent.isEmpty());
        jobs.remove(0).run();
        assertEquals(List.of("reply-scheduled delayMillis=" + clock.delays.get(0), "reply-rechecking"),
                clock.events);
        clock.completion.run();
        bot.interrupt();
        assertEquals(List.of("reply-submitted", "reply-interrupted"), clock.events.subList(2, clock.events.size()));
        bot.frame("Proceed 43?");
        jobs.remove(0).run();
        bot.frame("");
        jobs.remove(0).run();
        assertEquals("reply-prompt-changed", clock.events.get(clock.events.size() - 1));
        assertNull(clock.scheduled);
    }

    @Test public void firstRuleWinsEnterAloneAndNoImplicitSubmit() {
        var enter = rule("Proceed", "{enter}");
        var literal = rule("Prompt", "\\n{{enter}}");
        var ordered = new TerminalReplies(List.of(enter, rule, literal), clock, Runnable::run);
        ordered.frame("");
        ordered.frame("Proceed 1?");
        clock.tick();
        assertEquals(List.of("\r"), clock.values());
        assertNull(clock.scheduled);
        ordered.frame("Prompt");
        clock.tick();
        assertEquals(List.of("\r", "\\n{enter}"), clock.values());
        assertNull(clock.scheduled);
    }

    @Test public void lateMatcherCannotTypeAfterInputOrClose() {
        var work = new ArrayList<Runnable>();
        var delayed = new TerminalReplies(List.of(rule), clock, work::add);
        delayed.frame("");
        delayed.frame("Proceed 1?");
        work.remove(0).run();
        delayed.interrupt();
        work.remove(0).run();
        assertNull(clock.scheduled);
        delayed.frame("Proceed 2?");
        delayed.close();
        work.remove(0).run();
        assertNull(clock.scheduled);
    }

    @Test public void echoIsNotAnotherPromptAndNoKeysCanOvertakeAnOutstandingWrite() {
        var echo = rule("Question:.*", "o{pause}k");
        var typing = new TerminalReplies(List.of(echo), clock, Runnable::run);
        typing.frame("");
        typing.frame("Question:");
        clock.deferred = true;
        clock.tick();
        typing.frame("Question:o");
        assertNull(clock.scheduled);
        clock.completion.run();
        clock.tick();
        clock.completion.run();
        typing.frame("Question:ok");
        assertNull(clock.scheduled);
        assertEquals(List.of("o", "k"), clock.values());
        typing.frame("Question:ok\nQuestion:");
        clock.tick();
        typing.close();
        clock.completion.run();
        assertNull(clock.scheduled);
    }

    @Test public void repeatsShareTimingAndPauseDoesNotGenerateInput() {
        var seq = rule("Go", "abc{pause:3}d{enter:2}{up:2}{ctrl+c:2}{esc}{tab}{left}{right}{down}");
        var bot = new TerminalReplies(List.of(seq), clock, Runnable::run);
        bot.frame("");
        bot.frame("Go");
        for (int i = 0; i < 13; i++) clock.tick();
        assertEquals(List.of("abc", "d", "\r", "\r", "\033[A", "\033[A", "\003", "\003",
                "\033", "\t", "\033[D", "\033[C", "\033[B"), clock.values());
        assertEquals("\033OA", clock.sent.get(4).local(true));
        assertTrue(clock.delays.get(1) >= 750 && clock.delays.get(1) <= 1500);
        for (int delay : clock.delays.subList(2, 13)) assertTrue(delay >= 250 && delay <= 500);
        assertNull(clock.scheduled);
    }

    @Test public void noReplayDuringLeadingOrTrailingPauses() {
        var seq = rule("Go", "{pause:2}a{pause}{pause}b{pause:3}");
        var bot = new TerminalReplies(List.of(seq), clock, Runnable::run);
        bot.frame("");
        bot.frame("Go");
        assertTrue(clock.delays.get(0) >= 2500 && clock.delays.get(0) <= 5000);
        bot.frame("cancelled");
        assertNull(clock.scheduled);
        bot.frame("Go");
        clock.tick();
        assertTrue(clock.delays.get(2) >= 500 && clock.delays.get(2) <= 1000);
        clock.tick();
        bot.frame("Go\nGo");
        clock.tick();
        assertNull(clock.scheduled);
        assertEquals(List.of("a", "b"), clock.values());
    }

    @Test public void preexistingBracesNeverBecomeCommands() throws Exception {
        var old = new org.json.JSONObject().put("id", "r").put("pattern", "q")
                .put("reply", "{ctrl+c}").put("enter", true);
        var migrated = ConsoleAutoReplies.decodeRule(old);
        var saved = ConsoleAutoReplies.encodeRule(migrated);
        assertFalse(saved.has("enter"));
        var restored = ConsoleAutoReplies.decodeRule(saved);
        assertEquals("{{ctrl+c}}{enter}", restored.reply().source);
        assertEquals(new ReplySequence.Text("{ctrl+c}"), restored.reply().steps.get(0).input());
        assertEquals(ReplySequence.Key.ENTER, restored.reply().steps.get(1).input());
    }

    @Test public void replyLimitCountsUtf8IncludingCommands() {
        String literal = "я".repeat(2048);
        assertEquals(literal, ((ReplySequence.Text) new ReplySequence(literal).steps.get(0).input()).value());
        assertThrows(IllegalArgumentException.class, () -> new ReplySequence(literal + "a"));
        assertThrows(IllegalArgumentException.class, () -> new ReplySequence(literal + "{enter}"));
    }

    @Test public void refusesInvalidOrInvisibleInput() {
        assertThrows(IllegalArgumentException.class, () -> rule(".*", "ok"));
        for (String bad : List.of("", "\033", "{pause}", "{bad}", "a{", "a}", "{ctrl+ab}",
                "{up:0}", "{enter:-1}", "{pause:}", "{esc:99999}", "{ctrl+c:3:1}", "{tab:2000}{up:2000}",
                "a{pause:2047}\n", "{pause:2048}b", "a".repeat(4097)))
            assertThrows(bad, IllegalArgumentException.class, () -> rule("x", bad));
        assertThrows(com.google.re2j.PatternSyntaxException.class, () -> rule("[", "y"));
    }
}
