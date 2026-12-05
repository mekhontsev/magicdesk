package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.AutomationJsonArguments.requiredInt;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URISyntaxException;
import java.util.Iterator;

/** Immutable, transport-independent description of one Android integration call. */
final class AndroidIntegrationRequest {
    enum Kind {
        ACTIVITY("activity"),
        BROADCAST("broadcast"),
        SERVICE("service");

        final String wireName;

        Kind(final String wireName) {
            this.wireName = wireName;
        }

        static Kind parse(final String value) {
            for (final Kind kind : values()) {
                if (kind.wireName.equals(value)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException(
                    "kind must be activity, broadcast, or service");
        }
    }

    private static final int MAX_EXTRAS = 64;
    private static final int MAX_CATEGORIES = 16;
    private static final int MAX_EXTRA_DEPTH = 8;
    private static final int MAX_ARRAY_VALUES = 256;
    private static final int MAX_REQUEST_CHARS = 262_144;

    final Kind kind;
    final Intent intent;
    final String name;
    final DesktopLaunchPresentation presentation;
    final boolean chooser;
    final String chooserTitle;
    final boolean expectResult;
    final boolean foregroundService;

    private AndroidIntegrationRequest(
            final Kind kind,
            final Intent intent,
            final String name,
            final DesktopLaunchPresentation presentation,
            final boolean chooser,
            final String chooserTitle,
            final boolean expectResult,
            final boolean foregroundService) {
        if (kind == null || intent == null) {
            throw new IllegalArgumentException("Android integration request is empty");
        }
        this.kind = kind;
        this.intent = new Intent(intent);
        this.name = clean(name, "Android action");
        this.presentation = presentation == null
                ? DesktopLaunchPresentation.automatic() : presentation;
        this.chooser = chooser;
        this.chooserTitle = clean(chooserTitle, "");
        this.expectResult = expectResult;
        this.foregroundService = foregroundService;
        if ((chooser || expectResult)
                && this.presentation.instancePolicy
                        != DesktopTaskInstancePolicy.CREATE_NEW) {
            throw new IllegalArgumentException(
                    "chooser and Activity results require instance=new");
        }
    }

    static AndroidIntegrationRequest parse(
            final JSONObject value,
            final Kind defaultKind) throws JSONException {
        final JSONObject source = value == null ? new JSONObject() : value;
        if (source.toString().length() > MAX_REQUEST_CHARS) {
            throw new IllegalArgumentException(
                    "Android integration request is too large");
        }
        final Kind kind = Kind.parse(optionalString(
                source, "kind", defaultKind.wireName));
        final Intent intent = parseBaseIntent(optionalString(
                source, "intentUri", ""));

        final String action = optionalString(source, "action", "");
        if (!action.isEmpty()) {
            intent.setAction(action);
        }
        final String dataUri = optionalString(source, "dataUri", "");
        final String mimeType = optionalString(source, "mimeType", "");
        if (!dataUri.isEmpty() && !mimeType.isEmpty()) {
            intent.setDataAndType(Uri.parse(dataUri), mimeType);
        } else if (!dataUri.isEmpty()) {
            intent.setData(Uri.parse(dataUri));
        } else if (!mimeType.isEmpty()) {
            intent.setType(mimeType);
        }

        final String packageName = optionalString(source, "package", "");
        final String componentValue = optionalString(source, "component", "");
        if (!componentValue.isEmpty()) {
            final ComponentName component = ComponentName.unflattenFromString(
                    componentValue);
            if (component == null) {
                throw new IllegalArgumentException(
                        "component must be a flattened Android component");
            }
            if (!packageName.isEmpty()
                    && !packageName.equals(component.getPackageName())) {
                throw new IllegalArgumentException(
                        "component must belong to package");
            }
            intent.setComponent(component);
        } else if (!packageName.isEmpty()) {
            intent.setPackage(packageName);
        }

        if (source.has("categories")) {
            final JSONArray categories = source.getJSONArray("categories");
            if (categories.length() > MAX_CATEGORIES) {
                throw new IllegalArgumentException("too many Intent categories");
            }
            for (int index = 0; index < categories.length(); index++) {
                intent.addCategory(requiredArrayString(
                        categories, index, "categories"));
            }
        }
        if (source.has("flags")) {
            intent.setFlags(requiredInt(source, "flags"));
        }
        if (source.has("flagNames")) {
            final JSONArray flagNames = source.getJSONArray("flagNames");
            for (int index = 0; index < flagNames.length(); index++) {
                intent.addFlags(flag(requiredArrayString(
                        flagNames, index, "flagNames")));
            }
        }
        if (source.has("extras")) {
            final JSONObject extras = source.getJSONObject("extras");
            if (extras.length() != 0) intent.putExtras(toBundle(extras, 0));
        }

        final String name = optionalString(source, "name",
                packageName.isEmpty() ? "Android action" : packageName);
        final boolean chooser = source.optBoolean("chooser", false);
        final boolean expectResult = source.optBoolean("expectResult", false);
        if (kind != Kind.ACTIVITY && (chooser || expectResult)) {
            throw new IllegalArgumentException(
                    "chooser and expectResult are only valid for activities");
        }
        final DesktopTaskInstancePolicy defaultInstance = chooser || expectResult
                ? DesktopTaskInstancePolicy.CREATE_NEW
                : DesktopTaskInstancePolicy.REUSE_EXISTING;
        final DesktopLaunchPresentation presentation = parsePresentation(
                source, defaultInstance);
        return new AndroidIntegrationRequest(
                kind,
                intent,
                name,
                presentation,
                chooser,
                optionalString(source, "chooserTitle", ""),
                expectResult,
                source.optBoolean("foreground", false));
    }

    static AndroidIntegrationRequest activity(
            final Intent intent,
            final String name,
            final DesktopLaunchPresentation presentation,
            final boolean chooser,
            final String chooserTitle,
            final boolean expectResult) {
        return new AndroidIntegrationRequest(
                Kind.ACTIVITY,
                intent,
                name,
                presentation,
                chooser,
                chooserTitle,
                expectResult,
                false);
    }

    static DesktopLaunchPresentation parsePresentation(
            final JSONObject source,
            final DesktopTaskInstancePolicy defaultInstance)
            throws JSONException {
        final JSONObject value = source == null ? new JSONObject() : source;
        return new DesktopLaunchPresentation(
                parseLaunchMode(optionalString(value, "mode", "auto")),
                parseBounds(value.has("bounds") ? value.getJSONObject("bounds") : null),
                DesktopTaskInstancePolicy.parse(optionalString(
                        value,
                        "instance",
                        (defaultInstance == null
                                ? DesktopTaskInstancePolicy.REUSE_EXISTING
                                : defaultInstance).wireName)),
                value.has("preferredTaskId")
                        ? requiredInt(value, "preferredTaskId") : -1);
    }

    private static RelativeWindowBounds parseBounds(final JSONObject value)
            throws JSONException {
        if (value == null) {
            return null;
        }
        final int x = requiredInt(value, "x");
        final int y = requiredInt(value, "y");
        final int width = requiredInt(value, "width");
        final int height = requiredInt(value, "height");
        if (x < 0 || x > RelativeWindowBounds.SCALE
                || y < 0 || y > RelativeWindowBounds.SCALE
                || width < 1 || width > RelativeWindowBounds.SCALE
                || height < 1 || height > RelativeWindowBounds.SCALE) {
            throw new IllegalArgumentException(
                    "bounds values must use the 0..10000 relative scale");
        }
        return new RelativeWindowBounds(x, y, width, height);
    }

    private static Intent parseBaseIntent(final String intentUri) {
        if (intentUri.isEmpty()) {
            return new Intent();
        }
        try {
            return Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME);
        } catch (URISyntaxException | RuntimeException error) {
            throw new IllegalArgumentException("invalid Android Intent URI", error);
        }
    }

