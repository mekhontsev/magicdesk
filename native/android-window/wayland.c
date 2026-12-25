#include "window.h"
#include "viewporter-client-protocol.h"
#include "xdg-activation-v1-client-protocol.h"
#include "xdg-shell-client-protocol.h"
#include "xdg-decoration-unstable-v1-client-protocol.h"
#include <errno.h>
#include <linux/input-event-codes.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <wayland-client.h>
#include <wayland-cursor.h>
#include "wayland-drop.h"

// One process per toplevel. Wayland owns presentation and seat focus; the
// shared client owns the Android connection and the pending input gesture.
struct client {
    struct wl_compositor *compositor;
    struct wl_shm *shm;
    struct wl_output *output;
    int output_w, output_h, output_scale;
    bool rotated;
    struct wl_seat *seat;
    struct wl_data_device_manager *data;
    struct wl_keyboard *keyboard;
    struct wl_pointer *pointer;
    struct wl_surface *surface, *cursor;
    struct wl_cursor_theme *theme;
    struct xdg_wm_base *wm;
    struct xdg_toplevel *toplevel;
    struct wp_viewporter *viewporter;
    struct wp_viewport *viewport;
    struct xdg_activation_v1 *activation;
    struct zxdg_decoration_manager_v1 *decorations;
    struct wl_buffer *buffers[MD_SLOTS];
    int width, height, preferred_scale, x, y;
    int surface_width, surface_height, surface_scale;
    int restore_width, restore_height;
    bool fullscreen;
    bool configured, suspended;
};
static struct client app;

static void release(void *data, struct wl_buffer *buffer) {
    struct md_window *w = data;
    for (int i = 0; i < MD_SLOTS; i++) {
        if (app.buffers[i] == buffer) md_send(w, MD_RELEASE, w->generation, i, 0);
    }
}
static const struct wl_buffer_listener buffer_events = { .release = release };

static void drop_buffers(void) {
    for (int i = 0; i < MD_SLOTS; i++) {
        if (app.buffers[i]) wl_buffer_destroy(app.buffers[i]);
        app.buffers[i] = NULL;
    }
}

static void attach(struct md_window *w, int fd) {
    drop_buffers();
    int size = w->width * w->height * 4;
    struct wl_shm_pool *pool = wl_shm_create_pool(app.shm, fd, MD_SLOTS * size);
    if (!pool) { w->failed = true; return; }
    for (int i = 0; i < MD_SLOTS; i++) {
        app.buffers[i] = wl_shm_pool_create_buffer(pool, i * size, w->width, w->height,
                w->width * 4, WL_SHM_FORMAT_XRGB8888);
        if (!app.buffers[i]) { w->failed = true; break; }
        wl_buffer_add_listener(app.buffers[i], &buffer_events, w);
    }
    wl_shm_pool_destroy(pool);
}

static bool update_surface_geometry(const struct md_window *w) {
    if (app.surface_width == app.width && app.surface_height == app.height
            && app.surface_scale == w->scale) return false;
    app.surface_width = app.width;
    app.surface_height = app.height;
    app.surface_scale = w->scale;
    wl_surface_set_buffer_scale(app.surface, w->scale);
    if (app.viewport) wp_viewport_set_destination(app.viewport, app.width, app.height);
    return true;
}

static void present(struct md_window *w, int slot) {
    // A previous configure may still have a frame in flight at a different scale.
    if (w->width != w->requested_width || w->height != w->requested_height || app.suspended) {
        md_send(w, MD_RELEASE, w->generation, slot, 0);
        return;
    }
    update_surface_geometry(w);
    wl_surface_attach(app.surface, app.buffers[slot], 0, 0);
    wl_surface_damage_buffer(app.surface, 0, 0, w->width, w->height);
    wl_surface_commit(app.surface);
}

