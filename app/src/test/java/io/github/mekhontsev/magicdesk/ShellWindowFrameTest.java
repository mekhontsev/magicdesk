package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

/** A theme's frame of Desktop windows: its JSON, bounds, inheritance and title bar layout. */
public final class ShellWindowFrameTest {
    private static final String FRAMED = """
            {"version": 7, "windowFrame": {"titleHeightDp": 32, "borderDp": 6, "radiusDp": 10,
              "title": "center", "controls": "start",
              "active": {"fill": "accent_container", "content": "on_accent_container"}}}
            """;

    @Test public void aThemeWithoutAFrameKeepsTheDefaultFrame() throws Exception {
        assertEquals(ShellWindowFrame.defaults(), ShellAppearanceJson.parse("{\"version\": 7}").windowFrame());
        assertEquals(ShellWindowFrame.defaults(), ShellAppearance.defaults().windowFrame());
    }

    @Test public void aThemeFrameRoundTripsThroughTheSchema() throws Exception {
        final ShellAppearance theme = ShellAppearanceJson.parse(FRAMED);
        final ShellWindowFrame frame = theme.windowFrame();
        assertEquals(32, frame.titleHeightDp());
        assertEquals(6, frame.borderDp());
        assertEquals(10, frame.radiusDp());
        assertEquals(ShellAppearance.Alignment.CENTER, frame.title());
        assertEquals(ShellWindowFrame.Side.START, frame.controls());
        assertEquals(new ShellWindowFrame.Paint(UiColor.ACCENT_CONTAINER, UiColor.ON_ACCENT_CONTAINER),
                frame.paint(true));
        // An omitted paint keeps the default paint of inactive windows.
        assertEquals(ShellWindowFrame.defaults().inactive(), frame.paint(false));
        final var json = ShellAppearanceJson.encode(theme);
        ShellAppearanceSchema.validate(json);
        assertEquals(theme, ShellAppearanceJson.parse(json.toString()));
    }

    @Test public void aFrameOutsideItsBoundsIsRejected() {
        for (final String frame : new String[] {
                "{\"titleHeightDp\": 20}", "{\"titleHeightDp\": 57}", "{\"titleHeightDp\": 32.5}",
                "{\"borderDp\": 2}", "{\"borderDp\": 17}", "{\"radiusDp\": -1}", "{\"radiusDp\": 17}",
                "{\"controls\": \"left\"}", "{\"title\": \"middle\"}",
                "{\"active\": {\"fill\": \"red\"}}", "{\"inactive\": {\"outline\": \"text\"}}",
                "{\"shadowDp\": 4}"}) {
            assertThrows(frame, IllegalArgumentException.class, () -> ShellAppearanceJson.parse(
                    "{\"version\": 7, \"windowFrame\": " + frame + "}"));
        }
    }

    @Test public void aWorkspacePatchChangesOnlyTheFrameFieldsItNames() throws Exception {
        final ShellAppearance global = ShellAppearanceJson.parse(FRAMED);
        final ShellAppearance workspace = WorkspaceAppearancePatch.parse(
                "{\"windowFrame\": {\"titleHeightDp\": 44}}").resolve(global);
        assertEquals(44, workspace.windowFrame().titleHeightDp());
        assertEquals(ShellWindowFrame.Side.START, workspace.windowFrame().controls());
        assertEquals(global.windowFrame().active(), workspace.windowFrame().active());
    }

    @Test public void aColorPresetKeepsTheWindowFrame() throws Exception {
        final ShellAppearance theme = ShellAppearanceJson.parse(FRAMED);
        assertEquals(theme.windowFrame(), theme.withStyle(ShellAppearance.preset("light")).windowFrame());
    }

    @Test public void aTitleBarKeepsItsTitleClearOfItsControls() {
        final ShellWindowFrame defaults = ShellWindowFrame.defaults();
        final WindowTitleLayout end = WindowTitleLayout.of(defaults, 120, 0, 10);
        assertEquals(false, end.controlsAtStart());
        assertEquals(true, end.icon());
        assertEquals(10, end.paddingStart());
        assertEquals(120, end.paddingEnd());

        final WindowTitleLayout start = WindowTitleLayout.of(frame(
                ShellAppearance.Alignment.START, ShellWindowFrame.Side.START), 120, 0, 10);
        assertEquals(true, start.controlsAtStart());
        assertEquals(120, start.paddingStart());
        assertEquals(10, start.paddingEnd());

        // A centered title stays centered on the bar, clear of the controls on either side.
        final WindowTitleLayout centered = WindowTitleLayout.of(frame(
                ShellAppearance.Alignment.CENTER, ShellWindowFrame.Side.START), 120, 0, 10);
        assertEquals(false, centered.icon());
        assertEquals(120, centered.paddingStart());
        assertEquals(120, centered.paddingEnd());
        assertEquals(ShellAppearance.Alignment.CENTER, centered.title());
    }

    @Test public void theTitleStripKeepsItsTitleClearOfBackAndCentersItOnTheStrip() {
        // Back always precedes the title, beside controls at the start or alone at the start.
        final WindowTitleLayout end = WindowTitleLayout.of(ShellWindowFrame.defaults(), 132, 44, 12);
        assertEquals(44, end.paddingStart());
        assertEquals(132, end.paddingEnd());
        final WindowTitleLayout start = WindowTitleLayout.of(frame(
                ShellAppearance.Alignment.START, ShellWindowFrame.Side.START), 132, 44, 12);
        assertEquals(176, start.paddingStart());
        assertEquals(12, start.paddingEnd());

        // A centered title clears the wider side on both, so it sits in the middle of the strip.
        assertCentered(176, WindowTitleLayout.of(frame(
                ShellAppearance.Alignment.CENTER, ShellWindowFrame.Side.START), 132, 44, 12));
        assertCentered(132, WindowTitleLayout.of(frame(
                ShellAppearance.Alignment.CENTER, ShellWindowFrame.Side.END), 132, 44, 12));
        // Without controls, a window that keeps its own caption, the title keeps clear of the edges.
        assertCentered(12, WindowTitleLayout.of(frame(
                ShellAppearance.Alignment.CENTER, ShellWindowFrame.Side.START), 0, 0, 12));
        final WindowTitleLayout bare = WindowTitleLayout.of(ShellWindowFrame.defaults(), 0, 0, 12);
        assertEquals(12, bare.paddingStart());
        assertEquals(12, bare.paddingEnd());
    }

    @Test public void titleBarControlsTakeTheTitleBarContentColor() throws Exception {
        // Panel button styles tint their symbols; the frame's active and inactive content must win.
        final String frame = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "WindowFrameActivity.java"));
        assertTrue(frame.contains("UiAppearance.componentContent(button, content)"));
        for (final String control : new String[] {"mMinimize", "mMaximize", "mClose"}) {
            assertTrue(control, frame.contains("paintControl(" + control + ", "));
        }
        final String strip = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "DesktopTitleBand.java"));
        assertTrue(strip.contains("UiAppearance.componentContent(control.view(), content)"));
        assertTrue(strip.contains("UiColor content = task.active() ? UiColor.TEXT : UiColor.MUTED"));
    }

    private static void assertCentered(final int padding, final WindowTitleLayout layout) {
        assertEquals(padding, layout.paddingStart());
        assertEquals(padding, layout.paddingEnd());
    }

    private static ShellWindowFrame frame(final ShellAppearance.Alignment title,
            final ShellWindowFrame.Side controls) {
        final ShellWindowFrame defaults = ShellWindowFrame.defaults();
        return new ShellWindowFrame(32, 8, 0, title, controls, defaults.active(), defaults.inactive());
    }
}
