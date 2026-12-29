package io.github.mekhontsev.magicdesk.platform.nubia;

import android.os.Bundle;

import io.github.mekhontsev.magicdesk.PlatformProjectionDriver;

import java.io.IOException;
import java.util.Locale;

/** Service-side pairing of the SmartCast preference and the live SurfaceFlinger filter. */
enum NubiaProjectionPrivacy {
    WIRELESS(1100, "CALL_4", "BURYINGPOINT_WIRELESS_CALL4", "CALL_4_KEY12"),
    WIRED(1102, "CALL_5", "BURYINGPOINT_WIRE_CALL5", "CALL_5_KEY3");

    private final int option;
    private final String argument;
    private final String requestKey;
    private final String resultKey;

    NubiaProjectionPrivacy(int option, String argument, String requestKey, String resultKey) {
        this.option = option;
        this.argument = argument;
        this.requestKey = requestKey;
        this.resultKey = resultKey;
    }

    static NubiaProjectionPrivacy forTransport(PlatformProjectionDriver.Transport transport) {
        return switch (transport) {
            case WIRED -> WIRED;
            case WIRELESS -> WIRELESS;
            case NONE -> throw new IllegalArgumentException("Expected a physical projection");
        };
    }

    @SuppressWarnings("deprecation") // Typed Bundle getters can substitute false or zero for an unknown type.
    boolean read(PlatformProjectionDriver.Provider provider) throws ReflectiveOperationException, IOException {
        Bundle request = new Bundle();
        request.putBoolean(requestKey, true);
        Bundle result = provider.call("cn.nubia.touping.TouPingProvider", "MagicDesk", argument, request);
        if (result == null || !result.containsKey(resultKey)) {
            throw new IOException("Missing SmartCast preference " + resultKey);
        }
        return parsePrivacyValue(result.get(resultKey));
    }

    static boolean parsePrivacyValue(Object value) throws IOException {
        if (value instanceof Boolean enabled) return enabled;
        if (value instanceof Integer number && (number == 0 || number == 1)) return number == 1;
        if (value instanceof String text) {
            switch (text.trim().toLowerCase(Locale.ROOT)) {
                case "1", "true", "on", "enabled", "turn_on" -> { return true; }
                case "0", "false", "off", "disabled", "turn_off" -> { return false; }
            }
        }
        throw new IOException("Unrecognized SmartCast privacy value");
    }

    void setFilter(boolean enabled) throws ReflectiveOperationException, IOException {
        var setter = Class.forName("android.view.SurfaceControl")
                .getDeclaredMethod("setSFOption", int.class, int.class);
        if (Boolean.FALSE.equals(setter.invoke(null, option, enabled ? 1 : 0))) {
            throw new IOException("SurfaceFlinger rejected projection option " + option);
        }
    }
}
