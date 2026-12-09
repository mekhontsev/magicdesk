# Control Center

The Desktop tray (`status` component, see [Native appearance](appearance.md)) ends
with the Control Center button, which opens a panel centered on the button with
switches, sliders and detail pages; the Wi-Fi, Bluetooth, mobile network, volume, battery
and display pages open from its tiles and links and lead back to the main page.
The button, or the Control Center shortcut, closes the panel from any of these pages.

Each tray icon opens its own page as a standalone panel centered on the icon:
network opens Wi-Fi, signal the mobile network, then Bluetooth, sound and battery.
These panels have no way back to the main page; the same icon closes its panel and
another icon replaces it. A top bar drops the panel down, a bottom bar opens it
upward and a side bar opens it sideways; near either end of the panel area the panel
stops a small gap inside it. Scrolling over the volume icon changes the volume
without opening a panel.

Right-clicking or long-pressing a tray icon opens its menu: its switch, its Android
settings and **Move to hidden icons**. Hidden icons collect behind the arrow button
at the start of the tray, whose panel lists them; each opens its own page from
there, and its menu offers **Show in taskbar**. The choice is an app-private
preference of the tray, kept across themes and Desktop sessions.

Tray icons of Linux applications sit between the arrow button and Android's
indicators. They behave as on Linux desktops: a click activates the application or
opens its menu, and right-click shows the menu the application provides, followed by
the same hidden-icons choice. See [Linux appearance](linux-appearance.md#tray-icons).

Long lists collapse: Wi-Fi shows known networks and folds the rest into **Other
networks**, which starts open only when no known network is in range; Bluetooth
shows connected devices first and folds devices beyond the first few into **More
devices**. A group's open or closed state lasts while that Desktop runs.

## Contents

| Control | Observation | Change (privileged service) | Change (User mode) |
| --- | --- | --- | --- |
| Wi-Fi | default-network callback, Wi-Fi state broadcast | `WifiManager.setWifiEnabled`; saved networks connect from the list | Android Internet panel |
| Bluetooth | adapter state broadcast | `BluetoothAdapter.enable/disable`; paired devices connect or disconnect from the list | Android Bluetooth settings |
| Mobile data | `TelephonyCallback` | `TelephonyManager.setDataEnabledForReason(USER)` | Android Internet panel |
| Airplane mode | airplane-mode broadcast | `ConnectivityManager.setAirplaneMode` | Android wireless settings |
| Do not disturb | interruption-filter broadcast | notification listener, otherwise `NotificationManager.setInterruptionFilter` with Shell's `MANAGE_NOTIFICATIONS` | notification listener or policy access |
| Flashlight | `CameraManager.TorchCallback` | `CameraManager.setTorchMode` | same |
| Auto-rotate | settings observer | `Settings.System.ACCELEROMETER_ROTATION` | same when *Modify system settings* is granted |
| Dark mode | configuration change | `UiModeManager` night mode | Android display settings |
| Battery saver | power-save broadcast | `PowerManager.setPowerSaveModeEnabled` | Android battery saver settings |
| Brightness | settings observer | `DisplayManager` float brightness of the built-in display | `Settings.System.SCREEN_BRIGHTNESS` when *Modify system settings* is granted |
| Volume | volume broadcasts | `AudioManager` | same |

Every member used is AOSP public API or `@SystemApi` granted to the Shell
package; there are no vendor settings keys and no parsing of command output. The
privileged half lives in `PrivilegedSystemControls`, reached through
`IShellCommandService`, and runs with the Shell package identity so Android's
permission and app-op checks match UID 2000. Settings writes from that process use
the settings provider directly, as the `settings` command does, because its
ContentResolver has no application record. `SystemControls` is the single
process-wide owner of observation; it registers its callbacks only while the tray
or the Control Center is attached and starts no polling.

The display page also holds the Desktop's interface scale for the current screen:
a slider with steps, the recommended value and a reset to Android's own density.
A change applies immediately and is saved in that screen's display profile. It
recreates the Desktop, which reopens Control Center on the same page. On the
built-in screen the scale belongs to the phone Desktop only; see
[Phone Desktop Density](architecture-displays.md#phone-desktop-density).

On the phone's own Desktop the footer also offers **Return to Android**, which
closes that Desktop to Android's HOME and keeps applications running; see
[Phone Desktop Entry And Return](architecture-displays.md#phone-desktop-entry-and-return).

When a control cannot be changed directly, its tile opens the matching Android
settings page instead. The header states whether the controls are full or limited.

## Limitations

- Android refuses battery saver while the device is charging; the error is shown
  in the panel.
- Wi-Fi networks without a saved configuration open Android's Wi-Fi settings;
  passwords are never entered in MagicDesk.
- Only paired Bluetooth devices are listed. Pairing stays in Android settings.
- Dragging the brightness slider switches automatic brightness off, as Android's
  own slider does. Brightness always applies to the built-in screen; on an
  external display the panel says so.
- Third-party and OEM Quick Settings tiles are not shown.
