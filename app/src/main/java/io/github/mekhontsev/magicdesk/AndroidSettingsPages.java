package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Android settings pages offered by Desktop Start search. Each page is an ordinary implicit
 * Activity Intent for the device's settings provider, launched through the shared Desktop Entry
 * path; it needs no privilege. A page that no single Activity resolves on this device is not
 * offered, and the general Settings page is the Settings application already listed in Start.
 */
final class AndroidSettingsPages {
    record Page(String action, int label, String keywords) {
        /** The same URI that {@code new Intent(action).toUri(Intent.URI_INTENT_SCHEME)} produces. */
        String intentUri() { return "intent:#Intent;action=" + action + ";end"; }
    }

    static final List<Page> PAGES = List.of(
            new Page(Settings.ACTION_WIFI_SETTINGS, R.string.settings_page_wifi,
                    "wifi wlan wireless network internet hotspot"),
            new Page(Settings.ACTION_BLUETOOTH_SETTINGS, R.string.settings_page_bluetooth,
                    "bluetooth pair devices headphones headset"),
            new Page(Settings.ACTION_WIRELESS_SETTINGS, R.string.settings_page_network,
                    "network internet mobile data sim airplane hotspot"),
            new Page(Settings.ACTION_DISPLAY_SETTINGS, R.string.settings_page_display,
                    "display screen brightness dark theme font size resolution"),
            new Page(Settings.ACTION_SOUND_SETTINGS, R.string.settings_page_sound,
                    "sound audio volume ringtone vibration"),
            new Page(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, R.string.settings_page_notifications,
                    "notifications alerts"),
            new Page(Intent.ACTION_POWER_USAGE_SUMMARY, R.string.settings_page_battery,
                    "battery power saver usage charging"),
            new Page(Settings.ACTION_APPLICATION_SETTINGS, R.string.settings_page_apps,
                    "applications uninstall permissions storage"),
            new Page(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, R.string.settings_page_default_apps,
                    "default applications browser home launcher"),
            new Page(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, R.string.settings_page_storage,
                    "storage disk space"),
            new Page(Settings.ACTION_LOCALE_SETTINGS, R.string.settings_page_language,
                    "language locale region"),
            new Page(Settings.ACTION_INPUT_METHOD_SETTINGS, R.string.settings_page_keyboard,
                    "keyboard input method typing ime"),
            new Page(Settings.ACTION_HARD_KEYBOARD_SETTINGS, R.string.settings_page_physical_keyboard,
                    "keyboard layout hardware shortcuts"),
            new Page(Settings.ACTION_DATE_SETTINGS, R.string.settings_page_date,
                    "date time clock timezone"),
            new Page(Settings.ACTION_ACCESSIBILITY_SETTINGS, R.string.settings_page_accessibility,
                    "accessibility"),
            new Page(Settings.ACTION_LOCATION_SOURCE_SETTINGS, R.string.settings_page_location,
                    "location gps"),
            new Page(Settings.ACTION_SECURITY_SETTINGS, R.string.settings_page_security,
                    "security lock screen password fingerprint face"),
            new Page(Settings.ACTION_DEVICE_INFO_SETTINGS, R.string.settings_page_about,
                    "about phone tablet device information model version build"),
            new Page(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, R.string.settings_page_developer,
                    "developer usb debugging adb"),
            new Page(Settings.ACTION_VPN_SETTINGS, R.string.settings_page_vpn, "vpn"));

    private static final Set<String> INTENTS = new HashSet<>();
    static {
        for (final Page page : PAGES) INTENTS.add(page.intentUri());
    }

    /** True for a file-less launch of one of these pages, such as its launch history record. */
    static boolean isPage(final DesktopApplicationShortcut shortcut, final String sourcePath) {
        return sourcePath.isEmpty() && shortcut.launchTarget == null && INTENTS.contains(shortcut.intentUri);
    }

    static DesktopApplicationShortcut shortcut(final Page page, final String label, final String iconPackage) {
        return new DesktopApplicationShortcut(label, iconPackage, "", null, page.intentUri(),
                DesktopLaunchMode.AUTO, false, DesktopExecBackend.SHELL, false);
    }

    private final Context mContext;
    /** Resolving package per action, or empty if none; device settings change with updates only. */
    private final Map<String, String> mProviders = new HashMap<>();

    AndroidSettingsPages(final Context context) {
        mContext = context;
    }

    /** Main thread. The package that handles the page, or empty if this device offers none. */
    String provider(final Page page) {
        return provider(page.action());
    }

    /** Settings pages show the Settings application icon even when another package handles one. */
    String iconPackage(final Page page) {
        final String settings = provider(Settings.ACTION_SETTINGS);
        return settings.isEmpty() ? provider(page) : settings;
    }

    private String provider(final String action) {
        return mProviders.computeIfAbsent(action, this::resolve);
    }

    private String resolve(final String action) {
        try {
            final ResolveInfo info = mContext.getPackageManager().resolveActivity(
                    new Intent(action), PackageManager.MATCH_DEFAULT_ONLY);
            if (info == null || info.activityInfo == null) return "";
            // An ambiguous Intent resolves to the system chooser, which is not a settings page.
            final String packageName = info.activityInfo.packageName;
            return packageName == null || "android".equals(packageName) ? "" : packageName;
        } catch (RuntimeException unavailable) {
            return "";
        }
    }
}
