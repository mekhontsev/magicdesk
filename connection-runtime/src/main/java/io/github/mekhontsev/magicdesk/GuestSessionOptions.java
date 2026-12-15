package io.github.mekhontsev.magicdesk;

import java.util.Objects;
import java.util.regex.Pattern;

/** A guest account and service policy. Neither selects an Android executor. */
public record GuestSessionOptions(String user, Services services) {
    public enum Services { INHERIT, START, DIRECT }
    public static final GuestSessionOptions INHERIT = new GuestSessionOptions("", Services.INHERIT);
    public static final GuestSessionOptions DIRECT = new GuestSessionOptions("", Services.DIRECT);
    private static final String NAME = "[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}\\$?";
    private static final Pattern ACCOUNT = Pattern.compile(NAME + "(?::" + NAME + ")?");

    public GuestSessionOptions {
        user = account(user);
        Objects.requireNonNull(services);
    }

    public GuestSessionOptions(String user, boolean boot) {
        this(user, boot ? Services.START : Services.DIRECT);
    }

    public static String account(String value) {
        if (value == null) return "";
        if (value.indexOf('\0') >= 0) throw new IllegalArgumentException("Invalid Linux user or group");
        value = value.strip();
        if (!value.isEmpty() && !ACCOUNT.matcher(value).matches())
            throw new IllegalArgumentException("Invalid Linux user or group");
        return value;
    }

    public GuestSessionOptions over(GuestSessionOptions parent) {
        if (user.isEmpty() && services == Services.INHERIT) return parent;
        if (!user.isEmpty() && services != Services.INHERIT) return this;
        return new GuestSessionOptions(user.isEmpty() ? parent.user : user,
                services == Services.INHERIT ? parent.services : services);
    }

    public boolean boot() {
        if (services == Services.INHERIT) throw new IllegalStateException("Unresolved Linux session");
        return services == Services.START;
    }
}
