package io.github.mekhontsev.magicdesk.x11;

/** The retaining host. Its lifetime owns the server; requests are validated by the host. */
oneway interface IX11Owner {
    /**
     * An OpenURI address from settings helper {@code peer}. The host validates it again and
     * answers with {@link IX11Server#uriOpened}.
     */
    void openUri(int peer, int request, String uri);
    /**
     * A desktop notification from settings helper {@code peer}; {@code actions} alternate button
     * keys and labels. The host validates it again.
     */
    void postNotification(int peer, int id, int urgency, int flags, int timeout, String app,
            String summary, String body, in String[] actions);
    /** The application closed its notification. */
    void withdrawNotification(int peer, int id);
    /** The helper ended; its notifications can no longer report actions. */
    void notificationPeerClosed(int peer);
    void trayItem(int peer, in byte[] item);
    void trayRemoved(int peer, int id);
    void trayMenu(int peer, in byte[] menu);
    void trayPeerClosed(int peer);
}
