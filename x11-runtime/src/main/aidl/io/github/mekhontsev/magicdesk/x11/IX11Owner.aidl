package io.github.mekhontsev.magicdesk.x11;

/** The retaining host. Its lifetime owns the server; requests are validated by the host. */
oneway interface IX11Owner {
    /** A web or mail address from the session's Linux settings helper. */
    void openUri(String uri);
    /**
     * A desktop notification from settings helper {@code peer}; {@code actions} alternate button
     * keys and labels. The host validates it again.
     */
    void postNotification(int peer, int id, int urgency, int flags, int timeout, String app,
            String summary, String body, in String[] actions);
    /** The application closed its notification. */
    void withdrawNotification(int peer, int id);
    /** The helper ended; its notifications and tray icons can no longer report actions. */
    void notificationPeerClosed(int peer);
    /** A tray icon (HostedTrayItem payload) from settings helper {@code peer}, added or changed. */
    void trayItem(int peer, in byte[] item);
    /** The application removed its tray icon. */
    void trayRemoved(int peer, int id);
    /** A tray icon's menu (HostedTrayMenu payload), as the application last laid it out. */
    void trayMenu(int peer, in byte[] menu);
}
