#define _GNU_SOURCE
#include "wayland-drop.h"
#include "selection.h"
#include <errno.h>
#include <fcntl.h>
#include <linux/input-event-codes.h>
#include <signal.h>
#include <string.h>
#include <unistd.h>

// Each data_offer is introduced immediately before enter or selection.
// The compositor's leave after a drop does not revoke the outstanding read.
struct offer {
    struct wl_data_offer *id;
    char mime[64];
    char text[64];
    bool from_android;
    enum md_format format;
    uint32_t action;
};
static struct wl_data_device *device;
static struct wl_surface *target;
static struct offer next, hover, pending, selected;
static struct wl_data_device_manager *manager;
static struct md_window *window;
static const char marker[] = "application/x-magicdesk-android-selection";
static uint32_t serial, press;
static struct wl_data_source *drag;
static int drag_id;
static bool focused;
static unsigned controls;
static struct {
    struct wl_data_offer *offer;
    struct { int key; bool down; } queue[32];
    unsigned size;
} paste;

static void discard(struct offer *item) {
    if (item->id) wl_data_offer_destroy(item->id);
    *item = (struct offer){0};
}

static void type(void *data, struct wl_data_offer *id, const char *mime) {
    enum md_format format = md_format(mime);
    if (id == next.id && format == MD_TEXT && !next.text[0]) strcpy(next.text, mime);
    if (id == next.id && !strcmp(mime, marker)) next.from_android = true;
    if (id == next.id && format > next.format && strlen(mime) < sizeof(next.mime)) {
        next.format = format;
        strcpy(next.mime, mime);
    }
}
static void actions(void *data, struct wl_data_offer *id, uint32_t supported) { }
static void action(void *data, struct wl_data_offer *id, uint32_t selected) {
    if (id == hover.id) hover.action = selected;
    if (id == next.id) next.action = selected;
}
static const struct wl_data_offer_listener types = {
    .offer = type, .source_actions = actions, .action = action
};
static void offered(void *data, struct wl_data_device *dev, struct wl_data_offer *id) {
    discard(&next);
    next.id = id;
    wl_data_offer_add_listener(id, &types, NULL);
}
static void selection(void *data, struct wl_data_device *dev, struct wl_data_offer *id) {
    discard(&selected);
    paste.offer = NULL;
    if (id && id == next.id) {
        selected = next;
        next = (struct offer){0};
    }
}
static void enter(void *data, struct wl_data_device *dev, uint32_t serial,
        struct wl_surface *surface, wl_fixed_t x, wl_fixed_t y, struct wl_data_offer *id) {
    discard(&hover);
    if (!id || id != next.id) return;
    hover = next;
    next = (struct offer){0};
    if (surface != target || pending.id || drag) hover.format = MD_NONE;
    uint32_t copy = hover.format ? WL_DATA_DEVICE_MANAGER_DND_ACTION_COPY : 0;
    wl_data_offer_set_actions(id, copy, copy);
    wl_data_offer_accept(id, serial, hover.format ? hover.mime : NULL);
}
static void motion(void *data, struct wl_data_device *dev, uint32_t time, wl_fixed_t x, wl_fixed_t y) { }
static void leave(void *data, struct wl_data_device *dev) { discard(&hover); }
static void receive(int fd) {
    wl_data_offer_receive(pending.id, pending.mime, fd);
    close(fd);
}
static void finish(bool accepted) {
    if (accepted) wl_data_offer_finish(pending.id);
    discard(&pending);
}
static void drop(void *data, struct wl_data_device *dev) {
    if (!hover.format || window->drop_result || hover.action != WL_DATA_DEVICE_MANAGER_DND_ACTION_COPY) {
        discard(&hover);
        return;
    }
    pending = hover;
    hover = (struct offer){0};
    md_drop(data, pending.format, 0, receive, finish);
}
static const struct wl_data_device_listener events = {
    .data_offer = offered, .selection = selection, .enter = enter,
    .leave = leave, .motion = motion, .drop = drop
};

