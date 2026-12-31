package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public final class AutomationCommandCatalogTest {
    private static void invalid(String command, String json) throws Exception {
        JSONObject args = new JSONObject(json);
        org.junit.Assert.assertThrows(command + ": " + json, IllegalArgumentException.class,
                () -> AutomationCommandCatalog.check(command, args));
    }

    @Test public void validatesNestedShapesBeforeDispatch() throws Exception {
        invalid("sample_pixels", "{points:[{x:0,y:'1'}]}");
        invalid("sample_pixels", "{points:[{x:1}]}");
        invalid("sample_pixels", "{points:[{x:1,y:1,other:2}]}");
        invalid("graphics.start", "{protocol:x11,backend:app,name:demo,offscreen:{width:0,height:32}}");
        invalid("linux.launch", "{sessionId:a,argv:['true'],environment:{LEVEL:2}}");
        invalid("ui.inspect", "{displayId:0,selector:{}}");
        AutomationCommandCatalog.check("sample_pixels", new JSONObject("{points:[{x:1,y:0}]}"));
        AutomationCommandCatalog.check("linux.launch", new JSONObject("{sessionId:a,argv:['true'],environment:{LEVEL:'2'}}"));
        AutomationCommandCatalog.check("appearance.validate", new JSONObject("{document:{theme:{custom:[1,true]}}}"));
    }

    @Test public void validatesDeclaredSelectionRulesBeforeDispatch() throws Exception {
        invalid("open_file", "{}");
        invalid("open_file", "{path:'/dummy',uri:'content://unused'}");
        invalid("capture_screenshot", "{taskId:1,displayId:0}");
        invalid("sample_pixels", "{windowId:0,points:[]}");
        invalid("capture_screenshot", "{taskId:1,graphicsSessionId:a}");
        invalid("input.key_chord", "{keys:[A]}");
        invalid("share", "{}");
        AutomationCommandCatalog.check("capture_screenshot", new JSONObject());
        AutomationCommandCatalog.check("input.key_chord", new JSONObject("{graphicsSessionId:a,windowId:0,keys:[A]}"));
        AutomationCommandCatalog.check("share", new JSONObject("{text:a,files:['/file']}"));
    }

    @Test public void backgroundCommandsAcceptCallerOwnedReceipts() throws Exception {
        var command = new JSONObject("{sessionId:s,command:pwd,operationId:known_request_id}");
        AutomationCommandCatalog.check("console.execute", command);
        AutomationCommandCatalog.check("graphics.execute", command);
        AutomationCommandCatalog.check("guest.start",
                new JSONObject("{arguments:[exec,name],operationId:known_request_id}"));
        invalid("guest.start", "{arguments:[exec,name],operationId:1}");
    }

    @Test public void optionalRoutingDoesNotMakeAmbiguousRoutesValid() throws Exception {
        invalid("console.execute", "{sessionId:s,command:pwd,stdout:{}}");
        invalid("console.execute", "{sessionId:s,command:pwd,stdout:{terminalId:t,tmuxTarget:p}}");
        invalid("console.open", "{backend:app,linuxSessionId:s}");
        invalid("terminal.emit", "{terminalId:t,text:a,dataBase64:b}");
        invalid("tmux.emit", "{target:p}");
        invalid("dbus.release", "{sessionId:s,fd:a,subscriptionId:b}");
        AutomationCommandCatalog.check("console.execute", new JSONObject("{sessionId:s,command:pwd}"));
        AutomationCommandCatalog.check("console.execute", new JSONObject("{sessionId:s,command:pwd,stdout:{terminalId:t}}"));
        AutomationCommandCatalog.check("dbus.call", new JSONObject(
                "{sessionId:s,destination:d,path:'/',interface:i,member:m,arguments:[{type:v,value:{type:s,value:payload}}]}"));
        assertTrue(AutomationCommandCatalog.describe("guest.start").getJSONObject("annotations").getBoolean("destructiveHint"));
    }

    @Test public void publishedAndCallerOwnedSchemasCannotMutateCommandValidation() throws Exception {
        final String name = "guest.inspect";
        final JSONArray catalog = AutomationCommandCatalog.create();
        for (var schema : new JSONObject[] {tool(catalog, name).getJSONObject("inputSchema"),
                AutomationCommandCatalog.describe(name).getJSONObject("inputSchema"),
                AutomationCommandCatalog.inputSchema(name)}) {
            schema.getJSONArray("required").remove(0);
            schema.getJSONObject("properties").getJSONObject("name").put("type", "boolean");
        }
        AutomationCommandCatalog.check(name, new JSONObject().put("name", "work"));
        org.junit.Assert.assertThrows(IllegalArgumentException.class,
                () -> AutomationCommandCatalog.check(name, new JSONObject()));
        org.junit.Assert.assertThrows(IllegalArgumentException.class,
                () -> AutomationCommandCatalog.check(name, new JSONObject().put("name", true)));
    }
    @Test public void appearanceScopesAndAssetFileBoundariesAreDiscoverable() throws Exception {
        var tools = AutomationCommandCatalog.create();
        var themes = tool(tools, "appearance.themes");
        assertTrue(themes.getJSONObject("annotations").getBoolean("readOnlyHint"));
        assertTrue(new McpAccessPolicy(java.util.Set.of()).allows("appearance.themes"));
        assertTrue(dataProperties(tools, "appearance.themes").getJSONObject("themes").getJSONObject("items")
                .getJSONObject("properties").has("document"));
        for (String name : Set.of("appearance.get", "appearance.validate", "appearance.apply", "appearance.preview",
                "appearance.confirm", "appearance.cancel", "appearance.preset", "appearance.reset", "appearance.import", "appearance.export")) {
            var input = tool(tools, name).getJSONObject("inputSchema");
            assertEquals("string", input.getJSONObject("properties").getJSONObject("workspaceKey").getString("type"));
            assertFalse(input.getJSONObject("properties").has("displayId"));
            assertFalse(input.has("required") && contains(input.getJSONArray("required"), "workspaceKey"));
        }
        for (String key : Set.of("workspaceKey", "workspaceKeys", "patch", "committedPatch", "previewId", "revision")) {
            assertTrue(key, dataProperties(tools, "appearance.get").has(key));
        }
        var imports = tool(tools, "appearance.import");
        assertTrue(imports.getString("description").contains("files_read"));
        assertFalse(imports.getJSONObject("annotations").getBoolean("readOnlyHint"));
        assertTrue(contains(imports.getJSONObject("inputSchema").getJSONArray("required"), "path"));
        assertTrue(dataProperties(tools, "appearance.export").has("path"));
        assertFalse(tool(tools, "appearance.export").getJSONObject("inputSchema").getJSONObject("properties").has("overwrite"));
        assertTrue(tool(tools, "appearance.prune").getJSONObject("annotations").getBoolean("destructiveHint"));
        assertTrue(dataProperties(tools, "appearance.prune").has("removed"));
    }
    @Test public void desktopEntriesExposeDiscoveryAndIndependentPlacement() throws Exception {
        var tools = AutomationCommandCatalog.create();
        var list = tool(tools, "list_desktop_entries");
        assertTrue(list.getJSONObject("annotations").getBoolean("readOnlyHint"));
        assertEquals(McpAccessPolicy.Permission.SHELL, McpAccessPolicy.required("list_desktop_entries"));
        assertEquals(DesktopAutomationAction.LIST_DESKTOP_ENTRIES, DesktopAutomationAction.parse("list_desktop_entries"));
        var launch = tool(tools, "launch_desktop_entry").getJSONObject("inputSchema");
        assertEquals("[\"desktopPath\"]", launch.getJSONArray("required").toString());
        var input = launch.getJSONObject("properties");
        for (String key : Set.of("source", "placement", "displayId", "mode", "instance", "bounds", "files"))
            assertTrue(key, input.has(key));
        var entry = dataProperties(tools, "list_desktop_entries").getJSONObject("entries")
                .getJSONObject("items").getJSONObject("properties");
        assertTrue(entry.has("desktopPath"));
        assertTrue(entry.has("source"));
        assertTrue(dataProperties(tools, "launch_desktop_entry").has("accepted"));
    }

    @Test public void viewerUsesBuiltinLaunchAndOrdinaryTaskClose() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject launch = tool(tools, "open_builtin").getJSONObject("inputSchema");
        final JSONObject viewer = launch.getJSONObject("properties").getJSONObject("viewer");
        assertEquals("[\"builtin\"]", launch.getJSONArray("required").toString());
        assertEquals(3, viewer.getJSONObject("properties").length());
        assertTrue(viewer.getJSONObject("properties").has("sourceDisplayId"));
        assertTrue(viewer.getJSONObject("properties").has("immersive"));
        assertEquals("[\"mirror\",\"output\"]", viewer.getJSONObject("properties")
                .getJSONObject("mode").getJSONArray("enum").toString());
        assertFalse(viewer.getBoolean("additionalProperties"));
        assertEquals("[\"taskId\"]", tool(tools, "close_task").getJSONObject("inputSchema")
                .getJSONArray("required").toString());
        for (int index = 0; index < tools.length(); index++) {
            final String name = tools.getJSONObject(index).getString("name");
            assertFalse(name.equals("attach_display_viewer") || name.equals("detach_display_viewer"));
        }
        for (final String name : Set.of("list_displays", "open_builtin", "select_display_viewer")) {
            final JSONObject properties = dataProperties(tools, name).getJSONObject("presentations")
                    .getJSONObject("items").getJSONObject("properties");
            assertTrue(properties.has("id"));
            assertTrue(properties.has("taskId"));
            assertTrue(properties.has("ready"));
            assertTrue(properties.has("transport"));
            assertTrue(properties.has("immersive"));
            assertEquals("[\"output\",\"mirror\"]", properties.getJSONObject("mode").getJSONArray("enum").toString());
        }
    }

    @Test public void captureUsesExclusiveSourcesAndOneOptionalRectangle() throws Exception {
        final var tools = AutomationCommandCatalog.create();
        final var capture = tool(tools, "capture_screenshot");
        final var input = capture.getJSONObject("inputSchema");
        final var properties = input.getJSONObject("properties");
        assertEquals(10, properties.length());
        for (String option : Set.of("maxWidth", "maxHeight", "metadataOnly", "ifChangedSince", "timeoutMillis"))
            assertTrue(option, properties.has(option));
        assertTrue(properties.has("graphicsSessionId"));
        assertTrue(properties.has("windowId"));
        assertTrue(input.has("allOf"));
        assertTrue(properties.has("displayId"));
        assertTrue(properties.has("taskId"));
        assertTrue(contains(input.getJSONObject("not").getJSONArray("required"), "taskId"));
        assertTrue(contains(input.getJSONObject("not").getJSONArray("required"), "displayId"));
        assertTrue(properties.has("region"));
        assertTrue(!input.has("required") || input.getJSONArray("required").length() == 0);
        final var region = properties.getJSONObject("region");
        assertEquals(4, region.getJSONObject("properties").length());
        for (final String edge : Set.of("left", "top", "right", "bottom")) {
            assertTrue(region.getJSONObject("properties").has(edge));
            assertTrue(contains(region.getJSONArray("required"), edge));
        }
        assertEquals(4, region.getJSONArray("required").length());
        assertFalse(region.getBoolean("additionalProperties"));
        assertTrue(capture.getJSONObject("annotations").getBoolean("readOnlyHint"));
        final var output = dataProperties(tools, "capture_screenshot");
        assertTrue(output.has("sourceBounds"));
        assertTrue(output.has("displayWidth"));
        assertTrue(output.has("displayHeight"));
        assertTrue(output.has("rotation"));
        assertTrue(output.has("taskId"));
        assertTrue(output.has("taskWidth"));
        assertTrue(output.has("sourceWidth"));
    }

    @Test public void uiScopeAndFullTextAreDiscoverableWithoutDesktop() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        for (final String name : Set.of("ui.inspect", "ui.wait")) {
            final var schema = tool(tools, name).getJSONObject("inputSchema");
            final var properties = schema.getJSONObject("properties");
            assertTrue(properties.has("windowId"));
            assertTrue(properties.has("rootElementId"));
            assertTrue(properties.has("selector"));
            assertTrue(properties.has("taskId"));
            assertTrue(properties.has("displayId"));
            assertFalse(schema.optJSONArray("required") != null && schema.getJSONArray("required").toString().contains("displayId"));
            assertEquals(3, schema.getJSONArray("oneOf").length());
            assertEquals("[\"displayId\"]", schema.getJSONArray("oneOf").getJSONObject(0).getJSONArray("required").toString());
            assertEquals("[\"taskId\"]", schema.getJSONArray("oneOf").getJSONObject(1).getJSONArray("required").toString());
            assertEquals("[\"sessionId\"]", schema.getJSONArray("oneOf").getJSONObject(2).getJSONArray("required").toString());
            assertTrue(properties.has("applicationId"));
            final var result = dataProperties(tools, name);
            assertTrue(result.has("taskId"));
            assertTrue(result.has("targetAvailable"));
            assertTrue(result.has("unavailableReason"));
        }
        final var read = tool(tools, "ui.read_text");
        assertTrue(read.getJSONObject("annotations").getBoolean("readOnlyHint"));
        final var input = read.getJSONObject("inputSchema");
        assertEquals("[\"elementId\"]", input.getJSONArray("required").toString());
        assertTrue(input.getJSONObject("properties").has("offset"));
        assertTrue(input.getJSONObject("properties").has("limit"));
        final var output = read.getJSONObject("outputSchema").getJSONObject("properties")
                .getJSONObject("data").getJSONObject("properties");
        assertTrue(output.has("text"));
        assertTrue(output.has("nextOffset"));
        assertTrue(output.has("totalLength"));
    }

    @Test
    public void displayLifecycleIsSeparateFromDesktopSession() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject create = tool(tools, "create_display");
        assertEquals("boolean", create.getJSONObject("inputSchema").getJSONObject("properties")
                .getJSONObject("protectedContent").getString("type"));
        final JSONObject remove = tool(tools, "remove_display");
        assertFalse(create.getJSONObject("annotations").getBoolean("readOnlyHint"));
        assertFalse(remove.getJSONObject("annotations").getBoolean("readOnlyHint"));
        assertFalse(create.getJSONObject("inputSchema").has("required"));
        assertTrue(create.getJSONObject("inputSchema").getJSONObject("properties").has("sourceDisplayId"));
        assertTrue(create.getJSONObject("inputSchema").getJSONObject("properties").has("sourceUniqueId"));
        assertEquals("[\"displayId\",\"uniqueId\"]",
                remove.getJSONObject("inputSchema").getJSONArray("required").toString());
        assertEquals("[\"virtual\",\"overlay\"]", create.getJSONObject("inputSchema")
                .getJSONObject("properties").getJSONObject("type").getJSONArray("enum").toString());
        final JSONObject start = tool(tools, "start_desktop").getJSONObject("inputSchema")
                .getJSONObject("properties");
        assertTrue(start.has("displayId"));
        assertTrue(start.has("uniqueId"));
        final JSONArray conditions = tool(tools, "wait_for_state").getJSONObject("inputSchema")
                .getJSONObject("properties").getJSONObject("condition").getJSONArray("enum");
        assertTrue(conditions.toString().contains("\"display_present\""));
        assertTrue(conditions.toString().contains("\"display_absent\""));
        assertTrue(tool(tools, "close_desktop").getString("description")
                .contains("without removing its display"));
    }

    @Test
    public void consumingActivityResultsIsNotAdvertisedAsReadOnlyOrIdempotent()
            throws Exception {
        final JSONObject annotations = tool(AutomationCommandCatalog.create(),
                "get_intent_result").getJSONObject("annotations");
        assertFalse(annotations.getBoolean("readOnlyHint"));
        assertFalse(annotations.getBoolean("idempotentHint"));
        assertTrue(annotations.getBoolean("destructiveHint"));
    }

    @Test
    public void consoleRedirectionIsOneTypedOptionalDestination() throws Exception {
        final var execute = tool(AutomationCommandCatalog.create(), "console.execute");
        final var schema = execute.getJSONObject("inputSchema");
        assertFalse(schema.getJSONArray("required").toString().contains("stdout"));
        final var stdout = schema.getJSONObject("properties").getJSONObject("stdout");
        assertEquals("object", stdout.getString("type"));
        assertFalse(stdout.getBoolean("additionalProperties"));
        assertTrue(stdout.getJSONObject("properties").has("terminalId"));
        assertTrue(stdout.getJSONObject("properties").has("tmuxTarget"));
        assertEquals("[\"image/png\"]", stdout.getJSONObject("properties")
                .getJSONObject("mimeType").getJSONArray("enum").toString());
        assertFalse(execute.getJSONObject("annotations").getBoolean("idempotentHint"));
    }

    @Test
    public void appFunctionParametersDeclareHomogeneousArrayContract() throws Exception {
        final JSONObject parameters = tool(AutomationCommandCatalog.create(),
                "execute_app_function").getJSONObject("inputSchema")
                .getJSONObject("properties").getJSONObject("parameters");
        assertEquals("object", parameters.getString("type"));
        assertTrue(parameters.getString("description").contains("one value type"));
        assertTrue(parameters.getString("description").contains("cannot be mixed"));
    }

    @Test
    public void shareAdvertisesTheCommonContentLimit() throws Exception {
        final JSONObject files = tool(AutomationCommandCatalog.create(), "share")
                .getJSONObject("inputSchema").getJSONObject("properties")
                .getJSONObject("files");
        assertEquals(AndroidContentPayload.MAX_URI_ITEMS, files.getInt("maxItems"));
        assertEquals("string", files.getJSONObject("items").getString("type"));
    }

    @Test
    public void catalogAlwaysIncludesPrivilegedTools() throws Exception {
        final Set<String> all = names(AutomationCommandCatalog.create());
        assertTrue(all.containsAll(Set.of("get_state", "run_self_test", "cancel_self_test",
                "clipboard.read_text", "clipboard.write_text", "clipboard.open",
                "clipboard.share", "clipboard.clear", "console.execute", "terminal.open")));
    }

    @Test
    public void androidIntegrationUsesOneTypedAndRawGateway()
            throws Exception {
        final JSONArray publicTools = AutomationCommandCatalog.create();
        final Set<String> publicNames = names(publicTools);

        assertTrue(publicNames.contains("query_intent_handlers"));
        assertTrue(publicNames.contains("launch_intent"));
        assertTrue(publicNames.contains("open_uri"));
        assertTrue(publicNames.contains("open_file"));
        assertTrue(publicNames.contains("share"));
        assertTrue(publicNames.contains("list_app_actions"));
        assertTrue(publicNames.contains("invoke_app_action"));
        assertTrue(publicNames.contains("list_notifications"));
        assertTrue(publicNames.contains("invoke_notification"));
        assertTrue(publicNames.contains("get_intent_result"));
        assertTrue(publicNames.contains("search_app_functions"));
        assertTrue(publicNames.contains("execute_app_function"));
        assertTrue(publicNames.contains("launch_desktop_entry"));
        assertFalse(publicNames.contains("launch_spec"));

        assertTrue(publicNames.contains("send_broadcast"));
        assertTrue(publicNames.contains("start_service"));

        final JSONObject intentProperties = tool(
                publicTools, "launch_intent")
                .getJSONObject("inputSchema")
                .getJSONObject("properties");
        assertTrue(intentProperties.has("intentUri"));
        assertTrue(intentProperties.has("action"));
        assertTrue(intentProperties.has("dataUri"));
        assertTrue(intentProperties.has("mimeType"));
        assertTrue(intentProperties.has("component"));
        assertTrue(intentProperties.has("categories"));
        assertTrue(intentProperties.has("extras"));
        assertTrue(intentProperties.has("flagNames"));
        assertTrue(intentProperties.has("chooser"));
        assertTrue(intentProperties.has("expectResult"));

        final JSONObject openFile = tool(publicTools, "open_file")
                .getJSONObject("inputSchema");
        assertEquals(2, openFile.getJSONArray("oneOf").length());
        assertEquals("path", openFile.getJSONArray("oneOf")
                .getJSONObject(0).getJSONArray("required").getString(0));
        assertEquals("uri", openFile.getJSONArray("oneOf")
                .getJSONObject(1).getJSONArray("required").getString(0));

        final JSONObject share = tool(publicTools, "share")
                .getJSONObject("inputSchema");
        assertEquals(2, share.getJSONArray("anyOf").length());
        assertFalse(share.has("oneOf"));

        final JSONObject handlerOutput = dataProperties(
                publicTools, "query_intent_handlers");
        assertTrue(handlerOutput.has("visibilityScope"));
        assertTrue(handlerOutput.has("handlers"));
        assertTrue(handlerOutput.has("truncated"));

        final JSONObject launchOutput = dataProperties(
                publicTools, "launch_intent");
        assertTrue(launchOutput.has("authorization"));
        assertTrue(launchOutput.has("taskObserved"));
        assertTrue(launchOutput.has("taskId"));
        assertTrue(launchOutput.has("observedActivityType"));
        assertTrue(launchOutput.has("bounds"));

        final JSONObject appLaunchOutput = dataProperties(
                publicTools, "launch_app");
        assertTrue(appLaunchOutput.has("taskObserved"));
        assertTrue(appLaunchOutput.has("reused"));
        assertTrue(appLaunchOutput.has("observedMode"));

        final JSONObject resultOutput = dataProperties(
                publicTools, "get_intent_result");
        assertTrue(resultOutput.has("requestId"));
        assertTrue(resultOutput.has("state"));
        assertTrue(resultOutput.has("resultCode"));

        final JSONObject functionOutput = dataProperties(
                publicTools, "search_app_functions");
        assertTrue(functionOutput.has("functions"));
        assertTrue(functionOutput.has("count"));
        assertTrue(functionOutput.has("truncated"));
    }

    @Test
    public void invisibleAndroidOperationsRemainDeveloperOnly() {
        assertTrue(DesktopAutomationAction.SEND_BROADCAST.developerOnly);
        assertTrue(DesktopAutomationAction.START_SERVICE.developerOnly);
        assertTrue(DesktopAutomationAction.READ_CLIPBOARD_TEXT.developerOnly);
        assertTrue(DesktopAutomationAction.WRITE_CLIPBOARD_TEXT.developerOnly);
        assertTrue(DesktopAutomationAction.OPEN_CLIPBOARD_CONTENT.developerOnly);
        assertTrue(DesktopAutomationAction.SHARE_CLIPBOARD_CONTENT.developerOnly);
        assertTrue(DesktopAutomationAction.CLEAR_CLIPBOARD.developerOnly);
        assertFalse(DesktopAutomationAction.LAUNCH_INTENT.developerOnly);
        assertFalse(DesktopAutomationAction.EXECUTE_APP_FUNCTION.developerOnly);
    }

    @Test
    public void clipboardToolsAreTypedAndPrivacyGated() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject write = tool(tools, "clipboard.write_text")
                .getJSONObject("inputSchema");
        final JSONObject readOutput = dataProperties(
                tools, "clipboard.read_text");
        final JSONObject open = tool(tools, "clipboard.open")
                .getJSONObject("inputSchema");
        final JSONObject shareOutput = dataProperties(
                tools, "clipboard.share");

        assertEquals("text", write.getJSONArray("required").getString(0));
        assertTrue(write.getJSONObject("properties").has("sensitive"));
        assertTrue(readOutput.has("text"));
        assertTrue(readOutput.has("truncated"));
        assertTrue(readOutput.has("mimeTypes"));
        assertTrue(readOutput.has("sensitive"));
        assertTrue(open.getJSONObject("properties").has("displayId"));
        assertTrue(shareOutput.has("resolvedComponent"));
        assertTrue(shareOutput.has("launchIdentity"));
        assertTrue(shareOutput.has("delivery"));
        assertTrue(shareOutput.has("relay"));
    }

    @Test
    public void pointerStateUsesOptionalDisplayAndPortableOutput()
            throws Exception {
        final JSONObject tool = tool(
                AutomationCommandCatalog.create(),
                "get_pointer_state");
        final JSONObject input = tool.getJSONObject("inputSchema");
        final JSONObject output = tool.getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");

        assertTrue(input.getJSONObject("properties").has("displayId"));
        assertTrue(output.has("routingReady"));
        assertTrue(output.has("positionAvailable"));
        assertTrue(output.getJSONObject("observation").getJSONArray("type")
                .toString().contains("null"));
        assertTrue(output.getJSONObject("observation").getJSONObject("properties")
                .getJSONObject("displayId").getJSONArray("type")
                .toString().contains("null"));
        assertTrue(output.has("x"));
        assertTrue(output.has("y"));
    }

    @Test
    public void applicationPresentationToolsExposePortableScale()
            throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONArray builtins = tool(tools, "open_builtin")
                .getJSONObject("inputSchema")
                .getJSONObject("properties")
                .getJSONObject("builtin")
                .getJSONArray("enum");
        final JSONObject setInput = tool(
                tools, "set_app_presentation")
                .getJSONObject("inputSchema");
        final JSONObject output = dataProperties(
                tools, "get_app_presentation");

        assertEquals(2, setInput.getJSONArray("required").length());
        assertEquals(
                50,
                setInput.getJSONObject("properties")
                        .getJSONObject("scalePercent").getInt("minimum"));
        assertEquals(
                200,
                setInput.getJSONObject("properties")
                        .getJSONObject("scalePercent").getInt("maximum"));
        assertTrue(output.has("mode"));
        assertTrue(output.has("scalePercent"));
        for (String command : new String[]{"get_app_presentation", "set_app_presentation", "reset_app_presentation"}) {
            final JSONObject fields = dataProperties(tools, command);
            assertFalse(fields.has("activeDisplayId"));
            final JSONObject displays = fields.getJSONObject("displays");
            assertEquals("array", displays.getString("type"));
            final JSONObject item = displays.getJSONObject("items");
            for (String key : new String[]{"displayId", "displayDensityDpi", "expectedDensityDpi", "overrideDensityDpi"}) {
                assertEquals("integer", item.getJSONObject("properties").getJSONObject(key).getString("type"));
                assertTrue(contains(item.getJSONArray("required"), key));
            }
        }
        assertTrue(contains(builtins, "app_profiles"));
    }

    @Test
    public void applicationActionsRequireProfileIdentity() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        for (final String name : new String[]{"launch_app", "get_app_presentation",
                "set_app_presentation", "reset_app_presentation",
                "list_app_actions", "invoke_app_action"}) {
            final JSONObject input = tool(tools, name).getJSONObject("inputSchema");
            assertTrue(name, contains(input.getJSONArray("required"), "appIdentity"));
            assertFalse(name, input.getJSONObject("properties").has("package"));
        }
        final JSONObject stop = tool(tools, "force_stop_app").getJSONObject("inputSchema");
        assertTrue(stop.getJSONObject("properties").has("taskId"));
        assertTrue(stop.getJSONObject("properties").has("appIdentity"));
        assertEquals(2, stop.getJSONArray("oneOf").length());
    }

    @Test
    public void namesAreUniqueAndSchemasAreClosed() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final Set<String> names = new HashSet<>();
        for (int index = 0; index < tools.length(); index++) {
            final JSONObject tool = tools.getJSONObject(index);
            assertFalse(tool.getString("name").startsWith("magicdesk."));
            assertTrue(names.add(tool.getString("name")));
            assertEquals("object",
                    tool.getJSONObject("inputSchema").getString("type"));
            assertFalse(tool.getJSONObject("inputSchema")
                    .getBoolean("additionalProperties"));
            final JSONObject output = tool.getJSONObject("outputSchema");
            assertEquals("object", output.getString("type"));
            assertTrue(output.getJSONObject("properties")
                    .has("error"));
            assertEquals(tool.getString("name") + " data",
                    output.getJSONObject("properties")
                            .getJSONObject("data").getString("title"));
        }
    }

    @Test
    public void tmuxToolsExposeAvailabilityAndTypedLaunchFields()
            throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject list = tool(tools, "tmux.list")
                .getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");
        final JSONObject openInput = tool(tools, "tmux.open")
                .getJSONObject("inputSchema")
                .getJSONObject("properties");
        final JSONObject openOutput = tool(tools, "tmux.open")
                .getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");

        assertTrue(list.has("available"));
        assertTrue(list.has("sessions"));
        assertTrue(openInput.has("sessionId"));
        assertTrue(openInput.has("name"));
        assertTrue(openOutput.has("terminalId"));
        assertTrue(openOutput.has("tmuxSessionName"));
    }

    @Test public void peerOutputUsesSharedShellGrantAndNonIdempotentCatalog() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        for (String name : new String[]{"terminal.emit", "tmux.emit"}) {
            final JSONObject entry = tool(tools, name);
            final JSONObject properties = entry.getJSONObject("inputSchema").getJSONObject("properties");
            assertTrue(properties.has("text"));
            assertTrue(properties.has("dataBase64"));
            assertFalse(entry.getJSONObject("annotations").getBoolean("idempotentHint"));
            assertEquals("shell", McpAccessPolicy.permissionName(name));
            assertTrue(entry.getJSONObject("outputSchema").getJSONObject("properties")
                    .getJSONObject("data").getJSONObject("properties").has("bytesWritten"));
        }
        assertEquals("shell", McpAccessPolicy.permissionName("tmux.panes"));
        assertTrue(tool(tools, "tmux.panes").getJSONObject("annotations").getBoolean("readOnlyHint"));
    }

    @Test
    public void terminalToolsUseOpaqueIdsAndSemanticInput() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject open = tool(tools, "terminal.open")
                .getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");
        final JSONObject read = tool(tools, "terminal.read")
                .getJSONObject("inputSchema");
        final JSONObject key = tool(tools, "terminal.send_key")
                .getJSONObject("inputSchema");

        assertTrue(open.has("terminalId"));
        assertTrue(open.has("observed"));
        assertEquals("terminalId", read.getJSONArray("required").getString(0));
        assertTrue(read.getJSONObject("properties").has("scope"));
        assertEquals(2, key.getJSONArray("required").length());
        assertTrue(key.getJSONObject("properties").has("ctrl"));
        assertTrue(key.getJSONObject("properties").has("alt"));
        assertTrue(key.getJSONObject("properties").has("shift"));
    }

    @Test
    public void launchAppAcceptsOptionalInitialWindowBounds()
            throws Exception {
        final JSONObject schema = tool(
                AutomationCommandCatalog.create(), "launch_app")
                .getJSONObject("inputSchema");
        final JSONObject bounds = schema.getJSONObject("properties")
                .getJSONObject("bounds");

        assertEquals("object", bounds.getString("type"));
        assertFalse(bounds.getBoolean("additionalProperties"));
        assertEquals(4, bounds.getJSONArray("required").length());
        final JSONArray required = schema.getJSONArray("required");
        assertEquals(1, required.length());
        assertEquals("appIdentity", required.getString(0));
    }

    @Test
    public void AndroidActivityToolsExposePresentationAndResults()
            throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject launch = tool(tools, "launch_intent")
                .getJSONObject("inputSchema")
                .getJSONObject("properties");
        assertTrue(launch.has("instance"));
        assertTrue(launch.has("preferredTaskId"));
        assertTrue(launch.has("bounds"));
        for (final String name : new String[] {"launch_app", "launch_intent", "open_uri",
                "open_file", "share", "invoke_android_action", "invoke_app_action", "invoke_notification"}) {
            final JSONObject input = tool(tools, name).getJSONObject("inputSchema").getJSONObject("properties");
            assertTrue(name, input.has("placement"));
            assertTrue(name, input.has("displayId"));
        }
        final JSONObject launchResult = tool(tools, "launch_intent").getJSONObject("outputSchema")
                .getJSONObject("properties").getJSONObject("data").getJSONObject("properties");
        assertTrue(launchResult.has("accepted"));
        assertTrue(launchResult.has("nextAction"));

        final JSONObject result = tool(tools, "get_intent_result")
                .getJSONObject("inputSchema")
                .getJSONObject("properties");
        assertTrue(result.has("waitMillis"));
        assertTrue(result.has("consume"));

        final JSONObject actions = tool(tools, "list_android_actions")
                .getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");
        assertTrue(actions.has("actions"));

        final JSONObject history = tool(tools, "get_activity_history")
                .getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");
        assertTrue(history.has("launches"));
    }

    @Test
    public void rawAndManagedFullscreenPathsAreExplicit() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject raw = tool(tools, "set_window_mode");
        final JSONObject managed = tool(tools, "arrange_task");
        final var engines = tool(tools, "start_desktop").getJSONObject("inputSchema")
                .getJSONObject("properties").getJSONObject("engine").getJSONArray("enum");
        assertTrue(contains(engines, "system"));
        assertTrue(contains(engines, "magicdesk"));

        assertTrue(raw.getString("description").contains(
                "without MagicDesk fullscreen-plane ownership"));
        assertTrue(managed.getString("description").contains(
                "preserve fullscreen-plane ownership"));
        assertTrue(raw.getJSONObject("inputSchema")
                .getJSONObject("properties").has("bounds"));
        assertFalse(managed.getJSONObject("inputSchema")
                .getJSONObject("properties").has("bounds"));
        assertEquals(2, managed.getJSONObject("inputSchema")
                .getJSONArray("required").length());
        final JSONArray arrangements = managed.getJSONObject("inputSchema")
                .getJSONObject("properties").getJSONObject("arrangement")
                .getJSONArray("enum");
        for (final String arrangement : new String[]{"left", "right", "top_left",
                "top_right", "bottom_left", "bottom_right", "minimize", "maximize", "fullscreen", "restore"}) {
            assertTrue(contains(arrangements, arrangement));
        }
    }

    @Test
    public void selfTestSchemaExposesFullAndFailFastModes() throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject runTool = tool(tools, "run_self_test");
        final JSONObject schema = runTool
                .getJSONObject("inputSchema");
        final JSONArray engines = schema.getJSONObject("properties")
                .getJSONObject("engine").getJSONArray("enum");
        assertTrue(contains(engines, "system"));
        assertTrue(contains(engines, "magicdesk"));
        final JSONArray modes = schema.getJSONObject("properties")
                .getJSONObject("mode")
                .getJSONArray("enum");

        assertTrue(contains(modes, "full"));
        assertTrue(contains(modes, "fail_fast"));
        assertTrue(runTool.getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties")
                .has("lastCompletedStage"));
        final JSONObject progress = tool(tools, "get_self_test").getJSONObject("outputSchema")
                .getJSONObject("properties").getJSONObject("data").getJSONObject("properties")
                .getJSONObject("currentRun").getJSONObject("properties")
                .getJSONObject("progress").getJSONObject("properties");
        assertTrue(progress.has("stageLabel"));
        assertTrue(progress.has("lastResult"));
        assertTrue(progress.has("failed"));

        final JSONObject cancelSchema = tool(tools, "cancel_self_test")
                .getJSONObject("inputSchema");
        assertTrue(cancelSchema.getJSONObject("properties").has("runId"));
        assertEquals("runId", cancelSchema.getJSONArray("required")
                .getString(0));
    }

    @Test
    public void semanticUiAndWaitSchemasExposeStableStateFields()
            throws Exception {
        final JSONArray tools = AutomationCommandCatalog.create();
        final JSONObject invoke = tool(tools, "invoke_ui_action")
                .getJSONObject("inputSchema");
        final JSONObject wait = tool(tools, "wait_for_state")
                .getJSONObject("inputSchema");

        assertEquals(2, invoke.getJSONArray("required").length());
        assertTrue(invoke.getJSONObject("properties").has("elementId"));
        assertTrue(invoke.getJSONObject("properties").has("action"));
        assertTrue(wait.getJSONObject("properties").has("elementId"));
        assertTrue(wait.getJSONObject("properties").has("popupTitle"));
        assertTrue(wait.getJSONObject("properties").has("runId"));
        assertFalse(wait.getJSONObject("properties")
                .has("startedAfterMillis"));
        final JSONArray conditions = wait.getJSONObject("properties")
                .getJSONObject("condition").getJSONArray("enum");
        assertTrue(contains(conditions, "ui_element_state"));
        assertTrue(contains(conditions, "popup_state"));
    }

    private static Set<String> names(final JSONArray tools)
            throws Exception {
        final Set<String> result = new HashSet<>();
        for (int index = 0; index < tools.length(); index++) {
            result.add(tools.getJSONObject(index).getString("name"));
        }
        return result;
    }

    private static JSONObject tool(
            final JSONArray tools,
            final String name) throws Exception {
        for (int index = 0; index < tools.length(); index++) {
            final JSONObject tool = tools.getJSONObject(index);
            if (name.equals(tool.getString("name"))) {
                return tool;
            }
        }
        throw new AssertionError("tool not found: " + name);
    }

    private static JSONObject dataProperties(
            final JSONArray tools,
            final String name) throws Exception {
        return tool(tools, name)
                .getJSONObject("outputSchema")
                .getJSONObject("properties")
                .getJSONObject("data")
                .getJSONObject("properties");
    }

    private static boolean contains(
            final JSONArray values, final String expected) {
        for (int index = 0; index < values.length(); index++) {
            if (expected.equals(values.optString(index))) {
                return true;
            }
        }
        return false;
    }
}
