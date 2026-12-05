package io.github.mekhontsev.magicdesk;

import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LinuxAutomationTest {
    @Test public void nativeLauncherUsesSessionOwnedBusWithoutChangingArguments() {
        String command = "exec code-oss --new-window '/tmp/a b'";
        String wrapped = LinuxAutomationEnvironment.command(command, "/bin/sh");
        assertTrue(wrapped.contains("exec \"$MAGICDESK_AUTOMATION_HELPER\" --session '/bin/sh' -c "
                + ShellCommandLine.quote(command)));
        assertFalse(wrapped.contains("exec dbus-run-session"));
        assertTrue(wrapped.endsWith("\nelse\n" + command + "\nfi\n"));
    }

    @Test public void frameDeadlineStartsAfterFirstByteIncludingTruncatedHeader() throws Exception {
        var started = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(EOFException.class, () -> LinuxBusWire.read(new DataInputStream(new ByteArrayInputStream(new byte[0])), started::incrementAndGet));
        assertEquals(0, started.get());
        assertThrows(EOFException.class, () -> LinuxBusWire.read(new DataInputStream(new ByteArrayInputStream(new byte[]{0})), started::incrementAndGet));
        assertEquals(1, started.get());
    }

    @Test public void typedValuesPreserveLargeIntegersVariantsAndUnicode() throws Exception {
        JSONObject variant = LinuxBusWire.value("v", LinuxBusWire.value("t", "18446744073709551615"));
        JSONObject structure = LinuxBusWire.value("(sv)", new JSONArray().put(LinuxBusWire.value("s", "text\n\ud83d\ude00")).put(variant));
        JSONObject request = new JSONObject().put("destination", "org.test.Service").put("path", "/test")
                .put("interface", "org.test.Service").put("member", "Echo").put("arguments", new JSONArray().put(structure));
        byte[] bytes = LinuxBusWire.request(7, 1, 0, 1000, request);
        var input = new DataInputStream(new ByteArrayInputStream(bytes));
        for (int i = 0; i < 4; ++i) input.readInt();
        for (int i = 0; i < 4; ++i) input.skipNBytes(input.readInt());
        byte[] values = input.readAllBytes();
        var payload = new ByteArrayOutputStream(); var out = new DataOutputStream(payload);
        out.writeInt(7); out.writeInt(0); out.writeInt(0);
        for (int i = 0; i < 6; ++i) out.writeInt(0);
        out.write(values);
        var framed = new ByteArrayOutputStream(); var frame = new DataOutputStream(framed);
        frame.writeInt(payload.size()); frame.write(payload.toByteArray());
        var message = LinuxBusWire.read(new DataInputStream(new ByteArrayInputStream(framed.toByteArray())));
        assertEquals(7, message.id());
        assertEquals(structure.toString(), message.data().getJSONArray("values").getJSONObject(0).toString());
    }

    @Test public void wireRejectsUnboundedFramesAndMalformedUnicode() throws Exception {
        assertThrows(IOException.class, () -> LinuxBusWire.read(new DataInputStream(new ByteArrayInputStream(new byte[]{127, 0, 0, 0}))));
        JSONObject args = new JSONObject().put("rule", "\ud800");
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 2, 0, 1000, args));
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 2, 0, 1000, new JSONObject().put("rule", "a\0b")));
        JSONObject nested = LinuxBusWire.value("s", "text");
        for (int i = 0; i < 40; ++i) nested = LinuxBusWire.value("v", nested);
        JSONObject request = new JSONObject().put("destination", "org.test.Service").put("path", "/test")
                .put("interface", "org.test.Service").put("member", "Echo").put("arguments", new JSONArray().put(nested));
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 1, 0, 1000, request));
    }

    @Test public void wireAccountsForEncodedStringsBeforeVisitingLaterArguments() throws Exception {
        int room = LinuxBusWire.LIMIT - 20;
        String text = "\u00e9".repeat(room / 2);
        assertEquals(LinuxBusWire.LIMIT, LinuxBusWire.request(1, 2, 0, 1000,
                new JSONObject().put("rule", text)).length);
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 2, 0, 1000,
                new JSONObject().put("rule", text + "a")));
        // The size violation in argv must be reported without even reading environment.
        JSONObject launch = new JSONObject().put("argv", new JSONArray().put(text).put("next"));
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 6, 0, 1000, launch));
    }

    private static JSONObject call() throws Exception {
        return new JSONObject().put("destination", "org.test.Service").put("path", "/test")
                .put("interface", "org.test.Service").put("member", "Echo");
    }

    @Test public void requestBudgetIncludesSiblingsOutsideNestedArrays() throws Exception {
        JSONObject scalar = LinuxBusWire.value("s", "");
        JSONArray children = new JSONArray();
        for (int i = 0; i < LinuxBusWire.VALUES - 2; ++i) children.put(scalar);
        JSONObject args = call().put("arguments", new JSONArray().put(LinuxBusWire.value("as", children)).put(scalar));
        LinuxBusWire.request(1, 1, 0, 1000, args);
        children.put(scalar);
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 1, 0, 1000, args));
    }

    private static LinuxBusWire.Message readArrayAndSibling(int children) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0); // Patched after writing the payload.
        for (int i = 0; i < 9; ++i) out.writeInt(0); // id, kind, bus and six empty strings
        out.writeInt(2);
        out.writeInt(2); out.writeBytes("as"); out.writeInt(children);
        for (int i = 0; i <= children; ++i) {
            out.writeInt(1); out.writeByte('s'); out.writeInt(0);
        }
        byte[] frame = bytes.toByteArray();
        java.nio.ByteBuffer.wrap(frame).putInt(frame.length - 4);
        return LinuxBusWire.read(new DataInputStream(new ByteArrayInputStream(frame)));
    }

    @Test public void responseBudgetIncludesSiblingsOutsideNestedArrays() throws Exception {
        assertEquals(2, readArrayAndSibling(LinuxBusWire.VALUES - 2).data().getJSONArray("values").length());
        assertThrows(IOException.class, () -> readArrayAndSibling(LinuxBusWire.VALUES - 1));
    }

    @Test public void depthLimitAppliesToValuesNotEmptyChildLists() throws Exception {
        JSONObject last = LinuxBusWire.value("as", new JSONArray());
        JSONObject root = last;
        for (int i = 0; i < LinuxBusWire.DEPTH; ++i) root = LinuxBusWire.value("v", root);
        JSONObject args = call().put("arguments", new JSONArray().put(root));
        LinuxBusWire.request(1, 1, 0, 1000, args);
        last.getJSONArray("value").put(LinuxBusWire.value("s", "too deep"));
        assertThrows(IOException.class, () -> LinuxBusWire.request(1, 1, 0, 1000, args));
    }

    @Test public void malformedOptionalFieldsAreNotTreatedAsAbsent() throws Exception {
        JSONObject launch = new JSONObject().put("argv", new JSONArray().put("env"));
        for (Object invalid : new Object[]{JSONObject.NULL, "ignored", new JSONArray()}) {
            launch.put("environment", invalid);
            assertThrows(org.json.JSONException.class, () -> LinuxApplicationLaunch.prepare(launch));
        }
        JSONObject args = call().put("arguments", new JSONObject());
        assertThrows(org.json.JSONException.class, () -> LinuxBusWire.request(1, 1, 0, 1000, args));
    }

    @Test public void applicationFlagsAreNeverRewritten() throws Exception {
        JSONObject args = new JSONObject().put("argv", new JSONArray().put("chromium").put("--disable-renderer-accessibility")
                .put("--disable-renderer-accessibility=1").put("--user-data-dir=/tmp/test").put("--").put("--disable-renderer-accessibility"));
        JSONObject launch = LinuxApplicationLaunch.prepare(args);
        assertEquals(args.getJSONArray("argv").toString(), launch.getJSONArray("argv").toString());
        assertEquals(0, launch.getJSONArray("environment").length());
    }

    @Test public void accessibilityEnvironmentAndContainerFlagsAreExplicit() throws Exception {
        JSONArray supplied = new JSONArray().put("flatpak").put("run").put("--env=GTK_A11Y=atspi")
                .put("org.chromium.Chromium").put("--force-renderer-accessibility");
        JSONObject args = new JSONObject().put("argv", supplied).put("environment",
                new JSONObject().put("QT_LINUX_ACCESSIBILITY_ALWAYS_ON", "1"));
        JSONObject launch = LinuxApplicationLaunch.prepare(args);
        assertEquals(supplied.toString(), launch.getJSONArray("argv").toString());
        assertEquals("QT_LINUX_ACCESSIBILITY_ALWAYS_ON=1", launch.getJSONArray("environment").getString(0));
        args.put("environment", new JSONObject().put("BAD=NAME", "x"));
        assertThrows(IllegalArgumentException.class, () -> LinuxApplicationLaunch.prepare(args));
    }

    @Test public void selectorDoesNotFabricateAndroidProperties() throws Exception {
        JSONObject criteria = new JSONObject().put("role", "push button").put("name", "Run");
        assertThrows(IllegalArgumentException.class, () -> new UiSelector(criteria));
        UiSelector selector = new UiSelector(criteria, java.util.Set.of("role", "name"));
        assertTrue(selector.matches(new JSONObject().put("role", "push button").put("name", "Run")));
        assertFalse(selector.matches(new JSONObject().put("className", "Button").put("text", "Run")));
        assertTrue(selector.couldMatchRedacted(new JSONObject().put("role", "push button").put("password", true)));
    }
}
