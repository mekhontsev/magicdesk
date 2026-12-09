package io.github.mekhontsev.magicdesk;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;

/**
 * Starts MagicDesk command classes with app_process and owns the lifetime of
 * that process: it ends when the command's {@code main} returns.
 */
public final class AppProcessCommand {
    private static final String PACKAGE_NAME =
            BuildConfig.APPLICATION_ID;
    private static final String APK_ASSIGNMENT =
            "APK=$(/system/bin/pm path " + PACKAGE_NAME
                    + " | /system/bin/cut -d: -f2-"
                    + " | /system/bin/head -n 1); ";

    private AppProcessCommand() {
    }

    public static String run(final String mainClass) {
        return run(mainClass, "");
    }

    public static String run(final String mainClass, final String arguments) {
        return APK_ASSIGNMENT + "CLASSPATH=\"$APK\" "
                + invocation(mainClass, arguments);
    }

    public static String exec(final String mainClass, final String arguments) {
        return environment() + "exec " + invocation(mainClass, arguments);
    }

    static String exec(final String mainClass) {
        return exec(mainClass, "");
    }

    static String environment() {
        return APK_ASSIGNMENT + "export CLASSPATH=\"$APK\"; ";
    }

    static String invocation(
            final String mainClass,
            final String arguments) {
        final String suffix = arguments == null || arguments.isEmpty()
                ? "" : " " + arguments;
        return "/system/bin/app_process / " + AppProcessCommand.class.getName()
                + " " + mainClass + suffix;
    }

    /**
     * Runs a command class, then ends the process. Framework code can leave a
     * non-daemon thread behind (ColorOS starts "oplus.view.bg"), and the VM
     * would wait for it: a command that already printed its result would only
     * end when its caller's bound expired.
     */
    public static void main(final String[] args) {
        if (!isCommandClass(args)) {
            System.err.println("usage: AppProcessCommand <magicdesk-command-class> [arguments...]");
            System.exit(64);
            return;
        }
        int status = 0;
        try {
            runCommand(args);
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            status = 1;
        }
        System.out.flush();
        System.err.flush();
        System.exit(status);
    }

    static boolean isCommandClass(final String[] args) {
        final String name = AppProcessCommand.class.getName();
        return args.length > 0 && args[0].startsWith(
                name.substring(0, name.lastIndexOf('.') + 1));
    }

    /** Calls the command's main with the remaining arguments; its failure stays its own. */
    static void runCommand(final String[] args) throws Throwable {
        try {
            Class.forName(args[0]).getMethod("main", String[].class)
                    .invoke(null, (Object) Arrays.copyOfRange(args, 1, args.length));
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
