package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Guest paths never become Android file paths; recipes capture immutable store identities. */
final class GuestApplicationRecords {
    static final int MAX_RECORDS = 1024;
    record Snapshot(List<DesktopApplicationRepository.Entry> entries, String error) { }

    static Snapshot parse(String text, DesktopExecBackend backend) throws Exception {
        if (text.length() > GuestCommandReply.JSON_LIMIT) throw new IllegalArgumentException("Guest catalog too large");
        JSONArray records = new JSONArray(text);
        if (records.length() > MAX_RECORDS) throw new IllegalArgumentException("Too many guest applications");
        var entries = new ArrayList<DesktopApplicationRepository.Entry>();
        var errors = new ArrayList<String>();
        var ids = new HashSet<String>();
        for (int i = 0; i < records.length(); ++i) {
            String context = "Guest record " + (i + 1);
            try {
                var record = records.getJSONObject(i);
                var environment = GuestEnvironmentCatalog.parseEntry(record.getJSONObject("environment"), backend);
                context = environment.name();
                if (record.has("error")) {
                    errors.add(environment.name() + ": " + record.getString("error"));
                    continue;
                }
                String path = record.getString("path");
                String desktopId = ApplicationIconKey.desktopId(path);
                context += ": " + desktopId;
                String id = "guest:" + environment.id() + ":" + desktopId;
                if (!ids.add(id)) continue;
                var linux = DesktopEntryFile.parseGuestApplication(record.getString("text"));
                if (linux == null) continue;
                String command = DesktopExecTemplate.expandArguments(linux.exec, DesktopLaunchArguments.empty(), linux.name, linux.icon, path);
                java.util.function.Function<GuestSessionOptions, DesktopApplicationShortcut> launch = options -> {
                    var recipe = LinuxLaunchRecipe.build(linux.name + " (" + environment.name() + ")",
                        new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, environment.store(), backend, ""),
                        "exec " + command, linux.workingDirectory, options.user(), linux.terminal ? LinuxLaunchRecipe.Presentation.TERMINAL
                                : linux.graphics != null && linux.graphics.desktop() ? LinuxLaunchRecipe.Presentation.DESKTOP
                                : LinuxLaunchRecipe.Presentation.APPLICATION, linux.graphics == null ? GraphicalProtocol.X11 : linux.graphics.protocol(), options.boot());
                    return new DesktopApplicationShortcut(recipe.name, id, recipe.exec, null, "", recipe.launchMode,
                        false, recipe.execBackend, recipe.terminal).withLiteralExec(true).withGraphics(recipe.graphics == null ? null
                                : new GraphicalLaunchOptions(recipe.graphics.protocol(), recipe.graphics.desktop(), recipe.graphics.keyboardDirectory(),
                                        linux.graphics == null ? "" : linux.graphics.startupClass(), recipe.graphics.fileEnvironment(), recipe.graphics.connectionMode()));
                };
                entries.add(new DesktopApplicationRepository.Entry(launch.apply(GuestSessionOptions.DIRECT), "/magicdesk-guest/" + backend.wireName + "/" + environment.id() + "/applications/"
                        + desktopId, null, false, linux.exec, launch, environment.name()));
            } catch (org.json.JSONException | java.io.IOException | IllegalArgumentException failure) {
                errors.add(context + ": " + failure.getMessage());
            }
        }
        return new Snapshot(List.copyOf(entries), String.join("; ", errors));
    }
    private GuestApplicationRecords() { }
}