static void resize(struct md_window *w) {
    if (!app.configured) return;
    int width = w->requested_width, height = w->requested_height;
    md_size(w, app.width, app.height, app.preferred_scale, 160);
    if (!app.viewport) {
        // A compositor without viewporter can only show a smaller surface.
        w->logical_width = w->requested_width / w->scale;
        w->logical_height = w->requested_height / w->scale;
    } else if (app.surface_scale && w->requested_width == width && w->requested_height == height
            && w->width == width && w->height == height && update_surface_geometry(w)) {
        // Different logical extents can round to the same Android frame.
        // The current buffer is still valid, and no new one may arrive.
        wl_surface_commit(app.surface);
    }
}
static void preferred_scale(void *data, struct wl_surface *surface, int32_t scale) {
    if (scale >= 1 && scale <= 4) {
        app.preferred_scale = scale;
        resize(data);
    }
}
static void output(void *data, struct wl_surface *surface, struct wl_output *output) { }
static void transform(void *data, struct wl_surface *surface, uint32_t transform) { }
static const struct wl_surface_listener surface_events = {
    .enter = output, .leave = output, .preferred_buffer_scale = preferred_scale,
    .preferred_buffer_transform = transform
};

// Before the first map there is no surface.enter. The first advertised
// output is only a sizing hint, never a request to place the window on it.
static void geometry(void *data, struct wl_output *output, int32_t x, int32_t y, int32_t width,
        int32_t height, int32_t subpixel, const char *make, const char *model, int32_t transform) {
    app.rotated = (transform & 1) != 0;
}
static void mode(void *data, struct wl_output *output, uint32_t flags,
        int32_t width, int32_t height, int32_t refresh) {
    if (flags & WL_OUTPUT_MODE_CURRENT) { app.output_w = width; app.output_h = height; }
}
static void output_scale(void *data, struct wl_output *output, int32_t scale) {
    if (scale > 0) app.output_scale = scale;
}
static void output_done(void *data, struct wl_output *output) {
    if (app.configured) return;
    int width = (app.rotated ? app.output_h : app.output_w) / app.output_scale;
    int height = (app.rotated ? app.output_w : app.output_h) / app.output_scale;
    struct md_extent size = md_initial_size(width, height, 160);
    app.width = size.width;
    app.height = size.height;
    if (wl_compositor_get_version(app.compositor) < 6 && app.output_scale <= 4)
        app.preferred_scale = app.output_scale;
}
static const struct wl_output_listener output_events = {
    .geometry = geometry, .mode = mode, .scale = output_scale, .done = output_done
};

static void configure(void *data, struct xdg_surface *surface, uint32_t serial) {
    xdg_surface_ack_configure(surface, serial);
    app.configured = true;
    resize(data);
}
static const struct xdg_surface_listener configure_events = { .configure = configure };
static void toplevel_configure(void *data, struct xdg_toplevel *toplevel, int32_t width,
        int32_t height, struct wl_array *states) {
    bool suspended = false, fullscreen = false;
    uint32_t *state;
    wl_array_for_each(state, states) {
        if (*state == XDG_TOPLEVEL_STATE_SUSPENDED) suspended = true;
        if (*state == XDG_TOPLEVEL_STATE_FULLSCREEN) fullscreen = true;
    }
    if (fullscreen && !app.fullscreen) {
        app.restore_width = app.width;
        app.restore_height = app.height;
    } else if (!fullscreen && app.fullscreen) {
        app.width = app.restore_width;
        app.height = app.restore_height;
    }
    app.fullscreen = fullscreen;
    md_observe_fullscreen(data, fullscreen);
    if (width > 0) app.width = width;
    if (height > 0) app.height = height;
    if (suspended != app.suspended) {
        app.suspended = suspended;
        md_send(data, MD_VISIBLE, !suspended, 0, 0);
    }
}
static void close_window(void *data, struct xdg_toplevel *toplevel) {
    ((struct md_window *)data)->closed = true;
}
static void bounds(void *data, struct xdg_toplevel *toplevel, int32_t width, int32_t height) {
    if (app.configured) return;
    if (width >= 320 && width < app.width) app.width = width;
    if (height >= 320 && height < app.height) app.height = height;
}
static void capabilities(void *data, struct xdg_toplevel *toplevel, struct wl_array *caps) { }
static const struct xdg_toplevel_listener toplevel_events = {
    .configure = toplevel_configure, .close = close_window, .configure_bounds = bounds,
    .wm_capabilities = capabilities
};

