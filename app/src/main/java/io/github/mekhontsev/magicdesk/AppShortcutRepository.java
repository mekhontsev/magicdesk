package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.drawable.Drawable;
import android.util.Log;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads launcher-published shortcuts and enriches them with manifest icons. */
final class AppShortcutRepository {
    private static final String TAG = "MagicDeskShortcuts";
    private static final String ANDROID_NAMESPACE =
            "http://schemas.android.com/apk/res/android";
    private static final String SHORTCUTS_METADATA = "android.app.shortcuts";
    private static final int MAX_ACTIONS = 4;
    private static final int MAX_DISCOVERED_ACTIONS = 64;

    private final AppProfile mProfile;
    private final PackageManager mPackageManager;
    private final int mDensityDpi;

    AppShortcutRepository(final Context context) {
        mProfile = AppProfile.current(context);
        mPackageManager = context.getPackageManager();
        mDensityDpi = context.getResources()
                .getDisplayMetrics().densityDpi;
    }

    List<AppShortcutAction> load(final AppItem app) {
        return app == null ? List.of() : loadPublished(app.identity, app.launchTarget, MAX_ACTIONS, true);
    }

    List<AppShortcutAction> loadAll(final AppIdentity application, final AppLaunchTarget target) {
        return loadPublished(application, target, MAX_DISCOVERED_ACTIONS, false);
    }

    private List<AppShortcutAction> loadPublished(AppIdentity application, AppLaunchTarget target,
            int limit, boolean includeIcons) {
        application.requireProfile(mProfile);
        if (target == null || !application.packageName.equals(target.packageName)) return List.of();

        final ShortcutInfo[] shortcuts;
        try {
            shortcuts = ShellAccess.queryAppShortcuts(target.packageName);
        } catch (IOException | SecurityException | IllegalStateException error) {
            Log.i(TAG, "Published shortcuts are not available", error);
            return List.of();
        }
        if (shortcuts == null || shortcuts.length == 0) return List.of();

        var selected = new LinkedHashMap<String, ShortcutInfo>();
        for (var shortcut : shortcuts) {
            if (shortcut == null || !shortcut.isEnabled()
                    || !target.packageName.equals(shortcut.getPackage()) || shortcut.getUserHandle() == null
                    || !mProfile.owns(FrameworkUserApi.userId(shortcut.getUserHandle()))) continue;
            String id = shortcut.getId();
            CharSequence label = shortcut.getShortLabel();
            if (id == null || id.isEmpty() || label == null || label.length() == 0) continue;
            selected.putIfAbsent(id, shortcut);
            if (selected.size() == limit) break;
        }
        if (selected.isEmpty()) return List.of();
        Map<String, Drawable> icons = includeIcons ? loadManifestIcons(target, selected.keySet()) : Map.of();
        var actions = new ArrayList<AppShortcutAction>(selected.size());
        for (var shortcut : selected.values()) {
            Intent intent = shortcut.getIntent();
            ComponentName component = shortcut.getActivity();
            if (intent != null) {
                try { component = resolveShortcutComponent(target.packageName, intent); }
                catch (SecurityException | IllegalStateException unavailable) {
                    component = null;
                    Log.i(TAG, "Cannot resolve optional shortcut activity", unavailable);
                }
            }
            if (component != null && !target.packageName.equals(component.getPackageName())) component = null;
            actions.add(new AppShortcutAction(shortcut.getId(), shortcut.getShortLabel().toString(),
                    icons.get(shortcut.getId()), target.packageName, shortcut.getUserHandle(),
                    component, intent == null ? "" : intent.getAction(), shortcutSource(shortcut)));
        }
        return actions;
    }

