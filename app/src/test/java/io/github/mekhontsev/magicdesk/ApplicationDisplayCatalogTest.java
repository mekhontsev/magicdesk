package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

public final class ApplicationDisplayCatalogTest {
    @Test public void addingOwnershipChangesNoFrameworkEvidence() {
        var original = new DesktopDisplayInfo(9, "id", "system", "name", "overlay",
                1280, 720, 160, false, true, false, true, true);
        var owned = original.asOwned();
        assertFalse(original.owned);
        assertTrue(owned.owned && owned.secure && owned.alwaysUnlocked && owned.requiresPortableDesktop);
        assertFalse(owned.canHostDesktop);
        assertEquals(original.uniqueId, owned.uniqueId);
        assertSame(owned, owned.asOwned());
    }
    @Test public void publicInventoryRetainsOnlyConnectionIdentities() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Display {
                    static final int DEFAULT_DISPLAY = 0, FLAG_SECURE = 2;
                    int id; boolean valid = true; Display(int id) { this.id = id; }
                    boolean isValid() { return valid; } int getDisplayId() { return id; }
                    String getName() { return "display"; } int getFlags() { return FLAG_SECURE; }
                    void getRealMetrics(DisplayMetrics m) { m.widthPixels = 1920; m.heightPixels = 1080; m.densityDpi = 160; }
                }
                static class DisplayMetrics { int widthPixels, heightPixels, densityDpi; }
                static class DisplayNames { static String name(Display d) { return d.getName(); } }
                static class DisplayManager {
                    Display[] displays = { new Display(0), new Display(3) };
                    Display[] getDisplays() { return displays; }
                }
                record DesktopDisplayInfo(int id, String uniqueId, String systemName, String name,
                    String source, int width, int height, int dpi, boolean desktop, boolean portable,
                    boolean owned, boolean secure) { }
                final DisplayManager manager = new DisplayManager();
                final Map<Integer, String> identities = new HashMap<>();
                """ + RuntimeSourceFixture.methods("ApplicationDisplayCatalog", "metrics", "snapshot", "onDisplayRemoved", "onDisplayChanged") + """
                public static void verify() {
                    Fixture f = new Fixture();
                    var first = f.snapshot(); var second = f.snapshot();
                    check(first.length == 2 && first[0].source().equals("phone")
                            && first[1].source().equals("unknown"), "guessed hidden display type");
                    check(first[1].uniqueId().equals(second[1].uniqueId()), "identity changed during refresh");
                    check(!first[1].desktop() && !first[1].owned(), "invented privilege or ownership");
                    f.onDisplayChanged(3);
                    check(first[1].uniqueId().equals(f.snapshot()[1].uniqueId()), "mode change lost identity");
                    f.onDisplayRemoved(3);
                    check(!first[1].uniqueId().equals(f.snapshot()[1].uniqueId()), "reused ID kept stale address");
                    f.manager.displays[1].valid = false;
                    check(f.snapshot().length == 1 && f.identities.size() == 1, "removed display retained");
                }
                """);
    }

    @Test public void workAreaAndPublicBoundsPrecedePrivilegedLookup() throws Exception {
        RuntimeSourceFixture.verify("""
                record Rect(int left,int top,int right,int bottom) {
                    boolean isEmpty() { return left >= right || top >= bottom; }
                }
                static class DesktopRuntimeBridge {
                    static Rect area;
                    static Rect getDesktopWorkAreaBounds(int id) { return area; }
                }
                static class MagicDeskApplication { static Object applicationContext() {return null;} }
                static class ApplicationDisplayCatalog {
                    static Rect visible; static int reads;
                    static Rect logicalBounds(Object ctx,int id) { reads++;return visible; }
                }
                static class DesktopDisplayInfo { int width=300, height=400; }
                static class ShellAccess {
                    static boolean ready; static int reads;
                    static boolean isReady() { return ready; }
                    static DesktopDisplayInfo[] listDesktopDisplays() {reads++;return new DesktopDisplayInfo[]{other};}
                }
                static DesktopDisplayInfo other=new DesktopDisplayInfo();
                static class DesktopDisplayCatalog {
                    static DesktopDisplayInfo require(DesktopDisplayInfo[] displays,int id,String uid) throws IOException {
                        if(id!=7) throw new IOException("not connected");return displays[0];
                    }
                }
                public static void verify() throws Exception {
                    DesktopRuntimeBridge.area=new Rect(10,20,700,400);
                    check(getWorkAreaBounds(7)==DesktopRuntimeBridge.area && ApplicationDisplayCatalog.reads==0,
                            "active work area bypassed");
                    DesktopRuntimeBridge.area=new Rect(0,0,0,0);
                    ApplicationDisplayCatalog.visible=new Rect(0,0,800,480);
                    check(getWorkAreaBounds(7)==ApplicationDisplayCatalog.visible && ShellAccess.reads==0,
                            "visible window requires shell");
                    ApplicationDisplayCatalog.visible=null;
                    try { getWorkAreaBounds(7); throw new AssertionError("missing privilege"); } catch(IOException expected) {}
                    check(ShellAccess.reads==0,"acquired privilege");
                    ShellAccess.ready=true;
                    check(getWorkAreaBounds(7).equals(new Rect(0,0,300,400)) && ShellAccess.reads==1,
                            "wrong private display bounds");
                    try { getWorkAreaBounds(9);throw new AssertionError("replaced missing ID"); } catch(IOException expected) {}
                    other.width=0;
                    try { getWorkAreaBounds(7);throw new AssertionError("empty bounds"); } catch(IOException expected) {}
                }
                """ + RuntimeSourceFixture.methods("FloatingWindowController","getDisplayBounds","getWorkAreaBounds"));
    }

    @Test public void persistentIdentityReadsOnlyTheSystemCatalogAndRequiresTheExactLiveId() throws Exception {
        RuntimeSourceFixture.verify("""
                static class DesktopDisplayInfo {
                    int id; String uniqueId;
                    DesktopDisplayInfo(int id,String uid){this.id=id;uniqueId=uid;}
                }
                static DesktopDisplayInfo[] read() { throw new AssertionError("used connection identity"); }
                static class ShellAccess {
                    static DesktopDisplayInfo[] listDesktopDisplays() { return new DesktopDisplayInfo[]{
                        new DesktopDisplayInfo(0,"local:42"), new DesktopDisplayInfo(17,"wifi:cast"),
                        new DesktopDisplayInfo(3,"") }; }
                }
                public static void verify() throws Exception {
                    check(systemUniqueId(0).equals("local:42"), "wrong physical display");
                    check(systemUniqueId(17).equals("wifi:cast"), "nonphysical identity dropped");
                    for (int missing:new int[]{3,5}) {
                        try { systemUniqueId(missing); throw new AssertionError("invented identity"); }
                        catch (IOException expected) {}
                    }
                }
                """ + RuntimeSourceFixture.methods("DesktopDisplayCatalog","systemUniqueId","require"));
    }

    @Test public void removalDoesNotTreatAnAppInvisibleDisplayAsAlreadyRemoved() throws Exception {
        RuntimeSourceFixture.verify("""
                static class DesktopDisplayInfo {
                    int id; String uniqueId; boolean canRemove(){return true;}
                    DesktopDisplayInfo asOwned(){return this;}
                }
                static class ApplicationDisplayCatalog {
                    static DesktopDisplayInfo[] read(){return new DesktopDisplayInfo[0];}
                }
                static class ShellAccess {
                    static boolean isReady(){return false;}
                    static DesktopDisplayInfo[] listDesktopDisplays() throws IOException {throw new IOException("offline");}
                }
                static class DisplayRemovalRequests { static void validate(int id, String uid){} }
                static class SimulatedDesktopDisplayController { static boolean owns(DesktopDisplayInfo d){return false;} }
                public static void verify() throws Exception {
                    check(read().length == 0, "app-only list acquired privilege");
                    try { findForRemoval(8, "owned:8"); throw new AssertionError("false removal success"); }
                    catch (IOException expected) { check(expected.getMessage().equals("offline"), "lost catalog failure"); }
                }
                """ + RuntimeSourceFixture.methods("DesktopDisplayCatalog", "read", "readSystem", "findForRemoval"));
    }

    @Test public void publicInventoryDoesNotUseHiddenApisOrPrivilegeTransport() throws Exception {
        final String source = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "ApplicationDisplayCatalog.java"));
        for (String forbidden : new String[] {"ShellAccess", "FrameworkRuntime", "getMethod", "getField",
                "DesktopStateStore", "DesktopRuntimeBridge"}) assertFalse(forbidden, source.contains(forbidden));
        final String catalog = RuntimeSourceFixture.methods("DesktopDisplayCatalog", "read", "readSystem");
        RuntimeSourceFixture.assertOrder(catalog, "ApplicationDisplayCatalog.read()", "ShellAccess.listDesktopDisplays()");
        assertFalse(RuntimeSourceFixture.methods("StartDisplaySelector", "show").contains("ShellAccess.isReady()"));
    }
}
