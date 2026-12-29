package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Main-thread owner of user opt-ins. No window, output, partial reply or PTY ID is persisted. */
final class ConsoleAutoReplies {
    private static final String RULES = "auto_reply_rules", PANES = "auto_reply_panes";
    private static ConsoleAutoReplies current;
    private final SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, TerminalReplies.Rule> rules = new LinkedHashMap<>();
    private final List<Binding> bindings = new ArrayList<>();
    private final Set<Runnable> observers = new LinkedHashSet<>();

    void observe(Runnable observer) { observers.add(observer); }
    void forget(Runnable observer) { observers.remove(observer); }
    private void changed() {
        for (var observer : List.copyOf(observers)) observer.run();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("console", Context.MODE_PRIVATE);
    }

    static boolean hasPanes(Context context) {
        return preferences(context).contains(PANES);
    }

    static void resume(Context context) {
        if (!hasPanes(context)) return;
        var owner = get(context);
        for (var binding : owner.bindings)
            if (binding.target != null && binding.channel == null) binding.start();
    }

    static ConsoleAutoReplies get(Context context) {
        if (current == null) current = new ConsoleAutoReplies(context.getApplicationContext());
        return current;
    }

    static void shutdown() {
        if (current == null) return;
        for (var binding : current.bindings) binding.stop();
        current = null;
    }

    static void ended(ConsoleTerminalSession terminal) {
        if (current == null) return;
        var local = current.find(terminal, null);
        if (local != null) current.disable(local);
    }

    static void manualInput(ConsoleTerminalSession session, String tmuxId, boolean scroll) {
        if (current == null) return;
        for (var binding : current.bindings) {
            if (binding.engine == null) continue;
            var pane = binding.target;
            if (pane == null ? binding.terminal == session
                    : pane.backend() == session.backend() && java.util.Objects.equals(pane.guest(), session.initialEnvironment)
                    && (pane.address().session().equals(tmuxId) || session.guestTmuxName != null))
                binding.engine.manualInput(scroll);
        }
    }

    static TerminalReplies.Rule decodeRule(JSONObject item) throws JSONException {
        String reply = item.getString("reply");
        // Literal rules must not acquire keystrokes from braces after an APK update.
        if (item.has("enter")) reply = reply.replace("{", "{{").replace("}", "}}")
                + (item.getBoolean("enter") ? ReplySequence.Key.ENTER.token() : "");
        return new TerminalReplies.Rule(item.getString("id"), item.getString("pattern"), new ReplySequence(reply));
    }

    static JSONObject encodeRule(TerminalReplies.Rule rule) throws JSONException {
        return new JSONObject().put("id", rule.id()).put("pattern", rule.expression())
                .put("reply", rule.reply().source);
    }

