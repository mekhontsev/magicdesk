#define _GNU_SOURCE
#include "window.h"
#include <unistd.h>
#include "x11-drop.h"
#include "../magicdesk_unix_connect.h"
#include <X11/Xauth.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <xcb/render.h>
#include <xcb/shm.h>

struct client {
    struct md_window *window;
    xcb_connection_t *x;
    xcb_window_t id;
    xcb_gcontext_t gc;
    xcb_atom_t protocols, close, state, fullscreen;
    xcb_render_pictformat_t format;
    xcb_render_picture_t source, destination;
    xcb_pixmap_t pixmap;
    int scaled_width, scaled_height;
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
            | XCB_EVENT_MASK_BUTTON_PRESS | XCB_EVENT_MASK_BUTTON_RELEASE | XCB_EVENT_MASK_LEAVE_WINDOW
            | XCB_EVENT_MASK_PROPERTY_CHANGE;
    app.density = md_x11_density(screen->width_in_pixels, screen->width_in_millimeters);
    struct md_extent size = md_initial_size(screen->width_in_pixels, screen->height_in_pixels, app.density);
    xcb_create_window(x, app.depth, app.id, screen->root, 0, 0, size.width, size.height, 0,
            XCB_WINDOW_CLASS_INPUT_OUTPUT, screen->root_visual, XCB_CW_EVENT_MASK, &mask);
    xcb_create_gc(x, app.gc, app.id, 0, NULL);
    app.protocols = atom("WM_PROTOCOLS");
    app.close = atom("WM_DELETE_WINDOW");
    app.state = atom("_NET_WM_STATE");
    app.fullscreen = atom("_NET_WM_STATE_FULLSCREEN");
    if (w->fullscreen) xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id,
            app.state, XCB_ATOM_ATOM, 32, 1, &app.fullscreen);
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, app.protocols, XCB_ATOM_ATOM, 32, 1, &app.close);
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, XCB_ATOM_WM_NAME,
            XCB_ATOM_STRING, 8, strlen(w->title), w->title);
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, atom("_NET_WM_NAME"),
            atom("UTF8_STRING"), 8, strlen(w->title), w->title);
    char name[2 * sizeof(w->app_id)];
    size_t bytes = strlen(w->app_id) + 1;
    memcpy(name, w->app_id, bytes);
    memcpy(name + bytes, w->app_id, bytes);
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, XCB_ATOM_WM_CLASS,
            XCB_ATOM_STRING, 8, 2 * bytes, name);
    if (w->icon) xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, atom("_NET_WM_ICON"),
            XCB_ATOM_CARDINAL, 32, MD_ICON_WORDS, w->icon);
    uint32_t hints[18] = { [0] = 1u << 4, [5] = 320, [6] = 320 };
    xcb_change_property(x, XCB_PROP_MODE_REPLACE, app.id, XCB_ATOM_WM_NORMAL_HINTS,
            XCB_ATOM_WM_SIZE_HINTS, 32, 18, hints);
    x11_drop_open(w, x, app.id);
    xcb_map_window(x, app.id);
    md_size(w, size.width, size.height, 1, app.density);
    return true;
}

static void attach(struct md_window *w, int fd) {
    int copy = dup(fd);
    if (copy < 0) { w->failed = true; return; }
    if (app.segment) xcb_shm_detach(app.x, app.segment);
    if (app.source) {
        xcb_render_free_picture(app.x, app.source);
        xcb_free_pixmap(app.x, app.pixmap);
        app.source = XCB_NONE;
        app.scaled_width = 0;
    }
    app.segment = xcb_generate_id(app.x);
    app.latest = -1;
    memset(app.pending, 0, sizeof(app.pending));
    xcb_shm_attach_fd(app.x, app.segment, copy, 1);
}

static void release_idle(struct md_window *w, int slot) {
    if (slot >= 0 && slot != app.latest && !app.pending[slot])
        md_send(w, MD_RELEASE, w->generation, slot, 0);
}

// Resolve the actual root visual, and only for the first scaled frame.
static bool prepare_scale(const struct md_window *w) {
    xcb_connection_t *x = app.x;
    if (!app.destination) {
        xcb_visualid_t visual = xcb_setup_roots_iterator(xcb_get_setup(x)).data->root_visual;
        xcb_render_query_pict_formats_reply_t *r = xcb_render_query_pict_formats_reply(x,
                xcb_render_query_pict_formats(x), NULL);
        if (!r) return false;
        xcb_render_pictscreen_iterator_t screens = xcb_render_query_pict_formats_screens_iterator(r);
        if (screens.rem) {
            xcb_render_pictdepth_iterator_t d = xcb_render_pictscreen_depths_iterator(screens.data);
            for (; d.rem; xcb_render_pictdepth_next(&d)) {
                xcb_render_pictvisual_iterator_t v = xcb_render_pictdepth_visuals_iterator(d.data);
                for (; v.rem; xcb_render_pictvisual_next(&v))
                    if (v.data->visual == visual) app.format = v.data->format;
            }
        }
        free(r);
        if (!app.format) return false;
        app.destination = xcb_generate_id(x);
        xcb_render_create_picture(x, app.destination, app.id, app.format, 0, NULL);
    }
    if (!app.source) {
        app.pixmap = xcb_generate_id(x);
        xcb_create_pixmap(x, app.depth, app.pixmap, app.id, w->width, w->height);
        app.source = xcb_generate_id(x);
        xcb_render_create_picture(x, app.source, app.pixmap, app.format, 0, NULL);
        xcb_render_set_picture_filter(x, app.source, 8, "bilinear", 0, NULL);
    }
    if (app.scaled_width != w->logical_width || app.scaled_height != w->logical_height) {
        app.scaled_width = w->logical_width;
        app.scaled_height = w->logical_height;
        xcb_render_transform_t transform = {
            .matrix11 = (w->width << 16) / app.scaled_width,
            .matrix22 = (w->height << 16) / app.scaled_height,
            .matrix33 = 1 << 16
        };
        xcb_render_set_picture_transform(x, app.source, transform);
    }
    return true;
}

