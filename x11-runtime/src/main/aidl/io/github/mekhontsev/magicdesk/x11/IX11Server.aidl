package io.github.mekhontsev.magicdesk.x11;

import io.github.mekhontsev.magicdesk.x11.IX11Owner;

interface IX11Server {
    void retain(IX11Owner owner);
    ParcelFileDescriptor openConnection();
    oneway void acceptClient(in ParcelFileDescriptor socket);
    oneway void acceptGuestFiles(in ParcelFileDescriptor socket);
    oneway void stop();
    oneway void setColorScheme(int value);
    /** An invoked action of a notification from helper {@code peer}; "default" is the notification itself. */
    oneway void notificationAction(int peer, int id, String key);
    /** A notification closed in Android, with a freedesktop closure reason. */
    oneway void notificationClosed(int peer, int id, int reason);
    /** A host action (HostedTrayItem.ACTIVATE..SCROLL_DOWN) on tray icon {@code id} of helper {@code peer}. */
    oneway void trayAction(int peer, int id, int action);
    /** The host is about to show the icon's menu; the application may lay it out again. */
    oneway void trayMenuShown(int peer, int id);
    /** The user chose menu entry {@code entry} of the icon's menu. */
    oneway void trayMenuEvent(int peer, int id, int entry);
    ParcelFileDescriptor openContentFile(String uri);
    String importContentFile(in ParcelFileDescriptor source, String name);
}
