#define WLR_USE_UNSTABLE
#include "wayland_internal.h"
#include <wlr/types/wlr_output_layout.h>
#include <assert.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <wayland-client.h>

static void sync_done(void *data, struct wl_callback *callback, uint32_t serial) {
    (void)serial;
    *(bool *)data = true;
    wl_callback_destroy(callback);
}
static const struct wl_callback_listener sync_listener = {.done = sync_done};

int main(void) {
    const char *temporary = getenv("TMPDIR");
    char directory[4096];
    snprintf(directory, sizeof(directory), "%s/mdw-smoke-XXXXXX", temporary ? temporary : "/tmp");
    assert(mkdtemp(directory));
    assert(setenv("XDG_RUNTIME_DIR", directory, 1) == 0);
    for (int iteration = 0; iteration < 2; ++iteration) {
        MdwServer *server = mdw_server_create(false);
        assert(server);
        assert(!mdw_server_initial_output(server, 0, 700, 1));
        assert(!mdw_server_initial_output(server, 900, 700, 0));
        assert(mdw_server_initial_output(server, 900, 700, 1.5));
        assert(!mdw_server_initial_output(server, 900, 700, 1));
        assert(wlr_output_layout_get(server->output_layout, server->initial_output));
        assert(server->initial_output->width == 900 && server->initial_output->scale == 1.5);
        assert(!server->initial_output->swapchain && !server->initial_output->renderer);
        struct wlr_output *primary = mdw_monitor_acquire(server, 100, 80);
        struct wlr_output *secondary = mdw_monitor_acquire(server, 200, 160);
        assert(primary == server->initial_output && secondary && secondary != primary);
        mdw_monitor_release(server, primary);
        assert(wlr_output_layout_get(server->output_layout, primary));
        assert(mdw_monitor_acquire(server, 300, 240) == primary);
        mdw_monitor_release(server, secondary);
        mdw_monitor_release(server, primary);
        struct wl_display *client = wl_display_connect(mdw_server_socket(server));
        assert(client);
        assert(mdw_server_dispatch(server, 0) >= 0);
        bool done = false;
        struct wl_callback *sync = wl_display_sync(client);
        assert(sync && wl_callback_add_listener(sync, &sync_listener, &done) == 0);
        assert(wl_display_flush(client) >= 0);
        assert(mdw_server_dispatch(server, 0) >= 0);
        struct pollfd reply = {.fd = wl_display_get_fd(client), .events = POLLIN};
        assert(poll(&reply, 1, 0) == 1 && (reply.revents & POLLIN));
        assert(wl_display_dispatch(client) >= 0 && done);
        wl_display_disconnect(client);
        mdw_server_destroy(server);
    }
    assert(rmdir(directory) == 0);
    puts("Wayland/Pixman server lifecycle passed");
    return 0;
}