static void keymap(void *data, struct wl_keyboard *keyboard, uint32_t format, int fd, uint32_t size) {
    // Send raw Linux scan codes; the focused Android application owns text handling.
    close(fd);
}
static void key_enter(void *data, struct wl_keyboard *keyboard, uint32_t serial,
        struct wl_surface *surface, struct wl_array *held) {
    wayland_clipboard_focus(true, serial);
    md_focus(data, true);
}
static void key_leave(void *data, struct wl_keyboard *keyboard, uint32_t serial,
        struct wl_surface *surface) {
    wayland_clipboard_focus(false, serial);
    md_focus(data, false);
}
static void key(void *data, struct wl_keyboard *keyboard, uint32_t serial, uint32_t time,
        uint32_t code, uint32_t state) {
    wayland_clipboard_key(data, serial, code, state == WL_KEYBOARD_KEY_STATE_PRESSED);
}
static void modifiers(void *data, struct wl_keyboard *keyboard, uint32_t serial,
        uint32_t depressed, uint32_t latched, uint32_t locked, uint32_t group) { }
static const struct wl_keyboard_listener key_events = {
    .keymap = keymap, .enter = key_enter, .leave = key_leave, .key = key, .modifiers = modifiers
};

static void pointer_motion(void *data, struct wl_pointer *pointer, uint32_t time, wl_fixed_t x, wl_fixed_t y) {
    struct md_window *w = data;
    app.x = wl_fixed_to_int(x);
    app.y = wl_fixed_to_int(y);
    md_pointer(w, MD_HOVER, app.x, app.y);
}
static void pointer_enter(void *data, struct wl_pointer *pointer, uint32_t serial,
        struct wl_surface *surface, wl_fixed_t x, wl_fixed_t y) {
    pointer_motion(data, pointer, 0, x, y);
    if (!app.theme) app.theme = wl_cursor_theme_load(NULL, 24, app.shm);
    if (!app.theme) return;
    struct wl_cursor *arrow = wl_cursor_theme_get_cursor(app.theme, "left_ptr");
    if (!arrow || !arrow->image_count) return;
    struct wl_cursor_image *image = arrow->images[0];
    struct wl_buffer *buffer = wl_cursor_image_get_buffer(image);
    if (!buffer) return;
    if (!app.cursor) app.cursor = wl_compositor_create_surface(app.compositor);
    if (!app.cursor) return;
    wl_pointer_set_cursor(pointer, serial, app.cursor, image->hotspot_x, image->hotspot_y);
    wl_surface_attach(app.cursor, buffer, 0, 0);
    wl_surface_damage_buffer(app.cursor, 0, 0, image->width, image->height);
    wl_surface_commit(app.cursor);
}
static void pointer_leave(void *data, struct wl_pointer *pointer, uint32_t serial,
        struct wl_surface *surface) { md_pointer(data, MD_LEAVE, 0, 0); }