static void present(struct md_window *w, int slot) {
    if (w->width != w->requested_width || w->height != w->requested_height) {
        release_idle(w, slot);
        return;
    }
    bool scale = w->width != w->logical_width || w->height != w->logical_height;
    if (scale && !prepare_scale(w)) { w->failed = true; return; }
    int old = app.latest;
    app.latest = slot;
    release_idle(w, old);
    app.pending[slot]++;
    xcb_shm_put_image(app.x, scale ? app.pixmap : app.id, app.gc, w->width, w->height, 0, 0, w->width, w->height,
            0, 0, app.depth, XCB_IMAGE_FORMAT_Z_PIXMAP, 1, app.segment, slot * w->width * w->height * 4);
    if (scale) xcb_render_composite(app.x, XCB_RENDER_PICT_OP_SRC, app.source, XCB_NONE,
            app.destination, 0, 0, 0, 0, 0, 0, w->logical_width, w->logical_height);
}

static void dispatch(struct md_window *w, xcb_generic_event_t *event) {
    if (x11_drop_event(event)) return;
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
    } else if (type == XCB_PROPERTY_NOTIFY && ((xcb_property_notify_event_t *)event)->atom == app.state) {
        xcb_get_property_reply_t *r = xcb_get_property_reply(app.x,
                xcb_get_property(app.x, 0, app.id, app.state, XCB_ATOM_ATOM, 0, 256), NULL);
        if (r) {
            xcb_atom_t *atoms = xcb_get_property_value(r);
            bool enabled = false;
            if (r->format == 32)
                for (uint32_t i = 0; i < r->value_len; i++) enabled |= atoms[i] == app.fullscreen;
            md_observe_fullscreen(w, enabled);
            free(r);
        }
    } else if (type == XCB_EXPOSE) {
        if (!((xcb_expose_event_t *)event)->count && app.latest >= 0) present(w, app.latest);
    } else if (type == XCB_CONFIGURE_NOTIFY) {
        xcb_configure_notify_event_t *e = (void *)event;
        bool resized = w->logical_width != e->width || w->logical_height != e->height;
        md_size(w, e->width, e->height, 1, app.density);
        if (resized && app.latest >= 0 && w->width == w->requested_width && w->height == w->requested_height
                && (w->width != w->logical_width || w->height != w->logical_height)) present(w, app.latest);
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
            md_scroll(w, e->detail == 4 ? 120 : -120, e->event_x, e->event_y);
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

static void wm_request(xcb_atom_t type, uint32_t first, uint32_t second, uint32_t source) {
    xcb_screen_t *screen = xcb_setup_roots_iterator(xcb_get_setup(app.x)).data;
    xcb_client_message_event_t request = {
        .response_type = XCB_CLIENT_MESSAGE, .format = 32, .window = app.id,
        .type = type, .data.data32 = {first, second, 0, source}
    };
    xcb_send_event(app.x, 0, screen->root,
            XCB_EVENT_MASK_SUBSTRUCTURE_REDIRECT | XCB_EVENT_MASK_SUBSTRUCTURE_NOTIFY, (const char *)&request);
}

void md_activate(const char *token) {
    (void)token;
    wm_request(atom("_NET_ACTIVE_WINDOW"), 1, XCB_CURRENT_TIME, 0);
}

void md_request_fullscreen(bool enable) {
    wm_request(app.state, enable, app.fullscreen, 1);
}

int md_run(struct md_window *w) {
    app = (struct client){ .window = w, .x = connect_display(), .latest = -1 };
    if (!app.x || xcb_connection_has_error(app.x) || !create_window(w)) {
        fputs("MagicDesk: cannot open local X11 display with MIT-SHM 1.2\n", stderr);
        if (app.x) xcb_disconnect(app.x);
        return 1;
    }
    md_send(w, MD_CLIENT, getpid(), (int32_t)app.id, 0);
    struct pollfd fds[] = {{xcb_get_file_descriptor(app.x), POLLIN, 0}, {w->socket, POLLIN, 0}, {-1, POLLOUT, 0}};
    while (!w->closed && !w->failed) {
        xcb_generic_event_t *e;
        while ((e = xcb_poll_for_event(app.x))) { dispatch(w, e); free(e); }
        if (w->closed || w->failed) break;
        int timeout = x11_drop_timeout();
        fds[2].fd = x11_drop_output();
        if (xcb_flush(app.x) <= 0 || xcb_connection_has_error(app.x)) { w->failed = true; break; }
        // EVENT_WAIT: frames, X events or either peer closing; no idle wakeups.
        if (poll(fds, fds[2].fd < 0 ? 2 : 3, timeout) < 0) { if (errno != EINTR) w->failed = true; continue; }
        if (fds[2].fd >= 0 && fds[2].revents) x11_drop_write();
        if (fds[1].revents) md_receive(w, attach, present);
    }
    x11_drop_close();
    xcb_disconnect(app.x);
    return w->failed ? 1 : 0;
}
