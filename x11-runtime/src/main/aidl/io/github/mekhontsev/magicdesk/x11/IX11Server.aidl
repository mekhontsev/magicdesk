package io.github.mekhontsev.magicdesk.x11;

import io.github.mekhontsev.magicdesk.x11.IX11Owner;

interface IX11Server {
    void retain(IX11Owner owner);
    ParcelFileDescriptor openConnection();
    oneway void acceptClient(in ParcelFileDescriptor socket);
    oneway void acceptGuestFiles(in ParcelFileDescriptor socket);
    oneway void acceptAppearance(in ParcelFileDescriptor socket);
    oneway void stop();
    oneway void setColorScheme(int value);
    /** An invoked action of a notification from helper {@code peer}; "default" is the notification itself. */
    oneway void notificationAction(int peer, int id, String key);
    /** A notification closed in Android, with a freedesktop closure reason. */
    oneway void notificationClosed(int peer, int id, int reason);
    /** Whether Android dispatched OpenURI request {@code request} of helper {@code peer}. */
    oneway void uriOpened(int peer, int request, boolean opened);
    ParcelFileDescriptor openContentFile(String uri);
    String importContentFile(in ParcelFileDescriptor source, String name);
    oneway void trayAction(int peer, int id, int action);
    oneway void trayMenuShown(int peer, int id);
    oneway void trayMenuEvent(int peer, int id, int entry);
}
