package io.github.mekhontsev.magicdesk;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Revives Recent tasks needed to reconcile WMShell's phone desktop state. */
public final class PhoneDesktopTaskRecoveryCommand {
    private static final String MAGICDESK_PACKAGE =
            "io.github.mekhontsev.magicdesk";

    private PhoneDesktopTaskRecoveryCommand() {
    }

    public static void main(final String[] args) {
        final int userId = args.length == 0 ? -1 : parseId(args[0]);
        final Set<Integer> candidates = new LinkedHashSet<>();
        for (int index = 1; index < args.length; index++) candidates.add(parseId(args[index]));
        if (userId < 0 || candidates.isEmpty() || candidates.contains(-1)) {
            System.err.println("usage: PhoneDesktopTaskRecoveryCommand <user-id> <task-id>...");
            System.exit(64);
            return;
        }

        try {
            final Object service = HiddenTaskApi.getService();
            final Map<Integer, Object> liveTasks = indexTasks(
                    HiddenTaskApi.getAllTasks(service));
            final Map<Integer, Object> recentTasks = indexTasks(
                    HiddenTaskApi.getRecentTasks(service, userId));
            int revived = 0;
            int live = 0;
            int unresolved = 0;
            int rejected = 0;
            for (final Integer candidate : candidates) {
                if (liveTasks.containsKey(candidate)) {
                    live++;
                    continue;
                }
                final Object recentTask = recentTasks.get(candidate);
                if (recentTask == null) {
                    unresolved++;
                    continue;
                }
                final String packageName =
                        HiddenTaskApi.getTaskPackage(recentTask);
                if (!PackageNameValidator.isSafe(packageName)
                        || MAGICDESK_PACKAGE.equals(packageName)) {
                    rejected++;
                    continue;
                }
                startTaskFromRecents(service, candidate.intValue());
                revived++;
            }
            System.out.println("phone-desktop-recovery candidates="
                    + candidates.size()
                    + " revived=" + revived
                    + " live=" + live
                    + " unresolved=" + unresolved
                    + " rejected=" + rejected);
            if (unresolved != 0 || rejected != 0) {
                System.exit(1);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            System.err.println("phone desktop recovery failed: "
                    + usefulMessage(error));
            System.exit(1);
        }
    }

    private static void startTaskFromRecents(
            final Object service,
            final int taskId) throws ReflectiveOperationException {
        final int result = HiddenTaskApi.startActivityFromRecents(service, taskId);
        if (result < 0) {
            throw new IllegalStateException(
                    "could not revive task " + taskId + ": " + result);
        }
    }

    private static int parseId(String argument) {
        try {
            return Math.max(-1, Integer.parseInt(argument));
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    private static Map<Integer, Object> indexTasks(final List<?> tasks)
            throws ReflectiveOperationException {
        final Map<Integer, Object> result = new HashMap<>();
        for (final Object task : tasks) {
            result.put(Integer.valueOf(
                    HiddenTaskApi.getTaskId(task)), task);
        }
        return result;
    }

    private static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }
}
