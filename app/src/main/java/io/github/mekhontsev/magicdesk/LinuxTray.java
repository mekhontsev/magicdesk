package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import io.github.mekhontsev.magicdesk.hosted.HostedTrayItem;
import io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Tray icons (StatusNotifierItem) of the Linux applications of individual graphical sessions,
 * as each session's settings helpers report them. The Desktop taskbar lists them beside
 * Android's indicators; activation, scrolling and menu choices return to the helper that
 * reported the icon. Main thread only.
 */
final class LinuxTray {
    /** Listed icons per session and in total; further icons are not listed. */
    static final int SESSION_LIMIT = 16, LIMIT = 32;
    /** PNG icons are refused above this edge and decoded at most at {@link #DECODED_EDGE}. */
    static final int PNG_EDGE = 1024, DECODED_EDGE = 256;
    private static final Map<Key, Icon> ICONS = new LinkedHashMap<>();
    private static final List<Runnable> LISTENERS = new ArrayList<>();

    /** The session's route back to its settings helpers. */
    interface Replies {
        void action(int peer, int id, int action);
        void menuShown(int peer, int id);
        void menuEvent(int peer, int id, int entry);
    }

    /** Requests the session application's artwork; the returned action cancels the request. */
    interface Artwork {
        Runnable request(java.util.function.Consumer<Bitmap> complete);
    }

    record Key(String session, int peer, int id) { }

    /** One listed icon and the menu its application last laid out. */
    static final class Icon {
        final Key key;
        private final LinuxTray owner;
        private HostedTrayItem item;
        private HostedTrayMenu menu;
        private Bitmap image;
        private boolean decoded, symbolic;

        private Icon(LinuxTray owner, Key key, HostedTrayItem item) {
            this.owner = owner;
            this.key = key;
            this.item = item;
        }

        HostedTrayItem item() { return item; }

        /** The application's latest menu layout, or null before the helper reported one. */
        HostedTrayMenu menu() { return menu; }

        /** The Linux application's name, as its session is listed. */
        String application() { return owner.name; }

        /** Names the icon across application restarts, for the user's choice to hide it. */
        String preference() { return LinuxTray.preference(owner.name, item); }

        /** The icon's own image, else its application's artwork, else null. */
        Bitmap image() {
            if (!decoded) {
                decoded = true;
                image = decode(item);
                symbolic = image != null && monochrome(pixels(image));
            }
            return image != null ? image : owner.artwork;
        }

        /** The icon's own image is one shape in one color, which the shell may recolor. */
        boolean symbolic() {
            image();
            return image != null && symbolic;
        }

        boolean live() { return ICONS.get(key) == this; }

        /** A host action such as {@link HostedTrayItem#ACTIVATE}, returned to the reporting helper. */
        void act(int action) {
            if (!HostedTrayItem.validAction(action)) throw new IllegalArgumentException("Invalid tray action");
            if (live()) owner.replies.action(key.peer(), key.id(), action);
        }

        /** The menu is showing: an application that fills it on demand lays it out again. */
        void menuShown() { if (live()) owner.replies.menuShown(key.peer(), key.id()); }

        /** The user chose an entry of the menu the helper last reported. */
        void choose(int entry) {
            if (live() && menu != null && menu.entries().stream().anyMatch(each -> each.id() == entry
                    && each.has(HostedTrayMenu.ENABLED) && !each.has(HostedTrayMenu.SUBMENU | HostedTrayMenu.SEPARATOR)))
                owner.replies.menuEvent(key.peer(), key.id(), entry);
        }
    }

    private final String session, name;
    private final Artwork artworkSource;
    private final Replies replies;
    private final Runnable presence;
    private Bitmap artwork;
    private Runnable artworkRequest;
    private boolean artworkRequested, closed;

    /** {@code presence} runs when the session's first icon appears or its last one leaves. */
    LinuxTray(String session, String name, Artwork artwork, Replies replies, Runnable presence) {
        this.session = session;
        this.name = name;
        this.artworkSource = artwork;
        this.replies = replies;
        this.presence = presence;
    }

    /** A session's tray; icons without an image show its recipe's artwork. */
    static LinuxTray of(Context context, String session, String name, Supplier<RecentApplicationStore.Entry> recipe,
            Replies replies, Runnable presence) {
        final Context application = context.getApplicationContext();
        return new LinuxTray(session, name, complete -> {
            final RecentApplicationStore.Entry entry = recipe.get();
            if (entry == null) return () -> { };
            return ApplicationIcons.get(application).request(ApplicationIcons.key(entry.shortcut(),
                    entry.termuxPackage()), complete);
        }, replies, presence);
    }

    /** The session's application has icons in the tray. */
    boolean hasIcons() { return count() > 0; }

    static String preference(String application, HostedTrayItem item) {
        return "linux:" + application + "/" + (item.itemId().isEmpty() ? item.title() : item.itemId());
    }