    private static Bundle toBundle(
            final JSONObject value,
            final int depth)
            throws JSONException {
        if (depth > MAX_EXTRA_DEPTH || value.length() > MAX_EXTRAS) {
            throw new IllegalArgumentException(
                    "Intent extras are too deeply nested or too large");
        }
        final Bundle bundle = new Bundle();
        final Iterator<String> names = value.keys();
        while (names.hasNext()) {
            final String name = names.next();
            final Object item = value.get(name);
            if (item == null || item == JSONObject.NULL) {
                bundle.putString(name, null);
            } else if (item instanceof Boolean) {
                bundle.putBoolean(name, ((Boolean) item).booleanValue());
            } else if (item instanceof Integer || item instanceof Short || item instanceof Byte) {
                bundle.putInt(name, ((Number) item).intValue());
            } else if (JsonNumbers.integralType(item)) {
                bundle.putLong(name, JsonNumbers.exactLong(item, name));
            } else if (item instanceof Number) {
                bundle.putDouble(name, finiteDouble(item, name));
            } else if (item instanceof String) {
                bundle.putString(name, (String) item);
            } else if (item instanceof JSONObject) {
                bundle.putBundle(name, toBundle(
                        (JSONObject) item, depth + 1));
            } else if (depth == 0 && item instanceof JSONArray array) {
                putArrayExtra(bundle, name, array);
            } else {
                throw new IllegalArgumentException(
                        "nested Intent extras must be scalar objects");
            }
        }
        return bundle;
    }

