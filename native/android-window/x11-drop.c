#define _GNU_SOURCE
#include "x11-drop.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

enum { AWARE, ENTER, POSITION, STATUS, LEAVE, DROP, FINISHED, COPY, SELECTION, TYPES,
    PROPERTY, INCR, FILES, PNG, HTML, UTF8, UTF8_TEXT, TEXT, ATOMS };
static const char *names[ATOMS] = {
    "XdndAware", "XdndEnter", "XdndPosition", "XdndStatus", "XdndLeave", "XdndDrop",
    "XdndFinished", "XdndActionCopy", "XdndSelection", "XdndTypeList", "_MAGICDESK_DROP",
    "INCR", "text/uri-list", "image/png", "text/html", "UTF8_STRING", "text/plain;charset=utf-8", "text/plain"
};
static struct md_window *window;
static xcb_connection_t *display;
static xcb_window_t destination;
static xcb_atom_t atoms[ATOMS];
static struct {
    xcb_window_t source;
    xcb_atom_t type;
    enum md_format format;
    int64_t deadline;
    bool incremental;
    char *bytes;
    size_t size, offset;
    int fd;
} drag = {.fd = -1};

static int64_t now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

void x11_drop_open(struct md_window *w, xcb_connection_t *x, xcb_window_t target) {
    window = w;
    display = x;
    destination = target;
    xcb_intern_atom_cookie_t requests[ATOMS];
    for (int i = 0; i < ATOMS; i++) requests[i] = xcb_intern_atom(x, 0, strlen(names[i]), names[i]);
    for (int i = 0; i < ATOMS; i++) {
        xcb_intern_atom_reply_t *r = xcb_intern_atom_reply(x, requests[i], NULL);
        if (!r) return;
        atoms[i] = r->atom;
        free(r);
    }
    uint32_t version = 5;
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, target, atoms[AWARE], XCB_ATOM_ATOM, 32, 1, &version);
}

void x11_drop_close(void) {
    if (drag.fd >= 0) close(drag.fd);
    free(drag.bytes);
    memset(&drag, 0, sizeof(drag));
    drag.fd = -1;
}

static void reply(xcb_window_t source, int message, bool accepted) {
    xcb_client_message_event_t event = {
        .response_type = XCB_CLIENT_MESSAGE, .format = 32, .window = source, .type = atoms[message],
        .data.data32 = {destination, accepted, 0, 0, 0}
    };
    if (accepted) event.data.data32[message == STATUS ? 4 : 2] = atoms[COPY];
    xcb_send_event(display, 0, source, 0, (const char *)&event);
}

static void finish(bool accepted) {
    reply(drag.source, FINISHED, accepted);
    x11_drop_close();
}

int x11_drop_timeout(void) {
    if (!drag.deadline) return -1;
    // EVENT_WAIT: a selection owner that never replies loses this drop, not the window.
    int64_t remaining = drag.deadline - now();
    if (remaining > 0) return (int)remaining;
    finish(false);
    return 0;
}

int x11_drop_output(void) { return drag.fd; }
void x11_drop_write(void) {
    if (drag.fd < 0) return;
    ssize_t n = send(drag.fd, drag.bytes + drag.offset, drag.size - drag.offset, MSG_NOSIGNAL | MSG_DONTWAIT);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
    if (n > 0) drag.offset += n;
    if (n <= 0 || drag.offset == drag.size) {
        close(drag.fd);
        drag.fd = -1;
        free(drag.bytes);
        drag.bytes = NULL;
    }
}
static void write_offer(int fd) {
    drag.fd = fd;
    x11_drop_write();
}

static void choose(const uint32_t *types, uint32_t count) {
    for (int i = FILES; i <= TEXT; ++i) {
        for (uint32_t j = 0; j < count; ++j) {
            if (types[j] != atoms[i]) continue;
            drag.type = atoms[i];
            drag.format = md_format(names[i]);
            return;
        }
    }
}