static void pointer_button(void *data, struct wl_pointer *pointer, uint32_t serial,
        uint32_t time, uint32_t button, uint32_t state) {
    bool down = state == WL_POINTER_BUTTON_STATE_PRESSED;
    wayland_button_serial(serial, down && button == BTN_LEFT);
    struct md_window *w = data;
    if (button == BTN_LEFT) md_pointer(w, down ? MD_PRESS : MD_RELEASE_BUTTON, app.x, app.y);
    if (button == BTN_RIGHT) md_key(data, KEY_ESC, down);
}
static void axis(void *data, struct wl_pointer *pointer, uint32_t time, uint32_t axis, wl_fixed_t value) {
    struct md_window *w = data;
    if (axis == WL_POINTER_AXIS_VERTICAL_SCROLL)
        md_scroll(w, (int)(-12 * wl_fixed_to_double(value)), app.x, app.y);
}
static const struct wl_pointer_listener pointer_events = {
    .enter = pointer_enter, .leave = pointer_leave, .motion = pointer_motion,
    .button = pointer_button, .axis = axis
};
static void seat(void *data, struct wl_seat *seat, uint32_t capabilities) {
    if (capabilities & WL_SEAT_CAPABILITY_KEYBOARD) {
        if (!app.keyboard) {
            app.keyboard = wl_seat_get_keyboard(seat);
            wl_keyboard_add_listener(app.keyboard, &key_events, data);
        }
    } else if (app.keyboard) {
        md_focus(data, false);
        wl_keyboard_destroy(app.keyboard);
        app.keyboard = NULL;
    }
    if (capabilities & WL_SEAT_CAPABILITY_POINTER) {
        if (!app.pointer) {
            app.pointer = wl_seat_get_pointer(seat);
            wl_pointer_add_listener(app.pointer, &pointer_events, data);
        }
    } else if (app.pointer) {
        pointer_leave(data, app.pointer, 0, NULL);
        wl_pointer_destroy(app.pointer);
        app.pointer = NULL;
    }
}
static const struct wl_seat_listener seat_events = { .capabilities = seat };
static void ping(void *data, struct xdg_wm_base *wm, uint32_t serial) { xdg_wm_base_pong(wm, serial); }
static const struct xdg_wm_base_listener wm_events = { .ping = ping };
void md_request_fullscreen(bool enable) {
    if (enable) xdg_toplevel_set_fullscreen(app.toplevel, NULL);
    else xdg_toplevel_unset_fullscreen(app.toplevel);
}
void md_activate(const char *token) {
    if (app.activation && token && *token) xdg_activation_v1_activate(app.activation, token, app.surface);
}
static void global(void *data, struct wl_registry *registry, uint32_t name, const char *type, uint32_t version) {
    if (!strcmp(type, "wl_compositor") && version >= 4) {
        app.compositor = wl_registry_bind(registry, name, &wl_compositor_interface, version < 6 ? version : 6);
    } else if (!strcmp(type, "wp_viewporter")) {
        app.viewporter = wl_registry_bind(registry, name, &wp_viewporter_interface, 1);
    } else if (!strcmp(type, "wl_shm")) {
        app.shm = wl_registry_bind(registry, name, &wl_shm_interface, 1);
    } else if (!strcmp(type, "wl_output") && version >= 2 && !app.output) {
        app.output = wl_registry_bind(registry, name, &wl_output_interface, 2);
        wl_output_add_listener(app.output, &output_events, data);
    } else if (!strcmp(type, "xdg_wm_base")) {
        app.wm = wl_registry_bind(registry, name, &xdg_wm_base_interface, version < 6 ? version : 6);
        xdg_wm_base_add_listener(app.wm, &wm_events, data);
    } else if (!strcmp(type, "xdg_activation_v1")) {
        app.activation = wl_registry_bind(registry, name, &xdg_activation_v1_interface, 1);
    } else if (!strcmp(type, "zxdg_decoration_manager_v1")) {
        app.decorations = wl_registry_bind(registry, name, &zxdg_decoration_manager_v1_interface, 1);
    } else if (!strcmp(type, "wl_data_device_manager") && version >= 3 && !app.data) {
        app.data = wl_registry_bind(registry, name, &wl_data_device_manager_interface, 3);
    } else if (!strcmp(type, "wl_seat") && !app.seat) {
        app.seat = wl_registry_bind(registry, name, &wl_seat_interface, 1);
        wl_seat_add_listener(app.seat, &seat_events, data);
    }
}
static void removed(void *data, struct wl_registry *registry, uint32_t name) { }
static const struct wl_registry_listener registry_events = { .global = global, .global_remove = removed };

static void dispatch(struct md_window *w, struct wl_display *display) {
    struct pollfd fds[2 + MD_CLIP_WRITERS] = {{wl_display_get_fd(display), POLLIN, 0}, {w->socket, POLLIN, 0}};
    while (!w->closed && !w->failed) {
        if (wl_display_prepare_read(display) < 0) {
            if (wl_display_dispatch_pending(display) < 0) w->failed = true;
            continue;
        }
        fds[0].events = POLLIN;
        if (wl_display_flush(display) < 0) {
            if (errno != EAGAIN) { wl_display_cancel_read(display); w->failed = true; break; }
            fds[0].events |= POLLOUT;
        }
        // EVENT_WAIT: Wayland I/O, frame availability or disconnection.
        int writers = wayland_clipboard_poll(fds + 2);
        if (poll(fds, 2 + writers, -1) < 0) {
            w->failed = errno != EINTR;
            wl_display_cancel_read(display);
            continue;
        }
        if (writers) wayland_clipboard_flush(fds + 2, writers);
        if (fds[0].revents & (POLLIN | POLLHUP | POLLERR | POLLNVAL)) {
            if (wl_display_read_events(display) < 0 || wl_display_dispatch_pending(display) < 0) {
                w->failed = true;
                break;
            }
        } else wl_display_cancel_read(display);
        if (fds[1].revents && !w->closed && !w->failed) md_receive(w, attach, present);
    }
}

