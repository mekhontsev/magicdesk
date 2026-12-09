package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public final class StartSearchRankingTest {
    private static StartSearchRanking query(String value) {
        return new StartSearchRanking(value, List.of());
    }

    @Test public void wholeAndWordPrefixMatchesRankBeforeSubstringsInsideWords() {
        assertEquals(StartSearchRanking.EXACT, query(" Settings ").match("settings", ""));
        assertEquals(StartSearchRanking.LABEL_PREFIX, query("set").match("Settings", ""));
        assertEquals(StartSearchRanking.LABEL_WORDS, query("set").match("Display settings", ""));
        assertEquals(StartSearchRanking.LABEL_WORDS, query("dis  set").match("Display settings", ""));
        assertEquals(StartSearchRanking.LABEL_WORDS, query("set dis").match("Display settings", ""));
        assertEquals(StartSearchRanking.LABEL_SUBSTRING, query("ttings").match("Display settings", ""));
        assertEquals(StartSearchRanking.KEYWORD_WORDS, query("wlan").match("Wi-Fi", "wifi wlan wireless"));
        assertEquals(StartSearchRanking.KEYWORD_SUBSTRING, query("lan").match("Wi-Fi", "wifi wlan wireless"));
        assertEquals(StartSearchRanking.NO_MATCH, query("dis zzz").match("Display settings", "brightness"));
        // A keyword that starts with the query is a better match than a letter inside a label word.
        assertTrue(query("b").match("Bluetooth page", "")
                < query("b").match("\u84dd\u7259", "settings bluetooth"));
        assertTrue(query("b").match("\u84dd\u7259", "settings bluetooth")
                < query("b").match("Mousepad (ubuntu)", "mousepad"));
        // A package name's last segment usually names its application; the rest only identifies it.
        assertEquals(StartSearchRanking.KEYWORD_WORDS, query("set").match("\u8bbe\u7f6e", "", "com.android.settings"));
        assertEquals(StartSearchRanking.KEYWORD_SUBSTRING, query("android").match("Files", "", "com.android.files"));
        assertEquals(StartSearchRanking.NO_MATCH, query("android").match("Files", "", ""));
        assertEquals(StartSearchRanking.NO_MATCH, query("").match("Display settings", ""));
    }

    @Test public void wordsFollowSeparatorsAndCaseChangesButKeepUnspacedScriptsWhole() {
        assertEquals(List.of("libre", "office", "writer"), StartSearchRanking.words("LibreOffice Writer"));
        assertEquals(List.of("wi", "fi"), StartSearchRanking.words("Wi‑Fi"));
        assertEquals(List.of("org", "kde", "dolphin"), StartSearchRanking.words("org.kde.dolphin"));
        assertEquals(List.of("系统设置"), StartSearchRanking.words("系统设置"));
        assertEquals(StartSearchRanking.LABEL_WORDS, query("office").match("LibreOffice", ""));
        assertEquals(StartSearchRanking.LABEL_WORDS, query("wi-fi").match("Wi‑Fi", ""));
        assertEquals(StartSearchRanking.LABEL_PREFIX, query("系统").match("系统设置", ""));
        assertEquals(StartSearchRanking.LABEL_SUBSTRING, query("设置").match("系统设置", ""));
    }

    @Test public void historyRanksEqualMatchesByTheirLatestLaunch() {
        var profile = new AppProfile(0, 5);
        var app = new AppItem(profile, "Files", "example.files", true, AppItem.FULLSCREEN_REASON_NONE,
                null, AppLaunchTarget.packageDefault("example.files"));
        var linux = new DesktopApplicationShortcut("Firefox", "firefox", "firefox", null, "",
                DesktopLaunchMode.AUTO, false, DesktopExecBackend.SHELL, false);
        var page = AndroidSettingsPages.PAGES.get(0);
        var recents = List.of(
                new RecentApplicationStore.Entry(DesktopApplicationShortcut.forApp(app), "", "", 300),
                new RecentApplicationStore.Entry(linux, "/guest/firefox.desktop", "", 200),
                new RecentApplicationStore.Entry(AndroidSettingsPages.shortcut(page, "Wi-Fi", "settings"), "", "", 100),
                new RecentApplicationStore.Entry(linux, "/guest/firefox.desktop", "", 50));
        var ranking = new StartSearchRanking("f", recents);
        var android = StartMenuEntry.app(app);
        var firefox = StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(linux, "/guest/firefox.desktop", null));
        var other = StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(linux, "/guest/other.desktop", null));
        var wifi = StartMenuEntry.setting(page, "Wi-Fi", "Android settings", "settings");
        assertEquals(300, ranking.lastUsed(android));
        assertEquals(200, ranking.lastUsed(firefox));
        assertEquals(0, ranking.lastUsed(other));
        assertEquals(100, ranking.lastUsed(wifi));

        var results = new ArrayList<StartSearchRanking.Result>();
        for (var entry : List.of(other, wifi, firefox, android)) results.add(ranking.result(entry, "", ""));
        results.sort(StartSearchRanking.ORDER);
        // "Files" and both "Firefox" entries are label prefixes: the newest launch wins among them.
        // "Wi-Fi" only matches a later word, so its launch history does not lift it above them.
        assertEquals(List.of(android, firefox, other, wifi), results.stream().map(StartSearchRanking.Result::entry).toList());
        assertEquals(StartSearchRanking.LABEL_PREFIX, ranking.result(android, "", "").rank());
        assertEquals(StartSearchRanking.LABEL_WORDS, ranking.result(wifi, "", "").rank());
        assertEquals("", StartSearchController.keywords(android));
        assertEquals("example.files", StartSearchController.packageName(android));
    }

    @Test public void aBetterMatchOutranksAMoreRecentLaunch() {
        var page = AndroidSettingsPages.PAGES.get(0);
        var shortcut = AndroidSettingsPages.shortcut(page, "Wi-Fi", "settings");
        var ranking = new StartSearchRanking("wi", List.of(new RecentApplicationStore.Entry(shortcut, "", "", 900)));
        var recent = StartMenuEntry.setting(page, "Wi-Fi", "Android settings", "settings");
        var exact = StartMenuEntry.action("Wi", StartMenuEntry.Action.SHOW_DESKTOP);
        var results = new ArrayList<>(List.of(ranking.result(recent, "", ""), ranking.result(exact, "", "")));
        results.sort(StartSearchRanking.ORDER);
        assertEquals(exact, results.get(0).entry());
    }

    @Test public void generatedLaunchRecipesAreNotSearchKeywords() {
        var recipe = new DesktopApplicationShortcut("Mousepad", "guest:mousepad",
                "env SHROOT_GUEST_LABEL=Mousepad sh -c 'set -eu; test -n \"$DISPLAY\"; exec mousepad'", null, "",
                DesktopLaunchMode.AUTO, false, DesktopExecBackend.SHELL, false).withLiteralExec(true);
        var guest = StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(
                recipe, "/guest/mousepad.desktop", null, false, "mousepad %U"));
        assertEquals(StartSearchRanking.NO_MATCH, query("dis set").match(guest.label, StartSearchController.keywords(guest)));
        assertEquals(StartSearchRanking.KEYWORD_WORDS, query("mousepad %u").match("Text editor", StartSearchController.keywords(guest)));

        var termux = new DesktopApplicationShortcut("Vi IMproved", "vim", "vim %F", null, "",
                DesktopLaunchMode.AUTO, false, DesktopExecBackend.TERMUX, true);
        var entry = StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(termux, "/termux/vim.desktop", null));
        assertEquals(StartSearchRanking.KEYWORD_WORDS, query("vim").match(entry.label, StartSearchController.keywords(entry)));
    }

    @Test public void settingsPagesAreDistinctFileLessIntents() {
        Set<String> actions = new HashSet<>();
        Set<String> keys = new HashSet<>();
        Set<Integer> labels = new HashSet<>();
        for (var page : AndroidSettingsPages.PAGES) {
            assertTrue(actions.add(page.action()));
            assertTrue(labels.add(page.label()));
            assertFalse(page.keywords().isBlank());
            assertEquals("intent:#Intent;action=" + page.action() + ";end", page.intentUri());
            var entry = StartMenuEntry.setting(page, "Same label", "Android settings", "com.android.settings");
            assertEquals(StartMenuEntry.Kind.DESKTOP_APPLICATION, entry.kind);
            assertEquals("", entry.desktopApplication.desktopFilePath);
            assertEquals("Android settings", entry.detail);
            assertEquals(page.keywords(), entry.keywords);
            assertTrue(entry.desktopApplication.shortcut.hasIntentLaunch());
            assertTrue(keys.add(DesktopAutomationUiRegistry.identitySegment(entry.stableKey())));
            assertTrue(AndroidSettingsPages.isPage(entry.desktopApplication.shortcut, ""));
            assertFalse(AndroidSettingsPages.isPage(entry.desktopApplication.shortcut, "/Desktop/wifi.desktop"));
            var launch = DesktopLaunchRequest.from(entry.desktopApplication.shortcut);
            assertEquals(AndroidLaunchSpec.Kind.INTENT, launch.androidLaunch.kind);
            assertEquals(null, launch.androidLaunch.target);
        }
        assertFalse("The Settings application already lists the general page",
                actions.contains(android.provider.Settings.ACTION_SETTINGS));
    }

    @Test public void settingsLaunchHistorySurvivesItsDesktopEntryEncoding() {
        var page = AndroidSettingsPages.PAGES.get(1);
        var recent = new RecentApplicationStore.Entry(AndroidSettingsPages.shortcut(page, "Bluetooth", "com.android.settings"), "", "", 42);
        var parsed = DesktopEntryFile.parseRecent(DesktopEntryFile.encodeRecent(recent));
        assertEquals(recent.key(), parsed.key());
        assertTrue(AndroidSettingsPages.isPage(parsed.shortcut(), parsed.sourcePath()));
        assertEquals("com.android.settings", parsed.shortcut().icon);
    }
}
