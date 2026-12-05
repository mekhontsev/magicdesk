#define _POSIX_C_SOURCE 200809L
#include "wlr-foreign-toplevel-management-unstable-v1-protocol.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>
#include <wayland-server.h>

int toplevel_cli_main(int argc, char **argv);
static char title[1200];
static int requests;
static void fullscreen(struct wl_client *client, struct wl_resource *handle, struct wl_resource *output) {
    (void)client;
    assert(wl_resource_get_user_data(handle) == title && !output);
    requests++;
}
static const struct zwlr_foreign_toplevel_handle_v1_interface actions = {.set_fullscreen = fullscreen};
static void bind_manager(struct wl_client *client, void *data, uint32_t version, uint32_t id) {
    (void)data;
    struct wl_resource *manager = wl_resource_create(client, &zwlr_foreign_toplevel_manager_v1_interface, version, id);
    assert(manager);
    for (int i = 0; i <= 256; ++i) {
        struct wl_resource *h = wl_resource_create(client, &zwlr_foreign_toplevel_handle_v1_interface, version, 0);
        assert(h);
        wl_resource_set_implementation(h, &actions, i == 256 ? title : NULL, NULL);
        zwlr_foreign_toplevel_manager_v1_send_toplevel(manager, h);
        zwlr_foreign_toplevel_handle_v1_send_title(h, i == 256 ? title : "other");
        zwlr_foreign_toplevel_handle_v1_send_done(h);
    }
}
static void disconnected(struct wl_listener *listener, void *client) {
    (void)listener;
    wl_display_terminate(wl_client_get_display(client));
}
static void check(int version, char *action, int expected) {
    int pair[2], status;
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
    pid_t pid = fork();
    assert(pid >= 0);
    if (!pid) {
        close(pair[0]);
        char fd[32];
        snprintf(fd, sizeof fd, "%d", pair[1]);
        assert(setenv("WAYLAND_SOCKET", fd, 1) == 0);
        assert(freopen("/dev/null", "w", stdout));
        char *args[] = {"toplevel", title, action, NULL};
        _exit(toplevel_cli_main(3, args));
    }
    close(pair[1]);
    struct wl_display *display = wl_display_create();
    assert(display && wl_global_create(display, &zwlr_foreign_toplevel_manager_v1_interface, version, NULL, bind_manager));
    struct wl_client *client = wl_client_create(display, pair[0]);
    struct wl_listener end = {.notify = disconnected};
    assert(client);
    wl_client_add_destroy_listener(client, &end);
    requests = 0;
    // EVENT_WAIT: the standalone client's disconnect ends dispatch; CTest bounds protocol stalls.
    wl_display_run(display);
    assert(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == expected);
    assert(requests == (expected == 0));
    wl_display_destroy(display);
}
int main(void) {
    memset(title, 'A', sizeof title - 1);
    check(3, "fullscreen", 0);
    check(1, "fullscreen", 6);
    check(3, "activate", 6);
    return 0;
}