// A nested compositor has its own selection. Ask for it on paste only;
// merely focusing a Linux window must not overwrite the phone clipboard.
static void receive_text(int fd) {
    if (paste.offer) wl_data_offer_receive(paste.offer, selected.text, fd);
    close(fd);
}
static void pasted(bool accepted) {
    if (accepted && focused && paste.offer) md_key(window, KEY_V, true);
    for (unsigned i = 0; i < paste.size; ++i)
        md_key(window, paste.queue[i].key, paste.queue[i].down);
    paste.offer = NULL;
    paste.size = 0;
}

void wayland_clipboard_focus(bool focus, uint32_t value) {
    serial = value;
    focused = focus;
    if (!focus) {
        paste.offer = NULL;
        paste.size = controls = 0;
        discard(&selected);
    }
}
void wayland_button_serial(uint32_t value, bool primary_press) {
    serial = value;
    if (primary_press) press = value;
}
void wayland_clipboard_key(struct md_window *w, uint32_t value, int code, bool down) {
    serial = value;
    unsigned mask = code == KEY_LEFTCTRL ? 1 : code == KEY_RIGHTCTRL ? 2 : 0;
    controls = down ? controls | mask : controls & ~mask;
    if (w->drop_result == pasted && focused) {
        // Preserve modifier releases while the source writes. Overflow aborts
        // the paste rather than leaving a modifier held in Android.
        if (paste.size < sizeof(paste.queue) / sizeof(paste.queue[0])) {
            paste.queue[paste.size].key = code;
            paste.queue[paste.size++].down = down;
            return;
        }
        pasted(false);
    }
    if (focused && controls && code == KEY_V && down && !w->drop_result
            && selected.text[0] && !selected.from_android) {
        paste.offer = selected.id;
        w->drop_fd = receive_text;
        w->drop_result = pasted;
        md_send(w, MD_PASTE, MD_TEXT, 0, w->generation);
    } else md_key(w, code, down);
}

// A reader retains its own immutable mapping even if the clipboard is
// replaced. Never wait for a pipe reader on the Wayland event thread.
static struct wl_data_source *owner;
static struct md_selection *current;
static struct writer {
    int fd;
    struct md_selection *text;
    size_t offset;
} writers[MD_CLIP_WRITERS];
static int count;

static void retire(int i) {
    close(writers[i].fd);
    md_selection_release(writers[i].text);
    writers[i] = writers[--count];
}
int wayland_clipboard_poll(struct pollfd *fds) {
    for (int i = 0; i < count; ++i) fds[i] = (struct pollfd){writers[i].fd, POLLOUT, 0};
    return count;
}
void wayland_clipboard_flush(struct pollfd *fds, int size) {
    for (int i = size - 1; i >= 0; --i) {
        if (!fds[i].revents) continue;
        struct writer *out = &writers[i];
        ssize_t n = write(out->fd, out->text->bytes + out->offset, out->text->length - out->offset);
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
        if (n <= 0 || (out->offset += n) == out->text->length) retire(i);
    }
}

static void write_snapshot(int fd, struct md_selection *snapshot) {
    if (snapshot && count < MD_CLIP_WRITERS && fcntl(fd, F_SETFL, O_NONBLOCK) == 0) {
        writers[count++] = (struct writer){fd, md_selection_retain(snapshot), 0};
        return;
    }
    close(fd);
}
static void send_text(void *data, struct wl_data_source *source, const char *mime, int fd) {
    write_snapshot(fd, source == owner && md_format(mime) == MD_TEXT ? current : NULL);
}
static void cancelled(void *data, struct wl_data_source *source) {
    if (source == owner) {
        md_selection_release(current);
        current = NULL;
        owner = NULL;
    }
    wl_data_source_destroy(source);
}
static void requested(void *data, struct wl_data_source *source, const char *mime) { }
static const struct wl_data_source_listener source_events = {
    .target = requested, .send = send_text, .cancelled = cancelled
};
static void copied(int fd) {
    if (!focused || !serial || !device) { if (fd >= 0) close(fd); return; }
    if (fd < 0) {
        if (owner) {
            wl_data_device_set_selection(device, NULL, serial);
            cancelled(NULL, owner);
        }
        return;
    }
    struct md_selection *text = md_selection_change(current, fd);
    if (!text) return;
    struct wl_data_source *replacement = wl_data_device_manager_create_data_source(manager);
    if (!replacement) { md_selection_release(text); return; }
    struct wl_data_source *previous = owner;
    struct md_selection *old = current;
    current = text;
    owner = replacement;
    wl_data_source_add_listener(owner, &source_events, NULL);
    wl_data_source_offer(owner, "text/plain;charset=utf-8");
    wl_data_source_offer(owner, "text/plain");
    wl_data_source_offer(owner, marker);
    wl_data_device_set_selection(device, owner, serial);
    if (previous) { wl_data_source_destroy(previous); md_selection_release(old); }
}