static void message(const xcb_client_message_event_t *e) {
    const uint32_t *d = e->data.data32;
    if (!d[0] || e->format != 32 || e->window != destination) return;
    if (drag.deadline || window->drop_result) {
        if (e->type == atoms[POSITION]) reply(d[0], STATUS, false);
        return;
    }
    if (e->type == atoms[ENTER]) {
        x11_drop_close();
        drag.source = d[0];
        if ((d[1] >> 24) < 3) return;
        if (!(d[1] & 1)) { choose(d + 2, 3); return; }
        xcb_get_property_reply_t *r = xcb_get_property_reply(display,
                xcb_get_property(display, 0, drag.source, atoms[TYPES], XCB_ATOM_ATOM, 0, 256), NULL);
        if (r && r->format == 32 && r->type == XCB_ATOM_ATOM) choose(xcb_get_property_value(r), r->value_len);
        free(r);
    } else if (e->type == atoms[POSITION]) {
        reply(d[0], STATUS, d[0] == drag.source && drag.format);
    } else if (d[0] == drag.source && e->type == atoms[LEAVE]) {
        x11_drop_close();
    } else if (d[0] == drag.source && e->type == atoms[DROP]) {
        if (!drag.format) { finish(false); return; }
        drag.deadline = now() + 10000;
        xcb_convert_selection(display, destination, atoms[SELECTION], drag.type, atoms[PROPERTY], d[2]);
    }
}

static void property(void) {
    // X sends either one property or INCR chunks terminated by an empty property.
    // Never forward a prefix as a complete file list.
    enum { LIMIT = 1024 * 1024 };
    xcb_get_property_reply_t *r = xcb_get_property_reply(display,
            xcb_get_property(display, 1, destination, atoms[PROPERTY], XCB_ATOM_ANY, 0, LIMIT / 4), NULL);
    if (r && !drag.incremental && r->type == atoms[INCR] && r->format == 32) {
        drag.incremental = true;
        free(r);
        return;
    }
    if (!r || r->bytes_after || r->format != 8 || r->type != drag.type || r->value_len > LIMIT - drag.size) {
        free(r);
        xcb_delete_property(display, destination, atoms[PROPERTY]);
        finish(false);
        return;
    }
    if (r->value_len) {
        if (!drag.bytes) drag.bytes = malloc(drag.incremental ? LIMIT : r->value_len);
        if (!drag.bytes) { free(r); finish(false); return; }
        memcpy(drag.bytes + drag.size, xcb_get_property_value(r), r->value_len);
        drag.size += r->value_len;
    }
    bool done = !drag.incremental || !r->value_len;
    free(r);
    if (!done) return;
    if (!drag.size) { finish(false); return; }
    drag.deadline = 0;
    md_drop(window, drag.format, (int)drag.size, write_offer, finish);
}

bool x11_drop_event(xcb_generic_event_t *event) {
    int type = event->response_type & 127;
    if (!type) {
        xcb_generic_error_t *e = (void *)event;
        // The drag source may disappear before a status/finished reply.
        return e->error_code == XCB_WINDOW && e->major_code == XCB_SEND_EVENT;
    }
    if (type == XCB_CLIENT_MESSAGE) {
        xcb_client_message_event_t *e = (void *)event;
        if (e->type == atoms[POSITION] || e->type == atoms[ENTER]
                || e->type == atoms[LEAVE] || e->type == atoms[DROP]) { message(e); return true; }
    } else if (type == XCB_SELECTION_NOTIFY && drag.deadline && !drag.incremental) {
        xcb_selection_notify_event_t *e = (void *)event;
        if (e->selection == atoms[SELECTION] && e->target == drag.type && e->requestor == destination) {
            if (e->property == atoms[PROPERTY]) property(); else finish(false);
            return true;
        }
    } else if (type == XCB_PROPERTY_NOTIFY && drag.incremental && drag.deadline) {
        xcb_property_notify_event_t *e = (void *)event;
        if (e->atom == atoms[PROPERTY] && e->state == XCB_PROPERTY_NEW_VALUE) { property(); return true; }
    }
    return false;
}
