#pragma once
#include "window.h"
#include <wayland-client.h>
#include <poll.h>

enum { MD_CLIP_WRITERS = 4 };
int wayland_clipboard_poll(struct pollfd *fds);
void wayland_clipboard_flush(struct pollfd *fds, int count);
void wayland_clipboard_focus(bool focus, uint32_t serial);
void wayland_clipboard_key(struct md_window *w, uint32_t serial, int code, bool down);
void wayland_button_serial(uint32_t serial, bool primary_press);

void wayland_drop_open(struct md_window *w, struct wl_data_device_manager *manager,
        struct wl_seat *seat, struct wl_surface *surface);
void wayland_drop_close(void);
