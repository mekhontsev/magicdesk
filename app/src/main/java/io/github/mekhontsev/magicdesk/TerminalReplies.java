package io.github.mekhontsev.magicdesk;

import com.google.re2j.Pattern;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;

/** One input owner. Frames are rendered text, never PTY escapes or tmux control messages. */
final class TerminalReplies {
    record Rule(String id, String expression, ReplySequence reply, Pattern pattern) {
        Rule(String id, String expression, ReplySequence reply) {
            this(id, expression, reply, compile(expression));
        }

        private static Pattern compile(String expression) {
            if (expression.isBlank() || expression.length() > 256)
                throw new IllegalArgumentException("Invalid pattern");
            Pattern pattern = Pattern.compile(expression, Pattern.MULTILINE);
            if (pattern.matcher("").find()) throw new IllegalArgumentException("Empty match");
            return pattern;
        }
    }

    interface Host {
        void post(Runnable action);
        Runnable later(Runnable action, int delayMillis);
        void send(ReplySequence.Input input, Runnable sent);
        void event(String operation, String detail);
    }

    private record Hit(int count, String last) { }
    private final List<Rule> rules;
    private final Host host;
    private final Executor worker;
    private final Hit[] answered;
    private List<Hit> previous;
    private String latest;
    private boolean matching, closed, scrolled;
    private int pending = -1, position;
    private long interruption;
    private Runnable cancel;

    TerminalReplies(List<Rule> rules, Host host, Executor worker) {
        this.rules = List.copyOf(rules);
        answered = new Hit[rules.size()];
        this.host = host;
        this.worker = worker;
    }

    // First frame after attach/reconfigure is a baseline. Coalesce output while matching off UI.
    void frame(String screen) {
        if (closed) return;
        String tail = screen.substring(Math.max(0, screen.length() - 16384));
        if (tail.equals(latest)) return;
        latest = tail;
        if (!matching) match();
    }

    private void match() {
        matching = true;
        String frame = latest;
        long generation = interruption;
        worker.execute(() -> {
            var hits = new ArrayList<Hit>(rules.size());
            for (Rule rule : rules) {
                var matcher = rule.pattern.matcher(frame);
                int count = 0;
                String last = null;
                while (matcher.find()) {
                    if (matcher.start() == matcher.end()) continue;
                    count++;
                    last = matcher.group();
                }
                hits.add(new Hit(count, last));
            }
            host.post(() -> accept(frame, generation, hits));
        });
    }

    private void accept(String frame, long generation, List<Hit> hits) {
        if (closed) return;
        matching = false;
        var before = previous;
        previous = hits;
        if (pending >= 0) {
            // Once typing starts the echo itself may replace the prompt.
            if (position == 0 && !hits.get(pending).equals(before.get(pending)))
                reset("prompt-changed");
        } else if (before != null && generation == interruption) {
            boolean navigation = scrolled;
            for (int i = 0; i < hits.size(); i++) {
                Hit hit = hits.get(i), old = before.get(i);
                // Appending echoed input to an existing match is not a new prompt.
                if (hit.count > old.count || (hit.count == old.count && hit.count > 0 && !hit.last.startsWith(old.last))) {
                    // A TUI can redraw an answered prompt after scrolling through older output.
                    scrolled = false;
                    if (navigation && hit.equals(answered[i])) continue;
                    pending = i;
                    schedule();
                    break;
                }
            }
        }
        if (!frame.equals(latest)) match();
        else if (pending >= 0 && position == 0 && cancel == null) type();
    }

    void manualInput(boolean scroll) {
        scrolled = scroll;
        interrupt();
    }

    void interrupt() {
        reset("interrupted");
    }

    private void reset(String reason) {
        if (pending >= 0) host.event("reply-" + reason, "");
        interruption++;
        if (cancel != null) cancel.run();
        cancel = null;
        position = 0;
        pending = -1;
    }

    void close() {
        closed = true;
        reset("stopped");
        latest = null;
        previous = null;
    }

    // Fold adjacent pauses into one timer. Explicit pauses set the gap; otherwise use
    // one typing interval between actions. A leading pause extends the initial wait.
    private void schedule() {
        var sequence = rules.get(pending).reply;
        boolean done = position == sequence.steps.size();
        int pauses = done ? sequence.trailingPauses : sequence.steps.get(position).pauses();
        if (done && pauses == 0) { reset("complete"); return; }
        var random = ThreadLocalRandom.current();
        int delay = position == 0 ? random.nextInt(2000, 4001) : 0;
        if (position > 0 && pauses == 0) pauses = 1;
        for (int i = 0; i < pauses; i++) delay += random.nextInt(250, 501);
        if (position == 0) host.event("reply-scheduled", "delayMillis=" + delay);
        cancel = host.later(() -> {
            cancel = null;
            if (done) reset("complete");
            else if (position != 0 || !matching) type();
            else host.event("reply-rechecking", "");
        }, delay);
    }

    private void type() {
        if (pending < 0) return;
        Hit prompt = previous.get(pending);
        var input = rules.get(pending).reply.steps.get(position++).input();
        long generation = interruption;
        host.send(input, () -> {
            if (generation != interruption) return;
            if (position == 1) {
                answered[pending] = prompt;
                host.event("reply-submitted", "");
            }
            schedule();
        });
    }
}
