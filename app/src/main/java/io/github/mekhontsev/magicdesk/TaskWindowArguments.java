package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;

/** Common wire arguments for the task-window app_process commands. */
final class TaskWindowArguments {
    private TaskWindowArguments() { }

    static int id(String value, String label) {
        int id = Integer.parseInt(value);
        if (id < 0) throw new IllegalArgumentException("invalid " + label);
        return id;
    }

    static Rect bounds(String[] args, int offset) {
        Rect value = new Rect(Integer.parseInt(args[offset]), Integer.parseInt(args[offset + 1]),
                Integer.parseInt(args[offset + 2]), Integer.parseInt(args[offset + 3]));
        if (value.right <= value.left || value.bottom <= value.top) throw new IllegalArgumentException("invalid bounds");
        return value;
    }

    static String bounds(Rect value) {
        return value.left + " " + value.top + " " + value.right + " " + value.bottom;
    }
}
