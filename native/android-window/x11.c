#define _GNU_SOURCE
#include "window.h"
#include "../magicdesk_unix_connect.h"
#include <X11/Xauth.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <xcb/shm.h>

struct client {
    struct md_window *window;
    xcb_connection_t *x;
    xcb_window_t id;
    xcb_gcontext_t gc;
    xcb_atom_t protocols, close;
    xcb_shm_seg_t segment;
    int completion, depth, density, latest, pending[MD_SLOTS];
};
static struct client app;

// Native Termux and a guest use different filesystem paths for the same
// executor-owned X socket. Never fall back to unauthenticated TCP.
static xcb_connection_t *connect_display(void) {
    const char *display = getenv("DISPLAY");
    const char *dir = getenv("MAGICDESK_X11_TMPDIR");
    const char *auth = getenv("XAUTHORITY");
    if (!display || *display != ':' || !auth || !*auth) return NULL;
    char *end;
    long number = strtol(display + 1, &end, 10);
    if (end == display + 1 || (*end && strcmp(end, ".0")) || number < 0 || number > 65535) return NULL;
    char path[sizeof(((struct sockaddr_un *)0)->sun_path)];
    int n = snprintf(path, sizeof(path), "%s/.X11-unix/X%ld", dir && *dir ? dir : "/tmp", number);
    if (n <= 0 || (size_t)n >= sizeof(path)) return NULL;
    FILE *f = fopen(auth, "rb");
    if (!f) return NULL;
    Xauth *cookie = XauReadAuth(f);
    fclose(f);
    if (!cookie) return NULL;
    xcb_auth_info_t info = {cookie->name_length, cookie->name, cookie->data_length, cookie->data};
    int fd = md_unix_connect(path, MD_UNIX_WAIT);
    xcb_connection_t *x = fd < 0 ? NULL : xcb_connect_to_fd(fd, &info);
    XauDisposeAuth(cookie);
    return x;
}

static xcb_atom_t atom(const char *name) {
    xcb_intern_atom_reply_t *r = xcb_intern_atom_reply(app.x,
            xcb_intern_atom(app.x, 0, strlen(name), name), NULL);
    if (!r) return XCB_NONE;
    xcb_atom_t id = r->atom;
    free(r);
    return id;
}

static bool create_window(struct md_window *w) {
    xcb_connection_t *x = app.x;
    const xcb_setup_t *setup = xcb_get_setup(x);
    xcb_screen_t *screen = xcb_setup_roots_iterator(setup).data;
    if (!screen || screen->root_depth != 24 || setup->image_byte_order != XCB_IMAGE_ORDER_LSB_FIRST) return false;
    const xcb_query_extension_reply_t *shm = xcb_get_extension_data(x, &xcb_shm_id);
    if (!shm || !shm->present) return false;
    app.completion = shm->first_event + XCB_SHM_COMPLETION;
    xcb_shm_query_version_reply_t *v = xcb_shm_query_version_reply(x, xcb_shm_query_version(x), NULL);
    if (!v) return false;
    bool fd_support = v->major_version > 1 || (v->major_version == 1 && v->minor_version >= 2);
    free(v);
    if (!fd_support) return false;
    app.id = xcb_generate_id(x);
    app.gc = xcb_generate_id(x);
    app.depth = screen->root_depth;
    uint32_t mask = XCB_EVENT_MASK_EXPOSURE | XCB_EVENT_MASK_STRUCTURE_NOTIFY | XCB_EVENT_MASK_FOCUS_CHANGE
            | XCB_EVENT_MASK_KEY_PRESS | XCB_EVENT_MASK_KEY_RELEASE | XCB_EVENT_MASK_POINTER_MOTION
            | XCB_EVENT_MASK_BUTTON_PRESS | XCB_EVENT_MASK_BUTTON_RELEASE | XCB_EVENT_MASK_LEAVE_WINDOW;
    int width = md_initial_extent(screen->width_in_pixels, 900);
    int height = md_initial_extent(screen->height_in_pixels, 700);
    xcb_create_window(x, app.depth, app.id, screen->root, 0, 0, width, height, 0,
            XCB_WINDOW_CLASS_INPUT_OUTPUT, screen->root_visual, XCB_CW_EVENT_MASK, &mask);
    xcb_create_gc(x, app.gc, app.id, 0, NULL);
    app.protocols = atom("WM_PROTOCOLS");
    app.close = atom("WM_DELETE_WINDOW");
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, app.protocols, XCB_ATOM_ATOM, 32, 1, &app.close);
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, XCB_ATOM_WM_NAME,
            XCB_ATOM_STRING, 8, strlen(w->title), w->title);
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, atom("_NET_WM_NAME"),
            atom("UTF8_STRING"), 8, strlen(w->title), w->title);
    static const char name[] = "magicdesk-android\0MagicDeskAndroid";
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, XCB_ATOM_WM_CLASS,
            XCB_ATOM_STRING, 8, sizeof(name), name);
    uint32_t hints[18] = { [0] = 1u << 4, [5] = 320, [6] = 320 };
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, XCB_ATOM_WM_NORMAL_HINTS,
            XCB_ATOM_WM_SIZE_HINTS, 32, 18, hints);
    xcb_map_window(x, app.id);
    app.density = md_x11_density(screen->width_in_pixels, screen->width_in_millimeters);
    md_size(w, width, height, 1, app.density);
    return true;
}

