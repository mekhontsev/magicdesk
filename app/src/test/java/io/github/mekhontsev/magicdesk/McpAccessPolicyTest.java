package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class McpAccessPolicyTest {
    @Test public void consoleTransfersRequireFileAndCommandAccessOnEveryRequest() throws Exception {
        var args = new JSONObject().put("consoleSessionId", "selected");
        var shell = new McpAccessPolicy(Set.of("shell"));
        for (String tool : Set.of("files.upload_begin", "files.upload_chunk", "files.upload_abort",
                "files.upload_commit", "files.upload_status", "files.download_begin",
                "files.download_chunk", "files.download_finish")) {
            String grant = tool.startsWith("files.upload_") ? "files_write" : "files_read";
            var files = new McpAccessPolicy(Set.of(grant));
            assertTrue(tool, files.allows(tool));
            assertFalse(tool, shell.allows(tool, args));
            assertFalse(tool, files.allows(tool, args));
            assertTrue(tool, new McpAccessPolicy(Set.of("shell", grant)).allows(tool, args));
            assertTrue(tool, AutomationCommandCatalog.inputSchema(tool)
                    .getJSONObject("properties").has("consoleSessionId"));
        }
    }
    @Test public void borrowingAndConsumingAnApkRequireDifferentAuthority() throws Exception {
        var update = new McpAccessPolicy(Set.of("update"));
        var write = new McpAccessPolicy(Set.of("files_write"));
        var both = new McpAccessPolicy(Set.of("update", "files_write"));
        var path = new JSONObject().put("path", "/existing.apk");
        var upload = new JSONObject().put("uploadId", "transfer_1234567890");
        assertTrue(update.allows("app.update", path));
        assertFalse(update.allows("app.update", upload));
        assertEquals(McpAccessPolicy.Permission.FILES_WRITE, update.missing("app.update", upload));
        assertFalse(write.allows("app.update", upload));
        assertEquals(McpAccessPolicy.Permission.UPDATE, write.missing("app.update", upload));
        assertTrue(both.allows("app.update", upload));
        var args = new JSONObject().put("updateId", "update_id_1234567890").put("sha256", "a".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> MagicDeskAppUpdates.start(null, args, null, null));
        AutomationCommandCatalog.check("app.update", args.put("uploadId", "transfer_1234567890"));
        args.put("path", "/apk");
        assertThrows(IllegalArgumentException.class, () -> MagicDeskAppUpdates.start(null, args, null, null));
    }
    @Test public void accessibilityActivationAndExplicitLaunchAreIndependent() {
        var activation = new McpAccessPolicy(Set.of("linux_accessibility"));
        assertTrue(activation.allows("ui.prepare"));
        for (String operation : Set.of("linux.launch", "ui.inspect", "ui.perform", "dbus.call"))
            assertFalse(activation.allows(operation));
        var shell = new McpAccessPolicy(Set.of("shell"));
        assertTrue(shell.allows("linux.launch"));
        assertFalse(shell.allows("ui.prepare"));
        for (var permissions : java.util.List.of(Set.<String>of(), Set.of("input_tests"), Set.of("content")))
            assertFalse(new McpAccessPolicy(permissions).allows("ui.prepare"));
    }
    @Test public void themeFileImportRequiresControlAndFileReadTogether() {
        for (var grants : java.util.List.of(Set.<String>of(), Set.of("control"), Set.of("files_read"), Set.of("content"), Set.of("files_write"))) {
            assertFalse(new McpAccessPolicy(grants).allows("appearance.import"));
        }
        assertTrue(new McpAccessPolicy(Set.of("control", "files_read")).allows("appearance.import"));
        assertTrue(new McpAccessPolicy(Set.of("files_write")).allows("appearance.export"));
        assertFalse(new McpAccessPolicy(Set.of("control", "files_read")).allows("appearance.export"));
    }
    @Test public void appearanceSchemaAndValidationDoNotGrantMutation() {
        var observe = new McpAccessPolicy(Set.of());
        for (String name : Set.of("appearance.schema", "appearance.validate", "appearance.get", "appearance.themes")) assertTrue(observe.allows(name));
        for (String name : Set.of("appearance.preview", "appearance.confirm", "appearance.cancel", "appearance.apply", "appearance.prune")) {
            assertFalse(observe.allows(name));
            assertTrue(new McpAccessPolicy(Set.of("control")).allows(name));
        }
    }
    @Test public void externalUiContentIsNotAnUnrestrictedObservation() throws Exception {
        final McpAccessPolicy observe = new McpAccessPolicy(Set.of());
        final McpAccessPolicy input = new McpAccessPolicy(Set.of("input_tests"));
        final McpAccessPolicy content = new McpAccessPolicy(Set.of("content"));
        for (String name : Set.of("ui.inspect", "ui.wait", "ui.read_text", "graphics.inspect_window")) {
            assertFalse(observe.allows(name));
            assertFalse(input.allows(name));
            assertTrue(content.allows(name));
        }
        for (String name : Set.of("ui.perform", "input.gesture", "input.key_chord", "device.keep_awake")) {
            assertFalse(observe.allows(name));
            assertFalse(content.allows(name));
            assertTrue(input.allows(name));
        }
    }

    @Test public void revocationWhileWaitingDoesNotReturnCapturedContent() throws Exception {
        final AtomicReference<McpAccessPolicy> access = new AtomicReference<>(new McpAccessPolicy(Set.of("content")));
        final McpBackend raw = new McpBackend() {
            @Override public JSONArray listTools() { return new JSONArray(); }
            @Override public JSONArray listResources() { return new JSONArray(); }
            @Override public String readResource(String uri) { return "{}"; }
            @Override public JSONObject callTool(String name, JSONObject args) throws org.json.JSONException {
                access.set(new McpAccessPolicy(Set.of()));
                return MagicDeskMcpBackend.actionResult(DesktopAutomationResult.success("done",
                        new JSONObject().put("text", "private-test-value")));
            }
        };
        for (String name : Set.of("ui.inspect", "ui.wait", "ui.read_text", "graphics.inspect_window", "wait_for_state")) {
            access.set(new McpAccessPolicy(Set.of("content")));
            final JSONObject result = new McpAuthorizedBackend(raw, "network", access::get)
                    .callTool(name, new JSONObject().put("condition", "graphics_family_present"));
            assertFalse(result.getJSONObject("structuredContent").getBoolean("success"));
            assertFalse(result.toString().contains("private-test-value"));
        }
    }

    @Test public void everyToolHasAnExplicitPermissionAndUnknownToolsAreDenied() throws Exception {
        final McpAccessPolicy observe = new McpAccessPolicy(Set.of());
        final var all = MagicDeskMcpBackend.describeTools();
        for (int i = 0; i < all.length(); i++) {
            final var tool = all.getJSONObject(i);
            final String name = tool.getString("name");
            final String permission = McpAccessPolicy.permissionName(name);
            assertTrue(tool.getString("description").contains("Required permission: " + permission));
            assertEquals(name, "observe".equals(permission), observe.allows(name));
            assertTrue(name, new McpAccessPolicy(name.equals("appearance.import")
                    ? Set.of(permission, "files_read") : Set.of(permission)).allows(name));
        }
        final McpAccessPolicy privileged = new McpAccessPolicy(Set.of("control", "input_tests",
                "content", "files_read", "files_write", "shell", "update"));
        assertFalse(privileged.allows("console.unknown"));
        assertFalse(privileged.allows("new_action"));
        assertFalse(new McpAccessPolicy(Set.of("files_read")).allows("files.create"));
        assertFalse(new McpAccessPolicy(Set.of("files_write")).allows("console.execute"));
    }

    @Test public void permissionChangesTakeEffectWithoutChangingTheCatalog() throws Exception {
        final AtomicReference<McpAccessPolicy> access = new AtomicReference<>(new McpAccessPolicy(Set.of()));
        final McpBackend raw = new McpBackend() {
            @Override public JSONArray listTools() throws org.json.JSONException {
                return AutomationCommandCatalog.create();
            }
            @Override public JSONObject callTool(String name, JSONObject args) throws org.json.JSONException {
                return MagicDeskMcpBackend.actionResult(DesktopAutomationResult.success("executed", new JSONObject()));
            }
            @Override public JSONArray listResources() { return new JSONArray(); }
            @Override public String readResource(String uri) { return "{}"; }
        };
        final McpBackend local = new McpAuthorizedBackend(raw, "local", access::get);
        final McpBackend network = new McpAuthorizedBackend(raw, "network", () -> new McpAccessPolicy(Set.of()));
        final String catalog = local.listTools().toString();
        final JSONObject denied = local.callTool("files.create", new JSONObject()).getJSONObject("structuredContent");
        assertFalse(denied.getBoolean("success"));
        assertEquals("files_write", denied.getJSONObject("error").getJSONObject("observation").getString("requiredPermission"));
        access.set(new McpAccessPolicy(Set.of("files_write")));
        assertTrue(local.callTool("files.create", new JSONObject()).getJSONObject("structuredContent").getBoolean("success"));
        assertFalse(network.callTool("files.create", new JSONObject()).getJSONObject("structuredContent").getBoolean("success"));
        access.set(new McpAccessPolicy(Set.of()));
        assertFalse(local.callTool("files.create", new JSONObject()).getJSONObject("structuredContent").getBoolean("success"));
        assertEquals(catalog, local.listTools().toString());
        assertEquals(catalog, network.listTools().toString());
    }
}
