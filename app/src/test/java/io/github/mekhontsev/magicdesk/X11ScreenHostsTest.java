package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class X11ScreenHostsTest {
    @Test public void refreshFollowsOnlyTheElectedDisplayAndReleasesTheListener() throws Exception {
        RuntimeSourceFixture.verify("""
                record Display(float rate, int state) {
                    static final int INVALID_DISPLAY = -1, DEFAULT_DISPLAY = 0, STATE_ON = 2;
                    float getRefreshRate() { return rate; }
                    int getState() { return state; }
                }
                static class Handler { Handler(Object ignored) {} }
                static class Looper { static Object getMainLooper() { return null; } }
                static class X11Session {
                    List<Integer> rates = new ArrayList<>();
                    void setRefreshRate(int hz, boolean primary) { rates.add(primary ? -hz : hz); }
                }
                static class Manager {
                    int listeners, samples, state = 2; float rate = 119.98f;
                    void registerDisplayListener(Object l, Handler h) { listeners++; }
                    void unregisterDisplayListener(Object l) { listeners--; }
                    Display getDisplay(int id) { samples++; return rate == 0 ? null : new Display(rate, state); }
                }
                final Manager displays = new Manager();
                X11Session screen;
                int displayId = -1, published;
                boolean primarySync;
                public static void verify() {
                    var f = new Fixture();
                    var s = new X11Session();
                    f.observe(s, -1); f.observe(s, 7);
                    f.onDisplayChanged(3);
                    check(f.displays.samples == 1, "sampled unrelated display");
                    f.onDisplayChanged(7); f.displays.rate = 90;
                    f.onDisplayChanged(7); f.displays.rate = 0; f.onDisplayRemoved(7);
                    f.displays.rate = 60; f.observe(s, 0);
                    f.displays.state = 1; f.onDisplayChanged(0);
                    f.displays.state = 2; f.onDisplayChanged(0);
                    f.observe(s, 7);
                    f.observe(s, -1); f.observe(s, -1); f.close();
                    check(f.displays.listeners == 0, "retained listener");
                    check(s.rates.equals(List.of(60,120,90,60,-60,60,-60,60)), "unexpected rates: " + s.rates);
                }
                """ + RuntimeSourceFixture.methods("X11DisplayRefresh",
                        "observe", "sample", "onDisplayChanged", "onDisplayRemoved", "close"));
    }

    @Test public void displayHandoffIsIndependentOfDpi() {
        X11ScreenHosts hosts = new X11ScreenHosts(1);
        Object first = new Object(), second = new Object();
        assertTrue(hosts.update(first, 1, 0, true));
        assertFalse(hosts.update(second, 1, 4, false));
        assertEquals(0, hosts.displayId());
        assertTrue(hosts.update(second, 1, 4, true));
        assertTrue(hosts.update(second, 1, 7, true));
        assertFalse(hosts.update(second, 1, 7, true));
        assertEquals(7, hosts.displayId());
        assertTrue(hosts.release(second));
        assertEquals(0, hosts.displayId());
        assertTrue(hosts.release(first));
        assertEquals(-1, hosts.displayId());
    }

    @Test public void translatesToolkitScaleAndExplicitUserAdjustment() {
        assertEquals(96, X11ScreenHosts.resolve(1, 100));
        assertEquals(192, X11ScreenHosts.resolve(2, 100));
        assertEquals(288, X11ScreenHosts.resolve(2, 150));
        assertEquals(96, X11ScreenHosts.resolve(2, 50));
        assertEquals(144, X11ScreenHosts.resolve(1.5, 100));
        assertEquals(125, X11ScreenHosts.resolve(HostedUiScale.resolve(208, 1541, 797), 100));
        assertEquals(187, X11ScreenHosts.resolve(HostedUiScale.resolve(208, 1541, 797), 150));
        assertEquals(24, X11ScreenHosts.resolve(0.1, 100));
        assertEquals(1536, X11ScreenHosts.resolve(Double.MAX_VALUE, 200));
        assertThrows(IllegalArgumentException.class, () -> new X11ScreenHosts(0));
        assertThrows(IllegalArgumentException.class, () -> X11ScreenHosts.resolve(Double.NaN, 100));
        assertThrows(IllegalArgumentException.class, () -> X11ScreenHosts.resolve(Double.POSITIVE_INFINITY, 100));
        assertThrows(IllegalArgumentException.class, () -> X11ScreenHosts.resolve(1, 201));
    }

    @Test public void backgroundHostDoesNotFightFocusedHost() {
        X11ScreenHosts density = new X11ScreenHosts(1);
        Object phone = new Object(), monitor = new Object();
        density.update(monitor, 1, -1, true);
        density.update(phone, 2, -1, false);
        assertEquals(96, density.resolve(100));
        density.update(phone, 2, -1, true);
        density.update(monitor, 1.5, -1, false);
        assertEquals(192, density.resolve(100));
        density.update(phone, 1, -1, false);
        assertEquals(96, density.resolve(100));
        density.release(phone);
        assertEquals(144, density.resolve(100));
        density.release(monitor);
        assertEquals(144, density.resolve(100));
    }

    @Test public void displayResolutionChangeRecalculatesTheCommonScale() {
        Object phone = new Object();
        X11ScreenHosts density = new X11ScreenHosts(HostedUiScale.resolve(520, 1216, 2498));
        assertEquals(195, density.resolve(100));
        density.update(phone, HostedUiScale.resolve(520, 1000, 1500), -1, true);
        assertEquals(160, density.resolve(100));
        density.update(phone, HostedUiScale.resolve(520, 1216, 2498), -1, true);
        assertEquals(195, density.resolve(100));
    }

    @Test public void closingOwnerRestoresFocusHistoryNotRegistrationOrder() {
        X11ScreenHosts density = new X11ScreenHosts(1);
        Object first = new Object(), second = new Object(), background = new Object();
        assertFalse(density.update(first, 1, -1, true));
        assertTrue(density.update(second, 2, -1, true));
        assertFalse(density.update(background, 3, -1, false));
        assertTrue(density.update(first, 1.5, -1, true));
        assertFalse(density.update(second, 2.5, -1, false));
        assertTrue(density.release(first));
        assertEquals(240, density.resolve(100));
        density.release(second);
        assertEquals(288, density.resolve(100));
        assertFalse(density.release(background));
        assertEquals(288, density.resolve(100));
    }
}
