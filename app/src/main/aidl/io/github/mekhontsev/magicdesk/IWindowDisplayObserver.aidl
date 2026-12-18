package io.github.mekhontsev.magicdesk;

/** Current top activity of one private window display. An empty display has no task. */
oneway interface IWindowDisplayObserver {
    void changed(int taskId, int userId, String packageName);
    void failed(String reason);
}
