package io.github.mekhontsev.magicdesk;

/** Current top activity of one private window display. An empty display has no task. */
oneway interface IWindowDisplayObserver {
    void changed(int taskId, int userId, String packageName, int immersive);
    void failed(String reason);
    void suspended();
}