    private Map<String, Drawable> loadManifestIcons(AppLaunchTarget target, Set<String> selected) {
        try {
            ComponentName launcher = resolveLauncher(target);
            if (launcher == null) return Map.of();
            ActivityInfo info = mPackageManager.getActivityInfo(launcher, PackageManager.GET_META_DATA);
            try (XmlResourceParser parser = info.loadXmlMetaData(mPackageManager, SHORTCUTS_METADATA)) {
                if (parser == null) return Map.of();
                Resources resources = mPackageManager.getResourcesForApplication(info.applicationInfo);
                return readIcons(resources, parser, new HashSet<>(selected));
            }
        } catch (PackageManager.NameNotFoundException | IOException | XmlPullParserException | RuntimeException error) {
            Log.w(TAG, "Cannot read shortcut icons for " + target.packageName, error);
            return Map.of();
        }
    }

    private ComponentName resolveLauncher(final AppLaunchTarget target) {
        final Intent intent = target == null
                ? null : target.resolve(mPackageManager);
        if (intent == null) {
            return null;
        }
        if (intent.getComponent() != null) {
            return intent.getComponent();
        }
        final ResolveInfo resolved = mPackageManager.resolveActivity(
                intent, PackageManager.MATCH_DEFAULT_ONLY);
        return resolved == null || resolved.activityInfo == null
                ? null
                : new ComponentName(
                        resolved.activityInfo.packageName,
                        resolved.activityInfo.name);
    }

    private Map<String, Drawable> readIcons(Resources resources, XmlResourceParser parser, Set<String> remaining)
            throws IOException, XmlPullParserException {
        var icons = new HashMap<String, Drawable>();
        while (!remaining.isEmpty()) {
            int event = parser.next();
            if (event == XmlPullParser.END_DOCUMENT) break;
            if (event != XmlPullParser.START_TAG || !"shortcut".equals(parser.getName())
                    || !parser.getAttributeBooleanValue(ANDROID_NAMESPACE, "enabled", true)) continue;
            String id = attributeText(resources, parser, "shortcutId");
            if (!remaining.remove(id)) continue;
            int resourceId = parser.getAttributeResourceValue(ANDROID_NAMESPACE, "icon", 0);
            if (resourceId != 0) {
                try { icons.put(id, resources.getDrawableForDensity(resourceId, mDensityDpi, null)); }
                catch (Resources.NotFoundException ignored) { /* Artwork is optional. */ }
            }
        }
        return icons;
    }

    private ComponentName resolveShortcutComponent(
            final String publisherPackage,
            final Intent intent) {
        final ComponentName explicit = intent.getComponent();
        if (explicit != null) {
            return publisherPackage.equals(explicit.getPackageName())
                    ? explicit : null;
        }
        final Intent scoped = new Intent(intent).setPackage(publisherPackage);
        final ResolveInfo resolved = mPackageManager.resolveActivity(
                scoped, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null
                || resolved.activityInfo == null
                || !publisherPackage.equals(
                        resolved.activityInfo.packageName)) {
            return null;
        }
        return new ComponentName(
                resolved.activityInfo.packageName,
                resolved.activityInfo.name);
    }

    private static String attributeText(
            final Resources resources,
            final XmlResourceParser parser,
            final String name) {
        final int resourceId = parser.getAttributeResourceValue(
                ANDROID_NAMESPACE, name, 0);
        if (resourceId != 0) {
            try {
                final CharSequence value = resources.getText(resourceId);
                return value == null ? "" : value.toString();
            } catch (Resources.NotFoundException ignored) {
                return "";
            }
        }
        final String value = parser.getAttributeValue(
                ANDROID_NAMESPACE, name);
        return value == null ? "" : value;
    }

    private static String shortcutSource(final ShortcutInfo shortcut) {
        if (shortcut.isDynamic()) {
            return "dynamic";
        }
        if (shortcut.isDeclaredInManifest()) {
            return "manifest";
        }
        if (shortcut.isPinned()) {
            return "pinned";
        }
        if (shortcut.isCached()) {
            return "cached";
        }
        return "published";
    }
}