    /** Icons in the order their applications added them. */
    static List<Icon> icons() { return List.copyOf(ICONS.values()); }

    static void listen(Runnable listener) { if (!LISTENERS.contains(listener)) LISTENERS.add(listener); }

    static void unlisten(Runnable listener) { LISTENERS.remove(listener); }

    void item(int peer, HostedTrayItem item) {
        if (closed) return;
        final Key key = new Key(session, peer, item.id());
        final Icon icon = ICONS.get(key);
        if (icon == null) {
            final int count = count();
            if (ICONS.size() >= LIMIT || count >= SESSION_LIMIT) return;
            ICONS.put(key, new Icon(this, key, item));
            if (count == 0) presence.run();
        } else {
            if (icon.item.equals(item)) return;
            if (icon.item.iconFormat() != item.iconFormat() || !java.util.Arrays.equals(icon.item.icon(), item.icon())) {
                icon.decoded = false;
                icon.image = null;
            }
            icon.item = item;
        }
        if (item.iconFormat() == HostedTrayItem.ICON_NONE) requestArtwork();
        changed();
    }

    void removed(int peer, int id) {
        if (ICONS.remove(new Key(session, peer, id)) == null) return;
        changed();
        if (!hasIcons()) presence.run();
    }

    void menu(int peer, HostedTrayMenu menu) {
        final Icon icon = ICONS.get(new Key(session, peer, menu.item()));
        if (icon != null && !menu.equals(icon.menu)) {
            icon.menu = menu;
            changed();
        }
    }

    /** The helper ended: nothing can receive this peer's actions any more. */
    void peerClosed(int peer) {
        if (!ICONS.keySet().removeIf(key -> key.session().equals(session) && key.peer() == peer)) return;
        changed();
        if (!hasIcons()) presence.run();
    }

    void close() {
        if (closed) return;
        closed = true;
        if (artworkRequest != null) artworkRequest.run();
        artworkRequest = null;
        if (ICONS.keySet().removeIf(key -> key.session().equals(session))) changed();
    }

    private int count() {
        int count = 0;
        for (Key key : ICONS.keySet()) if (key.session().equals(session)) count++;
        return count;
    }

    private void requestArtwork() {
        if (artworkRequested) return;
        artworkRequested = true;
        final boolean[] completed = new boolean[1];
        final Runnable cancel = artworkSource.request(result -> {
            completed[0] = true;
            artworkRequest = null;
            if (closed || result == null) return;
            artwork = result;
            changed();
        });
        // A cached image completes the request before it returns.
        if (!completed[0]) artworkRequest = cancel;
    }

    private static void changed() {
        for (Runnable listener : List.copyOf(LISTENERS)) listener.run();
    }

    static Bitmap decode(HostedTrayItem item) {
        return switch (item.iconFormat()) {
            case HostedTrayItem.ICON_ARGB -> Bitmap.createBitmap(item.colors(), item.iconWidth(), item.iconHeight(),
                    Bitmap.Config.ARGB_8888);
            case HostedTrayItem.ICON_PNG -> {
                final byte[] png = item.icon();
                final BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(png, 0, png.length, bounds);
                // A small file can describe a huge image; its size is checked before decoding pixels.
                if (bounds.outWidth < 1 || bounds.outHeight < 1 || bounds.outWidth > PNG_EDGE
                        || bounds.outHeight > PNG_EDGE) yield null;
                final BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = sampleSize(Math.max(bounds.outWidth, bounds.outHeight));
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                yield BitmapFactory.decodeByteArray(png, 0, png.length, options);
            }
            default -> null;
        };
    }

    private static int[] pixels(Bitmap image) {
        final int[] pixels = new int[image.getWidth() * image.getHeight()];
        image.getPixels(pixels, 0, image.getWidth(), 0, 0, image.getWidth(), image.getHeight());
        return pixels;
    }

    /**
     * Symbolic icons, such as Adwaita's, draw one gray shape whose edges vary only in alpha; a
     * panel recolors them for its background. Colored or two-tone images keep their colors.
     */
    static boolean monochrome(int[] colors) {
        int low = 255, high = 0;
        boolean visible = false;
        for (int color : colors) {
            if (color >>> 24 < 32) continue;
            final int red = color >> 16 & 0xff, green = color >> 8 & 0xff, blue = color & 0xff;
            final int max = Math.max(red, Math.max(green, blue)), min = Math.min(red, Math.min(green, blue));
            if (max - min > 32) return false;
            low = Math.min(low, max);
            high = Math.max(high, max);
            visible = true;
        }
        return visible && high - low <= 64;
    }

    static int sampleSize(int edge) {
        int sample = 1;
        while (edge / sample > DECODED_EDGE) sample *= 2;
        return sample;
    }
}
