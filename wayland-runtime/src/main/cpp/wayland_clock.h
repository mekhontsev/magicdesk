#ifndef MAGICDESK_WAYLAND_CLOCK_H
#define MAGICDESK_WAYLAND_CLOCK_H

#include <stdint.h>
#include <stdbool.h>
struct wl_event_loop;
struct wlr_backend;
struct wlr_output;
struct wlr_output_state;

/* Host requests are one-shot and must not deliver a tick synchronously. */
struct wlr_backend *mdw_clock_create(struct wl_event_loop *loop);
struct wlr_output *mdw_clock_output(struct wlr_backend *backend, unsigned width, unsigned height);
/* Rates are in mHz. Zero selects the independent default or follows the host
 * for a single output. A different rate runs on its own monotonic deadlines. */
bool mdw_clock_set_host(struct wlr_backend *backend, int refresh, void (*request)(void *), void *context);
bool mdw_clock_set_refresh(struct wlr_output *output, int refresh);
int mdw_clock_refresh(struct wlr_output *output);
bool mdw_clock_commit_geometry(struct wlr_output *output, struct wlr_output_state *state);
void mdw_clock_tick(struct wlr_backend *backend, int64_t time_ns);
bool mdw_clock_frame_ready(struct wlr_output *output);

#endif
