package io.github.mekhontsev.magicdesk;

public final class ShellCommandLine {
    private static final java.util.regex.Pattern VARIABLE = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    static boolean isVariableName(String name) { return VARIABLE.matcher(name).matches(); }

    private ShellCommandLine() { }

    public static String words(java.util.List<String> arguments) {
        return String.join(" ", arguments.stream().map(ShellCommandLine::quote).toList());
    }

    public static String quote(final String value) {
        if (value == null) {
            throw new IllegalArgumentException("missing shell argument");
        }
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
