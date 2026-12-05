package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ExternalDisplayControllerTest {
    @Test public void incompleteBinderPayloadIsNotAnAuthoritativeInventory() throws Exception {
        RuntimeSourceFixture.verify("""
                record DesktopDisplayInfo(int id) { boolean isDefaultDisplay() { return id == 0; } }
                static class RemoteException extends Exception {}
                static DesktopDisplayInfo[] payload;
                static class Service {
                    DesktopDisplayInfo[] listDesktopDisplays() throws RemoteException { return payload; }
                }
                static Service requireService() { return new Service(); }
                static void handleServiceFailure(Throwable e) { throw new AssertionError("not a transport failure"); }
                static String usefulMessage(Throwable e) { return e.toString(); }
                public static void verify() throws Exception {
                    var phone = new DesktopDisplayInfo(0);
                    var other = new DesktopDisplayInfo(7);
                    for (DesktopDisplayInfo[] incomplete : Arrays.asList(null, new DesktopDisplayInfo[0],
                            new DesktopDisplayInfo[]{other}, new DesktopDisplayInfo[]{phone,null})) {
                        payload = incomplete;
                        try { listDesktopDisplays(); throw new AssertionError("accepted incomplete inventory"); }
                        catch (IOException expected) {}
                    }
                    payload = new DesktopDisplayInfo[]{other,phone};
                    check(listDesktopDisplays() == payload, "complete inventory rejected");
                }
                """ + RuntimeSourceFixture.topLevelMethods("ShellAccess", "listDesktopDisplays"));
    }

    @Test public void unavailableInventoryCannotAuthorizeDisplayLossOrOverlayCreation() throws Exception {
        RuntimeSourceFixture.verify("""
                record DesktopDisplayInfo(int id, String source, String uniqueId) {
                    DesktopDisplayInfo(int id, String source){this(id, source, "id:" + id);}
                }
                static class ShellAccess {
                    static DesktopDisplayInfo[] displays;
                    static DesktopDisplayInfo[] listDesktopDisplays() throws IOException {
                        if (displays == null) throw new IOException("service lost");
                        return displays;
                    }
                }
                interface Probe { void read() throws Exception; }
                static void unavailable(Probe probe) throws Exception {
                    try { probe.read(); }
                    catch (IOException expected) { check(expected.getMessage().contains("service lost"), "lost cause"); return; }
                    throw new AssertionError("service failure was reported as display absence");
                }
                public static void verify() throws Exception {
                    unavailable(() -> displayExists(7)); unavailable(() -> findOverlayDisplayId());
                    ShellAccess.displays = new DesktopDisplayInfo[]{new DesktopDisplayInfo(0, "phone"),
                            new DesktopDisplayInfo(7, "virtual"), new DesktopDisplayInfo(9, "overlay")};
                    check(displayExists(0) && displayExists(7) && !displayExists(8), "incorrect presence");
                    check(findOverlayDisplayId() == 9 && findWirelessDisplayId() == -1, "incorrect type");
                    ShellAccess.displays = new DesktopDisplayInfo[]{new DesktopDisplayInfo(8, "wired", "HDMI-B"),
                            new DesktopDisplayInfo(12, "wired", "HDMI-A")};
                    check(findWiredDisplay("HDMI-A") == 12, "picked a different cable after reconnect");
                    check(findWiredDisplay("lost") == -1, "substituted a disconnected display");
                }
                """ + RuntimeSourceFixture.methods("ExternalDisplayController", "displayExists",
                        "findOverlayDisplayId", "findWirelessDisplayId", "findWiredDisplay", "findSource"));
    }
}
