package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Authorized diagnostic adapter. It never discovers buses by scanning another process's environment. */
final class DbusAutomation implements AutoCloseable {
    private final DbusSubscriptions subscriptions = new DbusSubscriptions();

    JSONObject execute(String operation, JSONObject args) throws IOException, JSONException {
        LinuxBusConnection connection = LinuxAutomationLaunch.target(args.getString("sessionId")).bus();
        int bus = LinuxBusConnection.bus(args.optString("bus", "session"));
        int timeout = UiSelector.integer(args, "timeoutMillis", 3000, 1, 10000);
        switch (operation) {
            case "dbus.list": return new JSONObject().put("values", connection.call(bus, "org.freedesktop.DBus", "/org/freedesktop/DBus",
                    "org.freedesktop.DBus", "ListNames", new JSONArray(), timeout));
            case "dbus.introspect": return new JSONObject().put("values", connection.call(bus, args.getString("destination"), args.getString("path"),
                    "org.freedesktop.DBus.Introspectable", "Introspect", new JSONArray(), timeout));
            case "dbus.call": return connection.request(1, bus, args, timeout);
            case "dbus.subscribe": {
                String rule = args.getString("rule");
                long after = connection.generation();
                String id = subscriptions.subscribe(connection, bus, rule, timeout);
                return new JSONObject().put("subscriptionId", id).put("sequence", after);
            }
            case "dbus.events": {
                long after = AutomationJsonArguments.optionalLong(args, "after", 0);
                if (after < 0 || after > connection.generation()) throw new IllegalArgumentException("Invalid event sequence");
                if (args.optBoolean("wait"))
                    connection.awaitChange(after, android.os.SystemClock.uptimeMillis() + timeout, null);
                return connection.events(after);
            }
            case "dbus.release": {
                if (args.has("fd") == args.has("subscriptionId")) throw new IllegalArgumentException("Select exactly one subscriptionId or fd");
                if (args.has("fd")) connection.request(5, bus, args, timeout);
                else subscriptions.release(connection, args.getString("subscriptionId"), timeout);
                return new JSONObject().put("released", true);
            }
            default: throw new IllegalArgumentException("Unknown D-Bus operation");
        }
    }
    @Override public void close() {
        subscriptions.close();
    }
}
