package io.github.mekhontsev.magicdesk;

/** Drive real subscriptions independently of Activity configuration delivery. */
final class DisplayConnectionFixture {
    static String source() throws Exception {
        return "static " + RuntimeSourceFixture.nestedClass("DisplayConnections", "DisplayConnections") + """
            static class Display {
                static final int DEFAULT_DISPLAY=0, INVALID_DISPLAY=-1;
                int id; boolean valid=true;
                Display(int id) { this.id=id; }
                int getDisplayId() { return id; }
                boolean isValid() { return valid; }
            }
            static class DisplayManager {
                interface DisplayListener { void onDisplayAdded(int id); void onDisplayChanged(int id); void onDisplayRemoved(int id); }
                int live, starts, reads;
                DisplayListener listener;
                Map<Integer,Display> connections=new HashMap<>();
                Display getDisplay(int id) {
                    reads++;
                    return connections.computeIfAbsent(id, Display::new);
                }
                void registerDisplayListener(DisplayListener next,Handler handler) {
                    listener=next; live++; starts++;
                }
                void unregisterDisplayListener(DisplayListener old) {
                    check(listener==old,"unregistered another observer");
                    listener=null; live--;
                }
                void remove(int id) {
                    var old=connections.remove(id);
                    if (old!=null) old.valid=false;
                    if (listener!=null) listener.onDisplayRemoved(id);
                }
            }
            static class MagicDeskApplication {
                static MagicDeskApplication context=new MagicDeskApplication();
                static MagicDeskApplication applicationContext() { return context; }
                DisplayManager displays=new DisplayManager();
                <T> T getSystemService(Class<T> type) { return type.cast(displays); }
            }
            """;
    }
}
