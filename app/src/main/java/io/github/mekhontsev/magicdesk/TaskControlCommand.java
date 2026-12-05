package io.github.mekhontsev.magicdesk;

import java.lang.reflect.InvocationTargetException;

public final class TaskControlCommand {
    private TaskControlCommand() {
    }

    public static void main(final String[] args) {
        if (args.length != 2 || !"remove".equals(args[0])) {
            System.err.println("usage: TaskControlCommand remove <task-id>");
            System.exit(64);
            return;
        }

        final int taskId;
        try {
            taskId = Integer.parseInt(args[1]);
            if (taskId < 0) {
                throw new NumberFormatException("negative task id");
            }
        } catch (NumberFormatException e) {
            System.err.println("invalid task id");
            System.exit(64);
            return;
        }

        try {
            final Object service = HiddenTaskApi.getService();
            final boolean removed = removeTask(service, taskId);
            System.out.println("task-removed=" + taskId + " result=" + removed);
            if (!removed) System.exit(1);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.err.println("task control failed: " + usefulFailure(e));
            System.exit(1);
        }
    }

    private static Throwable usefulFailure(final Throwable error) {
        return FailureDiagnostics.deepest(error, InvocationTargetException.class::isInstance);
    }

    public static boolean removeTask(final Object service, final int taskId)
            throws ReflectiveOperationException {
        return HiddenTaskApi.removeTask(service, taskId);
    }
}
