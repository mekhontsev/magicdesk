package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.Test;

public final class ShellSurfaceCornersTest {
    private static final List<String> POPUPS = List.of("CalendarPanelController", "ControlCenterController",
            "DesktopWidgetPickerController", "DisplaySwitchPanel", "NotificationCenterController",
            "ShortcutHelpController", "StartMenuContent", "TaskOverviewController", "TaskbarOverflowController",
            "TouchpadHelpContent");
    private static final List<String> MENUS = List.of("DesktopContextMenuController", "FileItemContextMenu",
            "InputMethodMenuController");
    private static final Pattern PAINT_CALL = Pattern.compile("\\b(?:rounded|interactiveRounded|UiAppearance\\.paint)\\(");
    private static final Pattern PANEL = Pattern.compile("\\bPANEL\\b");
    private static final Pattern ACCENT = Pattern.compile("\\bACCENT\\b");

    @Test public void popupsAndMenusShareTheirSurfaceOwners() throws Exception {
        for (final String name : POPUPS) {
            assertTrue(name + " paints its own popup surface", source(name).contains("popupSurface()"));
        }
        for (final String name : MENUS) {
            assertTrue(name + " paints its own menu surface", source(name).contains("menuSurface()"));
        }
        assertTrue(source("TerminalSessionsDialog").contains("UiAppearance.menu(activity)"));
        assertTrue(source("UiChoiceAdapter").contains("UiAppearance.menu(spinner.getContext())"));
        // A dialog paints the popup surface (fill, corner and edge) with a backdrop, fixed at construction.
        assertTrue(RuntimeSourceFixture.methods("UiAppearance", "popup").replaceAll("\\s+", " ")
                .contains("paint(context, UiColor.PANEL, radius(context, Corner.LARGE), UiColor.SURFACE)"));
        assertTrue("dialogs do not share the popup surface", RuntimeSourceFixture.methods("UiAppearance", "dialog")
                .replaceAll("\\s+", " ").contains("paint(root.getContext(), UiColor.PANEL, "
                        + "radius(root.getContext(), Corner.LARGE), UiColor.SURFACE, null, true)"));
        assertTrue(RuntimeSourceFixture.methods("DesktopUiFactory", "popupSurface").contains("UiAppearance.popup("));
        assertTrue(RuntimeSourceFixture.methods("DesktopUiFactory", "menuSurface").contains("UiAppearance.menu("));
    }

    @Test public void panelSurfacesNeverCarryAnAccentEdge() throws Exception {
        final List<String> accented = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of(RuntimeSourceFixture.MAIN))) {
            for (final Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                final String source = Files.readString(file);
                final Matcher call = PAINT_CALL.matcher(source);
                while (call.find()) {
                    final List<String> arguments = arguments(source, call.end());
                    if (arguments.size() < 2) continue;
                    final String edge = arguments.get(arguments.size() - 1);
                    final boolean panel = arguments.subList(0, arguments.size() - 1).stream()
                            .anyMatch(argument -> PANEL.matcher(argument).find());
                    if (panel && ACCENT.matcher(edge).find()) {
                        accented.add(file.getFileName() + ": " + String.join(", ", arguments));
                    }
                }
            }
        }
        assertEquals("accent is reserved for focus and selection", List.of(), accented);
    }

    @Test public void cornerScaleNestsItemsInsideMenusInsidePanels() throws Exception {
        final String corners = RuntimeSourceFixture.nestedClass("UiAppearance", "Corner");
        final Matcher value = Pattern.compile("(SMALL|MEDIUM|LARGE)\\((\\d+)\\)").matcher(corners);
        final List<Integer> radii = new ArrayList<>();
        while (value.find()) radii.add(Integer.valueOf(value.group(2)));
        assertEquals(3, radii.size());
        assertTrue("corner scale is not ascending: " + radii, radii.get(0) < radii.get(1) && radii.get(1) < radii.get(2));
        assertTrue(RuntimeSourceFixture.methods("UiAppearance", "popup").contains("Corner.LARGE"));
        assertTrue(RuntimeSourceFixture.methods("UiAppearance", "menu").contains("Corner.MEDIUM"));
        assertTrue(RuntimeSourceFixture.methods("DesktopUiFactory", "menuItemBackground").contains("Corner.SMALL"));
    }

    /** The top-level arguments of the call whose opening parenthesis ends at {@code start}. */
    private static List<String> arguments(final String source, final int start) {
        final List<String> arguments = new ArrayList<>();
        int depth = 0, from = start;
        for (int i = start; i < source.length(); i++) {
            final char c = source.charAt(i);
            if (c == '(') depth++;
            else if (c == ')' && depth-- == 0) {
                arguments.add(source.substring(from, i).strip());
                return arguments;
            } else if (c == ',' && depth == 0) {
                arguments.add(source.substring(from, i).strip());
                from = i + 1;
            }
        }
        return List.of();
    }

    private static String source(final String name) throws Exception {
        return Files.readString(Path.of(RuntimeSourceFixture.MAIN + name + ".java"));
    }
}