// The compositor can request data before the user releases the button.
// Retain the pipe, not authority to fetch Android content.
static struct md_selection *exported;
static struct request { int fd; bool text; } waiting[MD_CLIP_WRITERS];
static int requests;
static bool performed, exported_text;

static void deliver(void) {
    while (requests) {
        struct request item = waiting[--requests];
        write_snapshot(item.fd, item.text == exported_text ? exported : NULL);
    }
}
static void drag_end(void *data, struct wl_data_source *source) {
    if (source != drag) return;
    if (window->export_id == drag_id) md_send(window, MD_EXPORT_CANCEL, drag_id, 0, 0);
    wl_data_source_destroy(drag);
    drag = NULL;
    if (exported) md_selection_release(exported);
    exported = NULL;
    deliver();
}
static void drag_result(int fd, bool text) {
    if (!drag) { if (fd >= 0) close(fd); return; }
    exported_text = text;
    if (fd >= 0) exported = md_selection_change(NULL, fd);
    if (exported) deliver();
    else drag_end(NULL, drag);
}
static void drag_send(void *data, struct wl_data_source *source, const char *mime, int fd) {
    enum md_format format = md_format(mime);
    if (source != drag || (format != MD_FILES && format != MD_TEXT)) close(fd);
    else if (!exported && requests < MD_CLIP_WRITERS)
        waiting[requests++] = (struct request){fd, format == MD_TEXT};
    else write_snapshot(fd, (format == MD_TEXT) == exported_text ? exported : NULL);
}
static void drag_performed(void *data, struct wl_data_source *source) {
    if (source != drag || performed) return;
    performed = true;
    md_send(window, MD_EXPORT_DROP, drag_id, 0, 0);
}
static void drag_action(void *data, struct wl_data_source *source, uint32_t action) { }
static const struct wl_data_source_listener drag_events = {
    .target = requested, .send = drag_send, .cancelled = drag_end, .action = drag_action,
    .dnd_drop_performed = drag_performed, .dnd_finished = drag_end
};
static bool start_drag(void) {
    if (!device || !press) return false;
    if (drag) drag_end(NULL, drag);
    drag = wl_data_device_manager_create_data_source(manager);
    if (!drag) return false;
    drag_id = window->export_id;
    performed = false;
    wl_data_source_add_listener(drag, &drag_events, NULL);
    wl_data_source_offer(drag, "text/uri-list");
    if (window->export_text) {
        wl_data_source_offer(drag, "text/plain;charset=utf-8");
        wl_data_source_offer(drag, "text/plain");
    }
    wl_data_source_set_actions(drag, WL_DATA_DEVICE_MANAGER_DND_ACTION_COPY);
    wl_data_device_start_drag(device, drag, target, NULL, press);
    return true;
}

void wayland_drop_open(struct md_window *w, struct wl_data_device_manager *data,
        struct wl_seat *seat, struct wl_surface *surface) {
    signal(SIGPIPE, SIG_IGN);
    window = w;
    manager = data;
    w->clipboard = copied;
    w->start_drag = start_drag;
    w->export_result = drag_result;
    target = surface;
    device = wl_data_device_manager_get_data_device(manager, seat);
    if (device) wl_data_device_add_listener(device, &events, w);
}

void wayland_drop_close(void) {
    if (drag) drag_end(NULL, drag);
    while (count) retire(0);
    if (owner) cancelled(NULL, owner);
    discard(&selected);
    discard(&next);
    discard(&hover);
    discard(&pending);
    if (device) wl_data_device_release(device);
}