int md_run(struct md_window *w) {
    struct md_extent size = md_initial_size(0, 0, 160);
    app = (struct client){.width = size.width, .height = size.height, .preferred_scale = 1, .output_scale = 1};
    struct wl_display *display = wl_display_connect(NULL);
    if (!display) { perror("MagicDesk: Wayland display"); return 1; }
    struct wl_registry *registry = wl_display_get_registry(display);
    wl_registry_add_listener(registry, &registry_events, w);
    if (wl_display_roundtrip(display) < 0 || !app.compositor || !app.shm || !app.wm) {
        fputs("MagicDesk: requires Wayland compositor v4, wl_shm and xdg-shell\n", stderr);
        wl_display_disconnect(display);
        return 1;
    }
    app.surface = wl_compositor_create_surface(app.compositor);
    if (app.data && app.seat) wayland_drop_open(w, app.data, app.seat, app.surface);
    if (app.viewporter) app.viewport = wp_viewporter_get_viewport(app.viewporter, app.surface);
    wl_surface_add_listener(app.surface, &surface_events, w);
    struct xdg_surface *surface = xdg_wm_base_get_xdg_surface(app.wm, app.surface);
    xdg_surface_add_listener(surface, &configure_events, w);
    struct xdg_toplevel *toplevel = app.toplevel = xdg_surface_get_toplevel(surface);
    xdg_toplevel_add_listener(toplevel, &toplevel_events, w);
    md_send(w, MD_CLIENT, getpid(), (int32_t)wl_proxy_get_id((struct wl_proxy *)toplevel), 0);
    xdg_toplevel_set_title(toplevel, w->title);
    xdg_toplevel_set_app_id(toplevel, w->app_id);
    xdg_toplevel_set_min_size(toplevel, 320, 320);
    if (w->fullscreen) md_request_fullscreen(true);
    struct zxdg_toplevel_decoration_v1 *decoration = NULL;
    if (app.decorations) {
        decoration = zxdg_decoration_manager_v1_get_toplevel_decoration(app.decorations, toplevel);
        zxdg_toplevel_decoration_v1_set_mode(decoration, ZXDG_TOPLEVEL_DECORATION_V1_MODE_SERVER_SIDE);
    }
    wl_surface_commit(app.surface);
    md_activate(getenv("XDG_ACTIVATION_TOKEN"));
    dispatch(w, display);
    drop_buffers();
    if (decoration) zxdg_toplevel_decoration_v1_destroy(decoration);
    if (app.decorations) zxdg_decoration_manager_v1_destroy(app.decorations);
    if (app.activation) xdg_activation_v1_destroy(app.activation);
    if (app.pointer) wl_pointer_destroy(app.pointer);
    if (app.keyboard) wl_keyboard_destroy(app.keyboard);
    wayland_drop_close();
    if (app.data) wl_data_device_manager_destroy(app.data);
    if (app.seat) wl_seat_destroy(app.seat);
    if (app.cursor) wl_surface_destroy(app.cursor);
    if (app.theme) wl_cursor_theme_destroy(app.theme);
    xdg_toplevel_destroy(toplevel);
    if (app.viewport) wp_viewport_destroy(app.viewport);
    if (app.viewporter) wp_viewporter_destroy(app.viewporter);
    xdg_surface_destroy(surface);
    wl_surface_destroy(app.surface);
    xdg_wm_base_destroy(app.wm);
    wl_shm_destroy(app.shm);
    if (app.output) wl_output_destroy(app.output);
    wl_compositor_destroy(app.compositor);
    wl_registry_destroy(registry);
    wl_display_disconnect(display);
    return w->failed ? 1 : 0;
}