    private ConsoleAutoReplies(Context context) {
        preferences = preferences(context);
        try {
            var saved = new JSONArray(preferences.getString(RULES, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                var rule = decodeRule(saved.getJSONObject(i));
                rules.put(rule.id(), rule);
            }
            var panes = new JSONArray(preferences.getString(PANES, "[]"));
            for (int i = 0; i < panes.length(); i++) {
                var item = panes.getJSONObject(i);
                var target = TmuxReplyTarget.decode(item);
                var binding = new Binding(null, target);
                var ids = item.getJSONArray("rules");
                for (int j = 0; j < ids.length(); j++)
                    if (rules.containsKey(ids.getString(j))) binding.ids.add(ids.getString(j));
                if (!binding.ids.isEmpty() && find(null, target) == null) bindings.add(binding);
            }
        } catch (IOException | JSONException | RuntimeException invalid) {
            bindings.clear(); // Never infer a destination from incomplete settings.
            android.util.Log.w("TerminalReplies", "Cannot restore terminal rules");
        }
    }

    private void save() {
        try {
            var saved = new JSONArray();
            for (var rule : rules.values()) saved.put(encodeRule(rule));
            var panes = new JSONArray();
            for (var binding : bindings) if (binding.target != null)
                panes.put(binding.target.encode().put("rules", new JSONArray(binding.ids)));
            var editor = preferences.edit().putString(RULES, saved.toString());
            boolean lastPaneClosed = panes.length() == 0 && preferences.contains(PANES);
            if (panes.length() == 0) editor.remove(PANES);
            else editor.putString(PANES, panes.toString());
            editor.apply();
            changed();
            if (lastPaneClosed) MagicDeskRuntime.refreshSettings();
        } catch (JSONException invalid) { throw new IllegalStateException(invalid); }
    }

    List<TerminalReplies.Rule> rules() { return List.copyOf(rules.values()); }
    List<Binding> bindings() { return List.copyOf(bindings); }

    Binding find(ConsoleTerminalSession terminal, TmuxReplyTarget target) {
        for (var binding : bindings)
            if (target == null ? binding.terminal == terminal : target.equals(binding.target)) return binding;
        return null;
    }

    void put(TerminalReplies.Rule rule) {
        if (current != this) return;
        rules.put(rule.id(), rule);
        for (var binding : bindings) if (binding.ids.contains(rule.id())) binding.start();
        save();
    }

    void delete(String id) {
        if (current != this) return;
        rules.remove(id);
        for (var binding : bindings()) if (binding.ids.remove(id)) update(binding);
        save();
    }

    void enable(ConsoleTerminalSession session, TmuxReplyTarget target, String id, boolean enabled) {
        if (current != this || !session.isReady() || !rules.containsKey(id)) return;
        var binding = find(session, target);
        if (binding == null) {
            if (!enabled) return;
            binding = new Binding(target == null ? session : null, target);
            bindings.add(binding);
        }
        if (enabled) binding.ids.add(id);
        else binding.ids.remove(id);
        update(binding);
        if (target != null) save();
        else changed();
    }

    private void update(Binding binding) {
        if (binding.ids.isEmpty()) remove(binding);
        else binding.start();
    }

    private void remove(Binding binding) {
        if (bindings.remove(binding)) binding.stop();
    }

    void disable(Binding binding) {
        if (current != this) return;
        remove(binding);
        if (binding.target != null) save();
        else changed();
    }

    final class Binding implements TerminalReplies.Host {
        final ConsoleTerminalSession terminal;
        final TmuxReplyTarget target;
        private final Set<String> ids = new LinkedHashSet<>();
        private TerminalReplies engine;
        private TmuxReplyChannel channel;
        private String lastScreen;
        private boolean ready;

        Binding(ConsoleTerminalSession terminal, TmuxReplyTarget target) {
            this.terminal = terminal;
            this.target = target;
        }

        boolean enabled(String id) { return ids.contains(id); }
        boolean ready() { return ready; }
        boolean connecting() { return !ready && channel != null; }

        void retry() {
            if (current == ConsoleAutoReplies.this && bindings.contains(this)) {
                start();
                changed();
            }
        }

        private void start() {
            if (engine != null) engine.close();
            var selected = new ArrayList<TerminalReplies.Rule>();
            for (var rule : rules.values()) if (ids.contains(rule.id())) selected.add(rule);
            engine = new TerminalReplies(selected, this, CommandExecution::dispatch);
            if (target == null) {
                terminal.watchReplies(engine);
                ready = true;
                return;
            }
            if (channel != null) {
                if (lastScreen != null) engine.frame(lastScreen);
                return;
            }
            if (target.backend() == DesktopExecBackend.SHELL && !ShellAccess.isReady()) return;
            channel = new TmuxReplyChannel(target.address(), (source, text) -> post(() -> {
                if (channel == source) {
                    lastScreen = text;
                    engine.frame(text);
                    if (!ready) {
                        ready = true;
                        changed();
                    }
                }
            }));
            var client = channel;
            CommandExecution.dispatch(() -> {
                boolean ended = false;
                try {
                    var executor = new CommandExecution(MagicDeskApplication.applicationContext(), target.backend());
                    String command = target.command(executor);
                    try (var connection = executor.openStream(false)) {
                        client.run(connection, command);
                        ended = true;
                    }
                } catch (IOException | RuntimeException unavailable) {
                    // Loss of the transport is not proof the session ended.
                } finally {
                    boolean detached = ended;
                    post(() -> {
                        if (channel != client) return;
                        if (detached) disable(this);
                        else { stop(); changed(); }
                    });
                }
            });
        }

        private void stop() {
            if (terminal != null) terminal.watchReplies(null);
            if (engine != null) engine.close();
            if (channel != null) channel.close();
            ready = false;
            lastScreen = null;
            engine = null;
            channel = null;
        }

        @Override public void post(Runnable action) { main.post(action); }

        @Override public void event(String operation, String detail) {
            String destination = target == null ? "pty" : "tmux=" + target.address().session()
                    + " pane=" + target.address().pane();
            DesktopAutomationEventJournal.record("terminal", operation, true,
                    destination + (detail.isEmpty() ? "" : " " + detail));
        }

        @Override public Runnable later(Runnable action, int delayMillis) {
            main.postDelayed(action, delayMillis);
            return () -> main.removeCallbacks(action);
        }

        @Override public void send(ReplySequence.Input key, Runnable sent) {
            if (terminal != null) {
                if (!terminal.isReady()) { engine.interrupt(); return; }
                terminal.reply(key);
                sent.run();
                return;
            }
            var client = channel;
            if (client == null) { engine.interrupt(); return; }
            CommandExecution.dispatch(() -> {
                try { client.send(key); post(sent); }
                catch (IOException | RuntimeException failure) { client.close(); }
            });
        }
    }
}
