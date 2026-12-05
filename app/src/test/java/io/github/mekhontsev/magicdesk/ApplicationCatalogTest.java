package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ApplicationCatalogTest {
    @Test public void readyEmptyAndroidCatalogClearsTheDesktopButLoadingRetainsIt() throws Exception {
        RuntimeSourceFixture.verify("""
                record AppItem(String name) {}
                static class R { static class string { static final int status_no_apps=0, status_ready=1; } }
                static class Catalog {
                    boolean ready;
                    List<AppItem> apps = List.of(new AppItem("one"));
                    Catalog snapshot() { return this; }
                    Catalog android() { return this; }
                    boolean ready() { return ready; }
                    List<AppItem> androidApps(boolean freeform) { return apps; }
                }
                Catalog mApplicationCatalog = new Catalog();
                List<AppItem> mLastApps = List.of(), displayed;
                boolean isUniversalFreeformEnabled() { return true; }
                boolean isActivityUnavailable() { return false; }
                int renders;
                int getCurrentDisplayId() { return 7; }
                String getString(int id, Object... args) { return "ready"; }
                void setStatus(int id) {}
                void setStatus(String status) {}
                void renderDesktop(List<AppItem> apps) { displayed=apps; renders++; }
                public static void verify() {
                    Fixture host = new Fixture();
                    var catalog = host.mApplicationCatalog;
                    catalog.ready = true;
                    host.onApplicationsChanged();
                    check(host.displayed == catalog.apps, "initial publication did not paint the desktop");
                    catalog.ready = false;
                    catalog.apps = List.of();
                    host.onApplicationsChanged();
                    check(host.renders == 1 && host.displayed.size() == 1, "loading erased the desktop");
                    catalog.ready = true;
                    host.onApplicationsChanged();
                    check(host.renders == 2 && host.displayed.isEmpty(), "ready empty catalog left stale icons");
                    host.onApplicationsChanged();
                    check(host.renders == 2, "unchanged Android entries triggered another redraw");
                }
                """ + RuntimeSourceFixture.methods("DesktopShellActivity", "onApplicationsChanged", "renderCatalogApps"));
    }

    @Test public void mergedCatalogDeduplicatesIdentityNotLabelAndSortsDeterministically() throws Exception {
        RuntimeSourceFixture.verify("""
                record StartMenuEntry(String label, String stableKey) { }
                public static void verify() {
                    var android = new StartMenuEntry("Browser", "android|0|browser");
                    var linux = new StartMenuEntry("browser", "termux|browser");
                    var otherProfile = new StartMenuEntry("Browser", "android|10|browser");
                    var duplicate = new StartMenuEntry("stale name", "termux|browser");
                    var first = new StartMenuEntry("A", "android|0|a");
                    var source = new ArrayList<>(List.of(linux, duplicate, otherProfile, android, first));
                    var sorted = sortedUnique(source);
                    check(sorted.equals(List.of(first, android, otherProfile, linux)), "merge lost identity or order");
                    check(source.size() == 5 && source.get(0) == linux, "merge changed source");
                    source.clear();
                    check(sorted.size() == 4, "snapshot changed with source");
                    try { sorted.clear(); throw new AssertionError("mutable catalog"); }
                    catch (UnsupportedOperationException expected) { }
                }
                """ + RuntimeSourceFixture.methods("ApplicationCatalog", "sortedUnique"));
    }

    @Test public void coldStartGatesBothGridAndSearchButNotOnTermuxReadiness() throws Exception {
        final String entries = RuntimeSourceFixture.methods("StartMenuContent", "entries");
        RuntimeSourceFixture.assertOrder(entries, "!mCatalog.snapshot().android().ready()", "mHost.searchEntries");
        assertFalse(entries.contains("termux().ready()"));
        final String body = RuntimeSourceFixture.methods("StartMenuContent", "renderBody");
        var snapshot = java.util.regex.Pattern.compile("(\\w+)\\s*=\\s*mCatalog\\.snapshot\\(\\)\\.android\\(\\)")
                .matcher(body);
        assertTrue("renderBody must read the Android catalog", snapshot.find());
        RuntimeSourceFixture.assertOrder(body, snapshot.group(), "!" + snapshot.group(1) + ".ready()",
                "R.string.apps_loading", "renderSearchResults()");
    }

    @Test public void startHostsSubscribeToSharedCatalogInsteadOfOwningDiscovery() throws Exception {
        final String start = source("FullscreenStartController");
        assertTrue(start.contains("ApplicationCatalog.get(activity)"));
        assertFalse(start.contains("LauncherApps.Callback"));
        assertFalse(start.contains("ExecutorService"));
        assertTrue(RuntimeSourceFixture.methods("StartMenuContent", "prepare").contains("mCatalog.subscribe"));
        for (String method : new String[]{"pause", "release"}) {
            assertTrue(RuntimeSourceFixture.methods("StartMenuContent", method).contains("mCatalog.unsubscribe"));
        }
        assertTrue(RuntimeSourceFixture.methods("DesktopShellActivity", "renderApps").contains("mApplicationCatalog.ensureAndroid()"));
        assertFalse(RuntimeSourceFixture.methods("DesktopShellActivity", "renderApps").contains("mLauncherApps.load"));
    }

    @Test public void catalogDoesNotRequireDesktopOrPrivilegeAndAutomationSharesTermuxSource() throws Exception {
        final String catalog = source("ApplicationCatalog");
        for (String dependency : new String[]{"DesktopRuntimeBridge", "DesktopHomeRoleLease",
                "ShellAccess.require", "RuntimeCapabilities.require"}) {
            assertFalse(dependency, catalog.contains(dependency));
        }
        assertFalse(RuntimeSourceFixture.methods("ApplicationCatalog", "ensureAndroid").contains("inspectGuest"));
        assertFalse(RuntimeSourceFixture.methods("ApplicationCatalog", "inspectTermux").contains("ShellAccess"));
        assertTrue(source("DesktopEntrySource").contains("ApplicationCatalog.loadTermux"));
        final String termux = RuntimeSourceFixture.methods("ApplicationCatalog", "loadTermuxSource");
        RuntimeSourceFixture.assertOrder(termux, "inspectTermux()", "complete.publish");
        assertTrue(termux.contains("!owner.equals(termuxOwner)"));
    }

    @Test public void iconsAreOptionalCachedAndBoundWithoutRebuildingStart() throws Exception {
        final String lookup = RuntimeSourceFixture.methods("DesktopApplicationIconResolver", "resolve");
        assertTrue(lookup.contains("ApplicationIcons.cached"));
        assertFalse(lookup.contains("runBackgroundShellCommand"));
        assertFalse(lookup.contains("decodeByteArray"));
        assertFalse(source("ApplicationCatalog").contains("ApplicationIconCache"));
        assertFalse(source("ApplicationCatalog").contains("ApplicationIconBitmap"));
        assertTrue(RuntimeSourceFixture.methods("StartMenuContent", "bindIcon").contains("ApplicationIconBinding.bind"));
        assertTrue(RuntimeSourceFixture.methods("StartMenuContent", "bindIcon").contains("entry.recent.termuxPackage()"));
        assertFalse(source("ApplicationIconBinding").contains("renderBody"));
        assertTrue(RuntimeSourceFixture.methods("ApplicationIconBinding", "onViewDetachedFromWindow").contains("subscription.close()"));
        assertTrue(RuntimeSourceFixture.methods("ApplicationIconBinding", "clear").contains("removeOnAttachStateChangeListener"));
        for (String host : List.of("X11Activity", "WaylandActivity")) {
            assertTrue(RuntimeSourceFixture.methods(host, "onDestroy").contains("artwork.close()"));
            assertTrue(RuntimeSourceFixture.methods(host, "present").contains("identityRecipe"));
        }
        final String icons = source("TermuxApplicationIcons");
        assertTrue(icons.contains("decoder.execute"));
        assertFalse(icons.contains("ShellAccess"));
        assertFalse(icons.contains("DesktopRuntimeBridge"));
    }

    private static String source(String name) throws Exception {
        return Files.readString(Path.of(RuntimeSourceFixture.MAIN + name + ".java"));
    }
}