static void attach(struct md_window *w, int fd) {
    int copy = dup(fd);
    if (copy < 0) { w->failed = true; return; }
    if (app.segment) xcb_shm_detach(app.x, app.segment);
    app.segment = xcb_generate_id(app.x);
    app.latest = -1;
    memset(app.pending, 0, sizeof(app.pending));
    xcb_shm_attach_fd(app.x, app.segment, copy, 1);
}

static void release_idle(struct md_window *w, int slot) {
    if (slot >= 0 && slot != app.latest && !app.pending[slot])
        md_send(w, MD_RELEASE, w->generation, slot, 0);
}

static void present(struct md_window *w, int slot) {
    int old = app.latest;
    app.latest = slot;
    release_idle(w, old);
    app.pending[slot]++;
    xcb_shm_put_image(app.x, app.id, app.gc, w->width, w->height, 0, 0, w->width, w->height,
            0, 0, app.depth, XCB_IMAGE_FORMAT_Z_PIXMAP, 1, app.segment, slot * w->width * w->height * 4);
}

static void dispatch(struct md_window *w, xcb_generic_event_t *event) {
    int type = event->response_type & 127;
    if (!type) {
        xcb_generic_error_t *e = (void *)event;
        fprintf(stderr, "MagicDesk: X11 error %u on request %u:%u\n", e->error_code, e->major_code, e->minor_code);
        w->failed = true;
    } else if (type == app.completion) {
        xcb_shm_completion_event_t *e = (void *)event;
        if (app.segment && e->shmseg == app.segment) {
            unsigned slot = e->offset / (w->width * w->height * 4);
            if (slot < MD_SLOTS && app.pending[slot]) {
                app.pending[slot]--;
                release_idle(w, slot);
            }
        }
    } else if (type == XCB_EXPOSE) {
        if (!((xcb_expose_event_t *)event)->count && app.latest >= 0) present(w, app.latest);
    } else if (type == XCB_CONFIGURE_NOTIFY) {
        xcb_configure_notify_event_t *e = (void *)event;
        md_size(w, e->width, e->height, 1, app.density);
    } else if (type == XCB_MAP_NOTIFY || type == XCB_UNMAP_NOTIFY) {
        md_send(w, MD_VISIBLE, type == XCB_MAP_NOTIFY, 0, 0);
    } else if (type == XCB_FOCUS_IN || type == XCB_FOCUS_OUT) {
        md_focus(w, type == XCB_FOCUS_IN);
    } else if (type == XCB_BUTTON_PRESS || type == XCB_BUTTON_RELEASE) {
        xcb_button_press_event_t *e = (void *)event;
        bool down = type == XCB_BUTTON_PRESS;
        if (e->detail == 1) md_pointer(w, down ? MD_PRESS : MD_RELEASE_BUTTON, e->event_x, e->event_y);
        if (e->detail == 3) md_key(w, 1, down);
        if (down && (e->detail == 4 || e->detail == 5))
            md_send(w, MD_SCROLL, e->detail == 4 ? 120 : -120, e->event_x, e->event_y);
    } else if (type == XCB_MOTION_NOTIFY) {
        xcb_motion_notify_event_t *e = (void *)event;
        md_pointer(w, MD_HOVER, e->event_x, e->event_y);
    } else if (type == XCB_LEAVE_NOTIFY && !w->dragging) {
        md_pointer(w, MD_LEAVE, 0, 0);
    } else if (type == XCB_KEY_PRESS || type == XCB_KEY_RELEASE) {
        md_key(w, ((xcb_key_press_event_t *)event)->detail - 8, type == XCB_KEY_PRESS);
    } else if (type == XCB_CLIENT_MESSAGE) {
        xcb_client_message_event_t *e = (void *)event;
        if (e->type == app.protocols && e->data.data32[0] == app.close) w->closed = true;
    } else if (type == XCB_DESTROY_NOTIFY) w->closed = true;
}

void md_activate(const char *token) {
    (void)token;
    xcb_screen_t *screen = xcb_setup_roots_iterator(xcb_get_setup(app.x)).data;
    xcb_client_message_event_t request = {
        .response_type = XCB_CLIENT_MESSAGE, .format = 32, .window = app.id,
        .type = atom("_NET_ACTIVE_WINDOW"), .data.data32 = {1, XCB_CURRENT_TIME}
    };
    xcb_send_event(app.x, 0, screen->root,
            XCB_EVENT_MASK_SUBSTRUCTURE_REDIRECT | XCB_EVENT_MASK_SUBSTRUCTURE_NOTIFY, (const char *)&request);
}

int md_run(struct md_window *w) {
    app = (struct client){ .window = w, .x = connect_display(), .latest = -1 };
    if (!app.x || xcb_connection_has_error(app.x) || !create_window(w)) {
        fputs("MagicDesk: cannot open local X11 display with MIT-SHM 1.2\n", stderr);
        if (app.x) xcb_disconnect(app.x);
        return 1;
    }
    struct pollfd fds[] = {{xcb_get_file_descriptor(app.x), POLLIN, 0}, {w->socket, POLLIN, 0}};
    while (!w->closed && !w->failed) {
        xcb_generic_event_t *e;
        while ((e = xcb_poll_for_event(app.x))) { dispatch(w, e); free(e); }
        if (w->closed || w->failed) break;
        if (xcb_flush(app.x) <= 0 || xcb_connection_has_error(app.x)) { w->failed = true; break; }
        // EVENT_WAIT: frames, X events or either peer closing; no idle wakeups.
        if (poll(fds, 2, -1) < 0) { if (errno != EINTR) w->failed = true; continue; }
        if (fds[1].revents) md_receive(w, attach, present);
    }
    xcb_disconnect(app.x);
    return w->failed ? 1 : 0;
}
