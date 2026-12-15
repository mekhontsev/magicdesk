package io.github.mekhontsev.magicdesk.wayland;
import io.github.mekhontsev.magicdesk.wayland.IWaylandEvents;
import android.os.ParcelFileDescriptor;

interface IWaylandServer {
    void retain(IWaylandEvents owner);
    oneway void inspectWindow(long request, long window, int limit);
    oneway void openOutput(long output, long window, long shellOwner, long parentOutput, int width, int height, double scale);
    oneway void setDisplay(long owner, boolean workspace, int displayId);
    oneway void viewport(long output, long generation, int x, int y, int width, int height, boolean configureClient, double scale);
    oneway void setVisible(long output, boolean visible);
    oneway void scale(long output, double scale);
    oneway void releaseOutput(long output);
    oneway void focus(long output, boolean focused);
    oneway void pointer(long output, double x, double y);
    oneway void touch(long output, int contact, int phase, double x, double y);
    oneway void touchFrame(long output);
    oneway void cancelTouch(long output);
    oneway void pointerCapture(long output, long serial, boolean captured);
    oneway void relative(long output, long serial, double dx, double dy);
    oneway void button(long output, double x, double y, int button, boolean down);
    oneway void scroll(long output, double x, double y, double horizontal, double vertical);
    oneway void key(long output, int androidKey, int scanCode, boolean down);
    oneway void text(long output, long editor, in byte[] utf8, boolean composing, int cursor);
    oneway void editText(long output, long editor, long revision, int before, int after, in byte[] text, boolean composing, int cursor);
    oneway void frameConsumed(long output, long serial);
    oneway void closeWindow(long window, boolean force);
    oneway void confirmFullscreen(long window, long serial, boolean fullscreen);
    oneway void confirmMaximized(long window, long serial, boolean maximized);
    oneway void confirmMinimize(long window, long serial);
    oneway void contentActive(boolean active);
    oneway void publishContent(int channel, long id, String types);
    oneway void readContent(int channel, long id, long request, String type);
    oneway void replyContent(long request, in @nullable ParcelFileDescriptor data);
    oneway void drag(long output, int action, long offer, double x, double y, boolean accepted);
    @nullable ParcelFileDescriptor openContentFile(String uri);
    String importContentFile(in ParcelFileDescriptor file, String name);
    oneway void stop();
    oneway void setColorScheme(int value);
    /** An invoked action of a notification from helper {@code peer}; "default" is the notification itself. */
    oneway void notificationAction(int peer, int id, String key);
    /** A notification closed in Android, with a freedesktop closure reason. */
    oneway void notificationClosed(int peer, int id, int reason);
    /** Whether Android dispatched OpenURI request {@code request} of helper {@code peer}. */
    oneway void uriOpened(int peer, int request, boolean opened);
    oneway void openClient(long request);
    oneway void acceptClient(in ParcelFileDescriptor socket);
    oneway void acceptGuestFiles(in ParcelFileDescriptor socket);
    oneway void acceptAppearance(in ParcelFileDescriptor socket);
    oneway void setShellOutput(long owner, int width, int height);
    oneway void releaseShell(long owner);
    oneway void configureShell(long owner, long surface, long revision, int x, int y, int width, int height);
    oneway void publishToplevel(long owner, long id, String title, String appId, boolean active, boolean maximized, boolean fullscreen, boolean minimized, boolean removed);
    oneway void trayAction(int peer, int id, int action);
    oneway void trayMenuShown(int peer, int id);
    oneway void trayMenuEvent(int peer, int id, int entry);
}
