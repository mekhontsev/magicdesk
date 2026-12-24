package io.github.mekhontsev.magicdesk;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.ArrayList;

/** Catalogs belong to their captured executor; equal environment names are not interchangeable. */
final class GuestEnvironmentCatalog {
    record Entry(String name, String id, String source, String store, DesktopExecBackend backend) {
        @Override public String toString() { return name; }
        String label(Context context) { return name + " (" + context.getString(backend.title()) + ")"; }
    }

    /** Captured by the terminal. Helpers must use the same account, never start another init. */
    record Account(Entry entry, String user) {
        Account { user = GuestSessionOptions.account(user); }

        String login(boolean boot) {
            return login(boot, null);
        }

        String login(boolean boot, String usbProvider) {
            String extra = usbProvider == null ? "" : " --usb-provider " + ShellCommandLine.quote(usbProvider);
            if (!boot) return (user.isEmpty() ? storeCommand(entry, "login") : storeCommand(entry, "login", "--user", user)) + extra;
            var plan = new GuestLaunchPlan(new GuestEnvironment(entry.store(), "", user, true), "", List.of());
            return plan.invocation(entry.backend().shrootCli(), extra, true);
        }

        String exec(String... arguments) {
            if (user.isEmpty()) return storeCommand(entry, "exec", arguments);
            var args = new ArrayList<>(List.of("--user", user));
            args.addAll(List.of(arguments));
            return storeCommand(entry, "exec", args.toArray(String[]::new));
        }
    }
    interface Loaded { void complete(List<Entry> entries, Throwable error); }

    static String command(String... arguments) {
        return shroot("", arguments);
    }

    static String shroot(String library, String... arguments) {
        return commandIn(List.of(GuestLaunchPlan.TOOL), library, arguments);
    }

    static String android(String library, String... arguments) {
        return commandIn(List.of("magicdesk", "linux"), library, arguments);
    }

    private static String commandIn(List<String> tool, String library, String[] arguments) {
        var words = new ArrayList<>(tool);
        // SHROOT_LIBRARY selects a default, which may legitimately not exist yet.
        if (!library.isEmpty()) {
            words.add("--library");
            words.add(GuestEnvironment.absolute(library, "environment library"));
        }
        words.addAll(List.of(arguments));
        return ShellCommandLine.words(words);
    }

    static List<Entry> parse(String json, DesktopExecBackend backend) throws IOException, JSONException {
        JSONArray items = new JSONArray(json);
        if (items.length() > 1024) throw new IOException("Too many guest environments");
        var result = new ArrayList<Entry>();
        for (int i = 0; i < items.length(); ++i) {
            result.add(parseEntry(items.getJSONObject(i), backend));
        }
        return List.copyOf(result);
    }

    static Entry parseEntry(JSONObject item, DesktopExecBackend backend) throws IOException, JSONException {
        String name = item.getString("name"), id = item.getString("id");
        GuestEnvironmentLibrary.validateName(name);
        if (!java.util.UUID.fromString(id).toString().equals(id)) throw new IOException("Invalid guest identity");
        return new Entry(name, id, item.getString("source"),
                GuestEnvironment.absolute(item.getString("store"), "environment store"), backend);
    }

    static Closeable load(Context context, Loaded loaded) {
        var resources = new OperationResources();
        var backends = new ArrayList<>(List.of(DesktopExecBackend.APP));
        if (ShellAccess.isReady()) backends.add(DesktopExecBackend.SHELL);
        var endpoint = TermuxIntegration.inspect(context);
        if (endpoint.available()) backends.add(DesktopExecBackend.TERMUX);
        loadNext(context, backends.iterator(), endpoint, resources, new ArrayList<>(), null, loaded);
        return resources;
    }

    private static void loadNext(Context context, java.util.Iterator<DesktopExecBackend> pending,
            TermuxIntegration.Endpoint endpoint, OperationResources resources, List<Entry> entries, Throwable firstError, Loaded loaded) {
        if (resources.isClosed()) return;
        if (!pending.hasNext()) { loaded.complete(List.copyOf(entries), firstError); return; }
        var slot = resources.reserve();
        Loaded next = (items, error) -> {
            entries.addAll(items);
            loadNext(context, pending, endpoint, resources, entries, firstError == null ? error : firstError, loaded);
        };
        try { slot.attach(load(context, pending.next(), endpoint, true, next)); }
        catch (RuntimeException error) { next.complete(List.of(), error); }
    }

    static Closeable load(Context context, DesktopExecBackend backend, TermuxIntegration.Endpoint endpoint, Loaded loaded) {
        return load(context, backend, endpoint, false, loaded);
    }

    private static Closeable load(Context context, DesktopExecBackend backend, TermuxIntegration.Endpoint endpoint,
            boolean optional, Loaded loaded) {
        if (backend == DesktopExecBackend.TERMUX) {
            var request = TermuxIntegration.runBackgroundShellCommandForResult(context, endpoint,
                    (optional ? "command -v shroot >/dev/null 2>&1 || { echo '[]'; exit 0; }; " : "")
                            + "exec shroot list", "Shroot catalog", endpoint.homeDirectory, 15_000,
                    (result, failure) -> {
                        if (failure != null || result == null || !result.success()) {
                            loaded.complete(List.of(), failure != null ? failure : new IOException(
                                    result == null ? "No Termux catalog result" : result.usefulMessage()));
                        } else deliver(result.stdout, backend, loaded);
                    });
            return () -> TermuxCommandResultReceiver.cancel(request);
        }
        return load(new CommandExecution(context, backend), loaded);
    }

    static Closeable load(CommandExecution execution, Loaded loaded) {
        return execution.start(command("list"), "", "Guest catalog", null,
                (code, output, error) -> {
                    if (error != null || code != 0) loaded.complete(List.of(), error != null ? error : new IOException(output));
                    else deliver(output, execution.backend, loaded);
                });
    }

    private static void deliver(String output, DesktopExecBackend backend, Loaded loaded) {
        List<Entry> entries;
        try { entries = parse(output, backend); }
        catch (Exception failure) { loaded.complete(List.of(), failure); return; }
        loaded.complete(entries, null);
    }

    static String storeCommand(Entry entry, String operation, String... args) {
        var words = new ArrayList<>(List.of(GuestLaunchPlan.TOOL, operation, entry.store()));
        words.addAll(List.of(args));
        return ShellCommandLine.words(words);
    }

    private GuestEnvironmentCatalog() { }
}