    private static void putArrayExtra(
            final Bundle bundle,
            final String name,
            final JSONArray values) throws JSONException {
        final Object array = arrayExtraValue(name, values);
        if (array instanceof boolean[]) {
            bundle.putBooleanArray(name, (boolean[]) array);
        } else if (array instanceof int[]) {
            bundle.putIntArray(name, (int[]) array);
        } else if (array instanceof long[]) {
            bundle.putLongArray(name, (long[]) array);
        } else if (array instanceof double[]) {
            bundle.putDoubleArray(name, (double[]) array);
        } else {
            bundle.putStringArray(name, (String[]) array);
        }
    }

    static Object arrayExtraValue(final String name, final JSONArray values)
            throws JSONException {
        if (values.length() > MAX_ARRAY_VALUES) {
            throw new IllegalArgumentException(
                    "Intent extra array is too large: " + name);
        }
        if (values.length() == 0) {
            return new String[0];
        }
        final Object first = values.get(0);
        if (first instanceof Boolean) {
            final boolean[] result = new boolean[values.length()];
            for (int index = 0; index < result.length; index++) {
                final Object value = values.get(index);
                if (!(value instanceof Boolean)) {
                    throw new IllegalArgumentException(name + " must contain only booleans");
                }
                result[index] = (Boolean) value;
            }
            return result;
        } else if (first instanceof Integer || first instanceof Short || first instanceof Byte) {
            final int[] result = new int[values.length()];
            for (int index = 0; index < result.length; index++) {
                result[index] = exactInt(values.get(index), name);
            }
            return result;
        } else if (JsonNumbers.integralType(first)) {
            final long[] result = new long[values.length()];
            for (int index = 0; index < result.length; index++) {
                result[index] = JsonNumbers.exactLong(values.get(index), name);
            }
            return result;
        } else if (first instanceof Number) {
            final double[] result = new double[values.length()];
            for (int index = 0; index < result.length; index++) {
                result[index] = finiteDouble(values.get(index), name);
            }
            return result;
        } else if (first instanceof String) {
            final String[] result = new String[values.length()];
            for (int index = 0; index < result.length; index++) {
                final Object value = values.get(index);
                if (!(value instanceof String)) {
                    throw new IllegalArgumentException(name + " must contain only strings");
                }
                result[index] = (String) value;
            }
            return result;
        }
        throw new IllegalArgumentException("unsupported Intent extra array type for " + name);
    }

    private static DesktopLaunchMode parseLaunchMode(final String value) {
        for (final DesktopLaunchMode mode : DesktopLaunchMode.values()) {
            if (mode.wireName.equalsIgnoreCase(value)) {
                return mode;
            }
        }
        throw new IllegalArgumentException(
                "mode must be auto, windowed, or fullscreen");
    }

    private static int flag(final String value) {
        switch (value) {
            case "grant_read_uri":
                return Intent.FLAG_GRANT_READ_URI_PERMISSION;
            case "grant_write_uri":
                return Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            case "grant_persistable_uri":
                return Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
            case "grant_prefix_uri":
                return Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
            case "new_task":
                return Intent.FLAG_ACTIVITY_NEW_TASK;
            case "clear_top":
                return Intent.FLAG_ACTIVITY_CLEAR_TOP;
            case "single_top":
                return Intent.FLAG_ACTIVITY_SINGLE_TOP;
            case "reorder_to_front":
                return Intent.FLAG_ACTIVITY_REORDER_TO_FRONT;
            case "clear_task":
                return Intent.FLAG_ACTIVITY_CLEAR_TASK;
            case "exclude_from_recents":
                return Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
            case "no_history":
                return Intent.FLAG_ACTIVITY_NO_HISTORY;
            default:
                throw new IllegalArgumentException("unknown Intent flag: " + value);
        }
    }

    private static String optionalString(
            final JSONObject object,
            final String name,
            final String fallback) {
        final String value = object.optString(name, fallback);
        return value == null ? fallback : value.trim();
    }

    private static String requiredArrayString(
            final JSONArray values,
            final int index,
            final String name) throws JSONException {
        final Object value = values.get(index);
        if (!(value instanceof String)
                || ((String) value).trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must contain strings");
        }
        return ((String) value).trim();
    }

    private static int exactInt(final Object value, final String name) {
        try {
            return Math.toIntExact(JsonNumbers.exactLong(value, name));
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException(name + " must be a 32-bit integer", error);
        }
    }

    private static double finiteDouble(final Object value, final String name) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(name + " must be a number");
        }
        final double number = ((Number) value).doubleValue();
        if (!Double.isFinite(number)) {
            throw new IllegalArgumentException(name + " must be a finite number");
        }
        return number;
    }

    private static String clean(final String value, final String fallback) {
        return value == null || value.trim().isEmpty()
                ? fallback : value.trim();
    }
}
