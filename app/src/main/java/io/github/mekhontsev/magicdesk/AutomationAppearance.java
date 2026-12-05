package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class AutomationAppearance {
    static DesktopAutomationResult execute(String command, JSONObject arguments) throws JSONException {
        final String scope = workspaceKey(arguments);
        if (command.equals("appearance.themes")) {
            try {
                var context = MagicDeskApplication.applicationContext();
                JSONArray themes = new JSONArray();
                for (var entry : ShellThemes.ENTRIES) themes.put(new JSONObject().put("id", entry.id())
                        .put("name", context.getString(entry.title()))
                        .put("document", ShellAppearanceJson.encode(ShellThemes.load(entry.id(), context.getAssets()::open))));
                return DesktopAutomationResult.success("ok", new JSONObject().put("themes", themes));
            } catch (java.io.IOException error) {
                return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED, error.getMessage(), false);
            }
        }
        if (command.equals("appearance.prune")) {
            try {
                var removed = AppearanceStore.pruneUnusedBundles();
                return DesktopAutomationResult.success("pruned", new JSONObject()
                        .put("removed", new JSONArray(removed.stream().sorted().toList())).put("count", removed.size()));
            } catch (java.io.IOException error) {
                return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED, error.getMessage(), false);
            }
        }
        if (command.equals("appearance.import") || command.equals("appearance.export")) {
            try { return transfer(command, arguments, scope); }
            catch (java.io.IOException error) {
                return DesktopAutomationResult.failure(DesktopAutomationErrorCode.FILE_ACCESS_FAILED,
                        ShellAccess.usefulMessage(error), false);
            }
        }
        return executeScoped(command, arguments, scope);
    }

    static String format(JSONObject arguments) throws JSONException {
        String format = arguments.has("format") ? arguments.getString("format") : "zip";
        if (!format.equals("json") && !format.equals("zip")) throw new IllegalArgumentException("Expected json or zip format");
        return format;
    }

    private static DesktopAutomationResult transfer(String command, JSONObject arguments, String scope)
            throws JSONException, java.io.IOException {
        final String format = format(arguments);
        final ShellAppearance appearance;
        final String patch;
        final long revision;
        if (scope == null) {
            var snapshot = AppearanceStore.snapshot();
            appearance = snapshot.current(); revision = snapshot.revision();
            patch = null;
        } else {
            var snapshot = AppearanceStore.snapshot(scope);
            appearance = snapshot.current(); revision = snapshot.revision(); patch = snapshot.patch();
        }
        if (command.equals("appearance.export")) {
            String directory = ShellFilePathPolicy.absolute(arguments.getString("directory")).toString();
            String name = ShellFileNamePolicy.validate(arguments.optString("name", "magicdesk-theme." + format));
            try (var target = ShellAccess.beginShellFileCreation(directory, name)) {
                try (var output = new android.os.ParcelFileDescriptor.AutoCloseOutputStream(target.open())) {
                    if (format.equals("zip")) AppearanceBundles.write(appearance, output);
                    else {
                        String document = ShellAppearanceJson.formatDocument(patch == null
                                ? ShellAppearanceJson.encode(appearance) : new JSONObject(patch));
                        output.write(document.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
                target.commit();
                return DesktopAutomationResult.success("exported", new JSONObject().put("path", target.file.absolutePath)
                        .put("format", format).put("workspaceKey", scope == null ? JSONObject.NULL : scope));
            }
        }
        String path = ShellFilePathPolicy.absolute(arguments.getString("path")).toString();
        final var file = ShellAccess.getShellFileInfo(path);
        final long limit = format.equals("zip") ? ThemeBundleLimits.DEFAULT.archiveBytes() : ShellAppearanceJson.MAX_BYTES;
        if (file == null || !file.isDirectRegularFile() || file.size > limit) {
            throw new java.io.IOException("Appearance import requires an ordinary file within its byte budget");
        }
        final String imported;
        try (var input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(ShellAccess.openVerifiedShellFile(file, "r"))) {
            if (format.equals("zip")) imported = ShellAppearanceJson.encode(AppearanceBundles.read(input)).toString();
            else imported = ShellAppearanceJson.readDocument(input);
        }
        final WorkspaceAppearance published;
        if (scope == null) {
            var value = ShellAppearanceJson.parse(imported);
            AppearanceStore.prepareAssets(value);
            published = AppearanceStore.preview(value, revision);
        } else {
            AppearanceStore.prepareAssets(scope, imported);
            published = AppearanceStore.preview(scope, imported, revision);
        }
        return DesktopAutomationResult.success("preview", state(scope, published));
    }

    static String workspaceKey(JSONObject arguments) throws JSONException {
        return arguments.has("workspaceKey") ? WorkspaceAppearance.requireScope(arguments.getString("workspaceKey")) : null;
    }

    private static DesktopAutomationResult executeScoped(String command, JSONObject arguments, String scope) throws JSONException {
        final WorkspaceAppearance published;
        switch (command) {
            case "appearance.get" -> published = AppearanceStore.state();
            case "appearance.schema" -> {
                return DesktopAutomationResult.success("ok", new JSONObject().put("schema", ShellAppearanceSchema.document()));
            }
            case "appearance.validate" -> {
                var value = resolve(arguments.getJSONObject("document").toString(), scope);
                return DesktopAutomationResult.success("valid", new JSONObject().put("document", ShellAppearanceJson.encode(value)));
            }
            case "appearance.preview" -> {
                String document = arguments.getJSONObject("document").toString();
                published = scope == null ? AppearanceStore.preview(ShellAppearanceJson.parse(document))
                        : AppearanceStore.preview(scope, document);
            }
            case "appearance.confirm" -> {
                String id = arguments.getString("previewId");
                published = scope == null ? AppearanceStore.confirm(id) : AppearanceStore.confirm(scope, id);
            }
            case "appearance.cancel" -> {
                String id = arguments.getString("previewId");
                published = scope == null ? AppearanceStore.cancel(id) : AppearanceStore.cancel(scope, id);
            }
            case "appearance.apply" -> {
                String document = arguments.getJSONObject("document").toString();
                published = scope == null ? AppearanceStore.apply(ShellAppearanceJson.parse(document))
                        : AppearanceStore.apply(scope, document);
            }
            case "appearance.preset" -> published = AppearanceStore.applyPreset(scope,
                    ShellAppearance.preset(arguments.getString("name")));
            case "appearance.reset" -> published = scope == null ? AppearanceStore.apply(ShellAppearance.defaults())
                    : AppearanceStore.removeOverride(scope);
            default -> throw new IllegalArgumentException("Unknown appearance operation");
        }
        return DesktopAutomationResult.success("ok", state(scope, published));
    }

    static ShellAppearance resolve(String document, String scope) throws JSONException {
        return scope == null ? ShellAppearanceJson.parse(document)
                : WorkspaceAppearancePatch.parse(document).resolve(AppearanceStore.current());
    }

    static JSONObject state(String scope, WorkspaceAppearance published) throws JSONException {
        JSONArray signals = new JSONArray();
        long now = System.nanoTime();
        for (var signal : AppearanceSignalSources.snapshot()) {
            boolean available = signal.sample().availableAt(now);
            signals.put(new JSONObject().put("source", signal.source().id).put("subscribers", signal.subscribers())
                    .put("available", available).put("value", available ? signal.sample().value() : JSONObject.NULL));
        }
        JSONObject result = new JSONObject().put("workspaceKey", scope == null ? JSONObject.NULL : scope)
                .put("signalSources", signals)
                .put("workspaceKeys", new JSONArray(AppearanceStore.listScopes(published)))
                .put("presets", new JSONArray().put("dark").put("light").put("contrast"));
        if (scope == null) {
            var state = published.snapshot();
            return result.put("document", ShellAppearanceJson.encode(state.current()))
                    .put("committed", ShellAppearanceJson.encode(state.committed()))
                    .put("previewId", state.previewId() == null ? JSONObject.NULL : state.previewId())
                    .put("revision", state.revision()).put("patch", JSONObject.NULL).put("committedPatch", JSONObject.NULL);
        }
        var state = published.snapshot(scope);
        return result.put("document", ShellAppearanceJson.encode(state.current()))
                .put("committed", ShellAppearanceJson.encode(state.committed()))
                .put("patch", new JSONObject(state.patch())).put("committedPatch", new JSONObject(state.committedPatch()))
                .put("previewId", state.previewId() == null ? JSONObject.NULL : state.previewId()).put("revision", state.revision());
    }
}
