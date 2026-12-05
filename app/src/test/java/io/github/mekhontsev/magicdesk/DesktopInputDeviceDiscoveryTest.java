package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.util.List;

import org.junit.Test;

public final class DesktopInputDeviceDiscoveryTest {
    @Test
    public void findsOnlyExternalCursorEventNodes() throws Exception {
        final String dump =
                "Input Manager State:\n"
                        + "Event Hub State:\n"
                        + "  Devices:\n"
                        + "    15: MagicDesk Mouse\n"
                        + "      Classes: CURSOR\n"
                        + "      Path: /dev/input/event13\n"
                        + "      Location: magicdesk-mouse\n"
                        + "      Identifier: bus=0x0005, vendor=0x4d44, "
                        + "product=0x0001, version=0x0001\n"
                        + "    13: ProtoArc Mouse\n"
                        + "      Classes: CURSOR | EXTERNAL\n"
                        + "      Path: /dev/input/event12\n"
                        + "      Location: dc:f0:90:67:42:3d\n"
                        + "      Identifier: bus=0x0005, vendor=0x3554, "
                        + "product=0xf605, version=0x0101\n"
                        + "Input Reader State (Nums of device: 2):\n";

        final var inventory = DesktopInputDeviceDiscovery.read(dump);
        final List<DesktopMouseDevice> mice = inventory.physicalMice;

        assertEquals(1, mice.size());
        assertEquals("/dev/input/event12", mice.get(0).path);
        assertEquals("dc:f0:90:67:42:3d", mice.get(0).location);
        assertEquals(0x3554, mice.get(0).vendorId);
        assertEquals(0xf605, mice.get(0).productId);
        assertEquals(1, inventory.virtualMice);
    }

    @Test
    public void excludesInternalKeyboards()
            throws Exception {
        final String dump =
                "Input Manager State:\n"
                        + "Event Hub State:\n"
                        + "  Devices:\n"
                        + "    18: Internal Keyboard\n"
                        + "      Classes: KEYBOARD | ALPHAKEY\n"
                        + "      Path: /dev/input/event18\n"
                        + "      Location: internal-keyboard\n"
                        + "      Identifier: bus=0x0005, vendor=0x3554, "
                        + "product=0xf603, version=0x0101\n"
                        + "    11: ProtoArc Keyboard\n"
                        + "      Classes: KEYBOARD | ALPHAKEY | EXTERNAL\n"
                        + "      Path: /dev/input/event10\n"
                        + "      Location: dc:f0:90:67:42:3d\n"
                        + "      Identifier: bus=0x0005, vendor=0x3554, "
                        + "product=0xf603, version=0x0101\n"
                        + "Input Reader State (Nums of device: 2):\n";

        final List<DesktopKeyboardDevice> physical =
                DesktopInputDeviceDiscovery.read(dump).keyboards;
        assertEquals(1, physical.size());
        assertEquals("/dev/input/event10", physical.get(0).path);
    }

    @Test(expected = java.io.IOException.class)
    public void truncatedInventoryIsNotAnEmptyDeviceList() throws Exception {
        DesktopInputDeviceDiscovery.read("Event Hub State:\n  Devices:\n");
    }

    @Test
    public void recognizesSingleAndMultiTouchIncludingDisabledViewport() throws Exception {
        final List<DesktopTouchscreenDevice> screens = DesktopInputDeviceDiscovery.read(
                InputDeviceDiscoveryFixture.TOUCHSCREENS).touchscreens();
        assertEquals(2, screens.size());
        assertEquals("/dev/input/event21", screens.get(0).path);
        assertEquals("usb-monitor", screens.get(0).location);
        assertEquals(0x1234, screens.get(0).vendorId);
        assertEquals(0x0002, screens.get(0).productId);
        assertEquals("usb-single-touch", screens.get(1).location);
    }

    @Test
    public void readerIdentityCannotBeInferredFromNamesOrAndroidIds() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS
                .replace("EventHub Devices: [ 21 22 ]", "EventHub Devices: [ 121 122 ]");
        final List<DesktopTouchscreenDevice> screens = DesktopInputDeviceDiscovery.read(dump).touchscreens();
        assertEquals(1, screens.size());
        assertEquals("usb-single-touch", screens.get(0).location);
    }

    @Test
    public void readerMustAlsoClassifyTouchscreenAsExternal() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS
                .replace("Classes: TOUCH | TOUCH_MT\n", "Classes: TOUCH | TOUCH_MT | EXTERNAL\n")
                .replace("IsExternal: true", "IsExternal: unknown");
        assertEquals(List.of(), DesktopInputDeviceDiscovery.read(dump).touchscreens());
    }

    @Test
    public void externalTouchClassAloneDoesNotImplyTouchscreen() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS
                .replace("DeviceType: TOUCH_SCREEN", "DeviceType: POINTER");
        assertEquals(List.of(), DesktopInputDeviceDiscovery.read(dump).touchscreens());
    }

    @Test
    public void externalStylusFlagIsNotExternalKeyboardOrMouse() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS
                .replace("Classes: TOUCH | EXTERNAL_STYLUS",
                        "Classes: KEYBOARD | ALPHAKEY | CURSOR | EXTERNAL_STYLUS");
        assertEquals(List.of(), DesktopInputDeviceDiscovery.read(dump).physicalMice);
        final List<DesktopKeyboardDevice> keyboards = DesktopInputDeviceDiscovery.read(dump).keyboards;
        assertEquals(1, keyboards.size());
        assertEquals("usb-monitor", keyboards.get(0).location);
    }

    @Test
    public void touchscreenNeedsAnAssociableLocation() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS
                .replace("Location: usb-single-touch", "Location:");
        final List<DesktopTouchscreenDevice> screens = DesktopInputDeviceDiscovery.read(dump).touchscreens();
        assertEquals(1, screens.size());
        assertEquals("usb-monitor", screens.get(0).location);
    }

    @Test
    public void incompleteTouchInventoryCannotReleaseExistingRoutes() {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS;
        assertThrows(IOException.class, () -> DisplayInputRoutingSession.selectPorts(
                dump.substring(0, dump.indexOf("Input Dispatcher State:"))));
    }

    @Test
    public void incompleteReaderKeepsKnownDevicesButCannotAuthorizeTouchRouting() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS;
        var devices = DesktopInputDeviceDiscovery.read(dump.substring(0, dump.indexOf("Input Dispatcher State:")));
        assertEquals(1, devices.keyboards.size());
        assertEquals(0, devices.physicalMice.size());
        assertThrows(IOException.class, devices::touchscreens);
    }

    @Test
    public void doesNotReadStaleDeviceStateAfterReaderSection() throws Exception {
        final String dump = InputDeviceDiscoveryFixture.TOUCHSCREENS + """
                  Device 128: Unknown touch device
                    EventHub Devices: [ 28 ]
                    IsExternal: true
                    DeviceType: TOUCH_SCREEN
                """;
        assertEquals(2, DesktopInputDeviceDiscovery.read(dump).touchscreens().size());
    }
}
