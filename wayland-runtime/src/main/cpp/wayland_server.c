#include "wayland_internal.h"
#include "wayland_clock.h"
#include "hosted_window_size.h"
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <linux/input-event-codes.h>
#include <time.h>
#include <sys/socket.h>
#include <unistd.h>
#include <wayland-server-core.h>
#include <wlr/backend.h>
#include <wlr/interfaces/wlr_keyboard.h>
#include <wlr/render/allocator.h>
#include <wlr/render/swapchain.h>
#include <wlr/types/wlr_buffer.h>
#include <wlr/types/wlr_compositor.h>
#include <wlr/types/wlr_data_device.h>
#include <wlr/types/wlr_output_layout.h>
#include <wlr/types/wlr_xdg_output_v1.h>
#include <wlr/types/wlr_scene.h>
#include <wlr/types/wlr_subcompositor.h>
#include <wlr/types/wlr_single_pixel_buffer_v1.h>
#include <wlr/types/wlr_presentation_time.h>
#include <wlr/types/wlr_xdg_shell.h>
#include <wlr/types/wlr_fractional_scale_v1.h>
#include <wlr/types/wlr_viewporter.h>
#include "wayland_renderer.h"
#include "wayland_dmabuf.h"
#include <drm_fourcc.h>

struct MdwToplevel {
    struct wl_list link;
    struct MdwView view;
    struct wlr_xdg_toplevel *xdg;
    struct wl_listener map, unmap, commit, destroy, title, app_id, parent;
    struct wl_listener fullscreen, maximize, minimize, move, resize;
    MdwWindow published;
    uint64_t request_serial;
    uint64_t maximize_serial;
    uint64_t minimize_serial;
    bool minimize_requested;
    char *published_title, *published_app_id;
};

struct MdwTouchContact {
    MdwOutput *output;
    struct wlr_scene_node *node;
    struct wl_listener node_destroy;
};

struct MdwOutput {
    struct wl_list link;
    MdwServer *server;
    struct MdwView *view;
    struct wlr_output *output;
    struct wlr_scene_output *scene_output;
    struct wlr_buffer *pending_frame;
    struct wl_event_source *source_ready;
    int source_ready_fd;
    struct wl_listener frame, precommit, commit;
    bool presenting;
    bool has_presented;
    bool visible;
    int viewport_width, viewport_height;
    int requested_width, requested_height;
    double scale, render_scale;
    MdwOutput *parent, *dependents;
    bool keys[KEY_MAX + 1];
    uint8_t buttons[5]; // Sources holding each logical seat button.
    bool repick_pointer;
    double repick_x, repick_y;
    int pointer_contact; // Android id + 1, or zero.
    struct MdwTouchContact contacts[32]; // Android pointer IDs range from 0 to 31.
    unsigned active_touches;
    bool touch_frame_pending;
};



static void listen_signal(struct wl_signal *signal, struct wl_listener *listener,
        void (*notify)(struct wl_listener *, void *)) {
    listener->notify = notify;
    wl_signal_add(signal, listener);
}

static void report_error(MdwServer *server, const char *message) {
    if (server->events.error) server->events.error(server->events.context, message);
}

static struct MdwView *find_view(MdwServer *server, uint64_t id) {
    struct MdwView *view;
    wl_list_for_each(view, &server->views, link) {
        if (view->id == id) return view;
    }
    return NULL;
}

static void publish(struct MdwToplevel *window) {
    MdwServer *server = window->view.server;
    // A host can answer published state immediately. The first role commit
    // makes both the initial configure and those answers legal.
    if (!server->events.window || !window->xdg->base->initialized) return;
    uint64_t parent = 0;
    struct MdwToplevel *candidate;
    wl_list_for_each(candidate, &server->windows, link) {
        if (candidate->xdg == window->xdg->parent) parent = candidate->view.id;
    }
    const struct wlr_box geometry = window->xdg->base->geometry;
    MdwWindow info = {
        .id = window->view.id, .parent = parent,
        .title = window->xdg->title ? window->xdg->title : "",
        .app_id = window->xdg->app_id ? window->xdg->app_id : "",
        .mapped = window->xdg->base->surface->mapped,
        .width = geometry.width, .height = geometry.height,
        .min_width = window->xdg->current.min_width, .min_height = window->xdg->current.min_height,
        .max_width = window->xdg->current.max_width, .max_height = window->xdg->current.max_height,
        .request_serial = window->request_serial,
        .fullscreen = window->xdg->requested.fullscreen,
        .maximize_serial = window->maximize_serial, .maximized = window->xdg->requested.maximized,
        .minimize_serial = window->minimize_serial, .minimize_requested = window->minimize_requested,
    };
    MdwWindow *previous = &window->published;
    if (previous->id && previous->parent == info.parent && previous->mapped == info.mapped &&
            previous->width == info.width && previous->height == info.height &&
            previous->min_width == info.min_width && previous->min_height == info.min_height &&
            previous->max_width == info.max_width && previous->max_height == info.max_height &&
            previous->request_serial == info.request_serial && previous->fullscreen == info.fullscreen &&
            previous->maximize_serial == info.maximize_serial && previous->maximized == info.maximized &&
            previous->minimize_serial == info.minimize_serial && previous->minimize_requested == info.minimize_requested &&
            !strcmp(previous->title, info.title) && !strcmp(previous->app_id, info.app_id)) return;
    bool title_changed = !window->published_title || strcmp(window->published_title, info.title);
    bool app_changed = !window->published_app_id || strcmp(window->published_app_id, info.app_id);
    char *title = title_changed ? strdup(info.title) : window->published_title;
    char *app_id = app_changed ? strdup(info.app_id) : window->published_app_id;
    if (!title || !app_id) {
        if (title_changed) free(title);
        if (app_changed) free(app_id);
        report_error(server, "Cannot retain Wayland window metadata");
        return;
    }
    if (title_changed) free(window->published_title);
    if (app_changed) free(window->published_app_id);
    window->published_title = title;
    window->published_app_id = app_id;
    window->published = info;
    window->published.title = window->published_title;
    window->published.app_id = window->published_app_id;
    server->events.window(server->events.context, window->view.id, &info);
}

static void output_sample(struct wlr_scene_buffer *buffer, int x, int y, void *data) {
    (void)x; (void)y;
    MdwOutput *output = data;
    if (buffer->primary_output != output->scene_output) return;
    struct wlr_scene_surface *scene = wlr_scene_surface_try_from_buffer(buffer);
    if (!scene) return;
    if ((output->parent || output->dependents) &&
            (wlr_surface_get_root_surface(scene->surface) != output->view->surface) != (output->parent != NULL)) return;
    wlr_presentation_surface_textured_on_output(scene->surface, output->output);
}

static void output_precommit(struct wl_listener *listener, void *data) {
    (void)data;
    MdwOutput *output = wl_container_of(listener, output, precommit);
    if (!output->presenting) return;
    // The output retains undamaged visible pixels too. Let wlroots bind their
    // pending feedback to this commit, including our custom family render pass.
    wlr_scene_output_for_each_buffer(output->scene_output, output_sample, output);
}

static void output_commit(struct wl_listener *listener, void *data) {
    MdwOutput *output = wl_container_of(listener, output, commit);
    const struct wlr_output_event_commit *event = data;
    if (!output->presenting || !(event->state->committed & WLR_OUTPUT_STATE_BUFFER) ||
            !event->state->buffer || !output->server->events.frame) return;
    struct wlr_buffer *buffer = event->state->buffer;
    MdgImage *image = mdw_buffer_image(buffer);
    if (!image) {
        report_error(output->server, "unknown renderer buffer");
        return;
    }
    mdw_output_frame_consumed(output);
    output->pending_frame = wlr_buffer_lock(buffer);
    MdwFrame frame = { .image = image,
        .width = buffer->width, .height = buffer->height };
    output->server->events.frame(output->server->events.context, output, &frame);
}

void mdw_output_frame_consumed(MdwOutput *output) {
    if (output->pending_frame) wlr_buffer_unlock(output->pending_frame);
    output->pending_frame = NULL;
}

static int gpu_ready(int fd, uint32_t mask, void *data) {
    (void)fd; (void)mask;
    MdwServer *server = data;
    wl_event_source_remove(server->gpu_ready);
    server->gpu_ready = NULL;
    close(server->gpu_ready_fd);
    mdg_device_collect(mdw_renderer_device(server->renderer));
    MdwOutput *output;
    wl_list_for_each(output, &server->outputs, link)
        if (output->output && output->visible) wlr_output_schedule_frame(output->output);
    return 0;
}

static void cancel_source_wait(MdwOutput *output) {
    if (!output->source_ready) return;
    wl_event_source_remove(output->source_ready);
    output->source_ready = NULL;
    close(output->source_ready_fd);
}

static int source_ready(int fd, uint32_t mask, void *data) {
    (void)fd;
    MdwOutput *output = data;
    cancel_source_wait(output);
    if (mask & (WL_EVENT_ERROR | WL_EVENT_HANGUP)) report_error(output->server, "Source fence failed");
    else if (output->output && output->visible) wlr_output_schedule_frame(output->output);
    return 0;
}

static void output_frame(struct wl_listener *listener, void *data) {
    (void)data;
    MdwOutput *output = wl_container_of(listener, output, frame);
    if (!mdw_clock_frame_ready(output->output)) return;
    /* A new scene update can supersede a producer that has not completed. */
    cancel_source_wait(output);
    if (!output->visible || !output->view || !output->view->surface->mapped) return;
    MdwEvents *events = &output->server->events;
    if (events->can_render && !events->can_render(events->context, output)) return;
    MdgDevice *device = mdw_renderer_device(output->server->renderer);
    if (!mdg_device_available(device)) {
        if (!output->server->gpu_ready) {
            int fd = mdg_device_pending_fence(device);
            if (fd < 0) {
                report_error(output->server, "Cannot export pending GPU completion");
                return;
            }
            output->server->gpu_ready_fd = fd;
            output->server->gpu_ready = wl_event_loop_add_fd(wl_display_get_event_loop(output->server->display),
                fd, WL_EVENT_READABLE, gpu_ready, output->server);
            if (!output->server->gpu_ready) {
                close(fd);
                report_error(output->server, "Cannot observe GPU completion");
            }
        }
        return;
    }
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    // Once primary-output selection is established, unblock the client's next
    // frame before composing this one. Buffer ownership/fences remain unchanged.
    if (output->has_presented) {
        wlr_scene_output_send_frame_done(output->scene_output, &now);
        wl_display_flush_clients(output->server->display);
    }
    output->presenting = true;
    bool committed = true;
    if (output->has_presented && !pixman_region32_not_empty(&output->scene_output->damage_ring.current)) {
        if (output->output->needs_frame) {
            // Re-present retained content without rendering/exporting another buffer.
            struct wlr_output_state state;
            wlr_output_state_init(&state);
            committed = wlr_output_commit_state(output->output, &state);
            wlr_output_state_finish(&state);
        }
    } else {
        committed = output->parent || output->dependents
            ? mdw_scene_render_family(output->scene_output, output->view->surface, output->parent != NULL)
            : output->view->transparent
            ? mdw_scene_render_transparent(output->scene_output)
            : wlr_scene_output_commit(output->scene_output, NULL);
    }
    output->presenting = false;
    if (!committed) {
        // Both scene paths can rotate damage before submission fails. The
        // next attempt must redraw, not just acknowledge the retained frame.
        wlr_damage_ring_add_whole(&output->scene_output->damage_ring);
        int fd = mdw_renderer_take_deferred_fence(output->server->renderer);
        if (fd >= 0) {
            // EVENT_WAIT: producer write fence; output teardown cancels the wait.
            // Other outputs and protocol dispatch retain their independent progress.
            output->source_ready_fd = fd;
            output->source_ready = wl_event_loop_add_fd(wl_display_get_event_loop(output->server->display),
                fd, WL_EVENT_READABLE, source_ready, output);
            if (!output->source_ready) { close(fd); report_error(output->server, "Cannot observe source fence"); }
            return;
        }
        report_error(output->server, "scene commit failed");
        return;
    }
    if (!output->has_presented) wlr_scene_output_send_frame_done(output->scene_output, &now);
    output->has_presented = true;
}

static void release_output(MdwOutput *output) {
    cancel_source_wait(output);
    mdw_output_frame_consumed(output);
    mdw_content_output_released(output->server, output);
    mdw_output_focus(output, false);
    if (!output->output) return;
    wl_list_remove(&output->frame.link);
    wl_list_remove(&output->precommit.link);
    wl_list_remove(&output->commit.link);
    if (output->scene_output) wlr_scene_output_destroy(output->scene_output);
    struct wlr_output *native = output->output;
    output->output = NULL;
    output->scene_output = NULL;
    mdw_monitor_release(output->server, native);
}

bool mdw_view_init(MdwServer *server, struct MdwView *view, struct wlr_surface *surface) {
    view->scene = wlr_scene_create();
    if (!view->scene) return false;
    view->server = server;
    view->surface = surface;
    view->id = ++server->next_id;
    wl_list_init(&view->watches);
    wl_list_init(&view->popups);
    pixman_region32_init(&view->input);
    pixman_region32_init(&view->geometry_scratch);
    pixman_region32_init(&view->dependent_input);
    wl_list_insert(&server->views, &view->link);
    return true;
}

void mdw_view_unmap(struct MdwView *view) {
    MdwOutput *output;
    wl_list_for_each(output, &view->server->outputs, link) {
        if (output->view != view) continue;
        mdw_output_focus(output, false);
        if (view->server->events.frame)
            view->server->events.frame(view->server->events.context, output, NULL);
    }
}

void mdw_view_finish(struct MdwView *view) {
    mdw_view_geometry_finish(view);
    mdw_view_dismiss_popups(view);
    MdwOutput *output;
    wl_list_for_each(output, &view->server->outputs, link) {
        if (output->view != view) continue;
        release_output(output);
        output->view = NULL;
    }
    wl_list_remove(&view->link);
    wlr_scene_node_destroy(&view->scene->tree.node);
}

static void window_map(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, map);
    publish(window);
}

static void window_unmap(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, unmap);
    mdw_view_unmap(&window->view);
    publish(window);
}

static void window_commit(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, commit);
    if (!window->xdg->base->initialized) {
        // A null-buffer commit resets the role. An answer from the old
        // mapping must not become valid again when this object is remapped.
        ++window->request_serial;
        ++window->maximize_serial;
        ++window->minimize_serial;
        window->minimize_requested = false;
        return;
    }
    bool initial = window->xdg->base->initial_commit;
    if (initial) {
        wlr_xdg_toplevel_configure(window->xdg, &(struct wlr_xdg_toplevel_configure){
            .width = window->xdg->parent ? 0 : 640, .height = window->xdg->parent ? 0 : 480,
            .fields = WLR_XDG_TOPLEVEL_CONFIGURE_WM_CAPABILITIES,
            .wm_capabilities = WLR_XDG_TOPLEVEL_WM_CAPABILITIES_FULLSCREEN
                | WLR_XDG_TOPLEVEL_WM_CAPABILITIES_MAXIMIZE,
        });
    }
    MdwWindow *previous = &window->published;
    if (initial || previous->min_width != window->xdg->current.min_width || previous->min_height != window->xdg->current.min_height ||
            previous->max_width != window->xdg->current.max_width || previous->max_height != window->xdg->current.max_height) {
        MdwOutput *output;
        wl_list_for_each(output, &window->view.server->outputs, link) {
            if (output->view == &window->view && !output->parent)
                mdw_output_resize(output, output->requested_width, output->requested_height, output->scale);
        }
    }
    publish(window);
}

static void window_title(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, title);
    publish(window);
}

static void window_app_id(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, app_id);
    publish(window);
}

static void window_parent(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, parent);
    publish(window);
}

static void window_state_request(struct MdwToplevel *window, uint64_t *serial) {
    ++*serial;
    // wlroots retains the requested state; window_commit will publish it
    // and schedule the initial configure even if the host declines.
    if (!window->xdg->base->initialized) return;
    publish(window);
    wlr_xdg_surface_schedule_configure(window->xdg->base);
}

static void window_fullscreen(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, fullscreen);
    window_state_request(window, &window->request_serial);
}

bool mdw_window_confirm_fullscreen(MdwServer *server, uint64_t id, uint64_t serial, bool fullscreen) {
    struct MdwToplevel *window;
    wl_list_for_each(window, &server->windows, link) {
        if (window->view.id != id) continue;
        if (!window->xdg->base->initialized || window->request_serial != serial) return false;
        wlr_xdg_toplevel_set_fullscreen(window->xdg, fullscreen);
        return true;
    }
    return false;
}

static void window_maximize(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, maximize);
    window_state_request(window, &window->maximize_serial);
}

bool mdw_window_confirm_maximized(MdwServer *server, uint64_t id, uint64_t serial, bool maximized) {
    struct MdwToplevel *window;
    wl_list_for_each(window, &server->windows, link) {
        if (window->view.id != id) continue;
        if (!window->xdg->base->initialized || window->maximize_serial != serial) return false;
        wlr_xdg_toplevel_set_maximized(window->xdg, maximized);
        return true;
    }
    return false;
}

static void window_minimize(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, minimize);
    ++window->minimize_serial;
    window->minimize_requested = true;
    publish(window);
}

bool mdw_window_confirm_minimize(MdwServer *server, uint64_t id, uint64_t serial) {
    struct MdwToplevel *window;
    wl_list_for_each(window, &server->windows, link) {
        if (window->view.id != id) continue;
        if (!window->xdg->base->initialized || window->minimize_serial != serial) return false;
        window->minimize_requested = false;
        publish(window);
        return true;
    }
    return false;
}

static void window_gesture(struct MdwToplevel *window, struct wlr_seat_client *seat, uint32_t serial, uint32_t edges) {
    MdwServer *server = window->view.server;
    if (seat->seat != server->seat) return;
    bool pointer = server->pointer_owner && server->pointer_owner->view == &window->view &&
        wlr_seat_validate_pointer_grab_serial(server->seat, window->view.surface, serial);
    bool touch = server->touch_owner && server->touch_owner->view == &window->view &&
        wlr_seat_validate_touch_grab_serial(server->seat, window->view.surface, serial, NULL);
    if (!pointer && !touch) return;
    if (server->events.window_gesture) server->events.window_gesture(server->events.context, window->view.id, edges);
}

static void window_move(struct wl_listener *listener, void *data) {
    struct MdwToplevel *window = wl_container_of(listener, window, move);
    struct wlr_xdg_toplevel_move_event *event = data;
    window_gesture(window, event->seat, event->serial, 0);
}

static void window_resize(struct wl_listener *listener, void *data) {
    struct MdwToplevel *window = wl_container_of(listener, window, resize);
    struct wlr_xdg_toplevel_resize_event *event = data;
    window_gesture(window, event->seat, event->serial, event->edges);
}

static void window_destroy(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwToplevel *window = wl_container_of(listener, window, destroy);
    MdwServer *server = window->view.server;
    mdw_view_finish(&window->view);
    wl_list_remove(&window->link);
    wl_list_remove(&window->map.link);
    wl_list_remove(&window->unmap.link);
    wl_list_remove(&window->commit.link);
    wl_list_remove(&window->destroy.link);
    wl_list_remove(&window->title.link);
    wl_list_remove(&window->app_id.link);
    wl_list_remove(&window->parent.link);
    wl_list_remove(&window->fullscreen.link);
    wl_list_remove(&window->maximize.link);
    wl_list_remove(&window->minimize.link);
    wl_list_remove(&window->move.link);
    wl_list_remove(&window->resize.link);
    if (window->published.id && server->events.window)
        server->events.window(server->events.context, window->view.id, NULL);
    free(window->published_title);
    free(window->published_app_id);
    free(window);
}

static void toplevel_configure(struct MdwView *view, int width, int height) {
    struct MdwToplevel *window = wl_container_of(view, window, view);
    if (!window->xdg->base->initialized) return;
    // Surface replacement needs a new frame, not another identical client resize.
    const struct wlr_xdg_toplevel_configure *scheduled = &window->xdg->scheduled;
    if (scheduled->width == width && scheduled->height == height) return;
    wlr_xdg_toplevel_set_size(window->xdg, width, height);
}

static int constrain_axis(int offered, uint32_t minimum, uint32_t maximum) {
    int min = minimum > 4096 ? 4096 : minimum ? (int)minimum : 1;
    int max = !maximum || maximum > 4096 ? 4096 : (int)maximum;
    if (max < min) max = min;
    return offered < min ? min : offered > max ? max : offered;
}

static void toplevel_constrain(struct MdwView *view, int *width, int *height) {
    struct MdwToplevel *window = wl_container_of(view, window, view);
    const struct wlr_xdg_toplevel_state *state = &window->xdg->current;
    hosted_window_size(constrain_axis(1, state->min_width, state->max_width),
        constrain_axis(1, state->min_height, state->max_height),
        constrain_axis(4096, state->min_width, state->max_width),
        constrain_axis(4096, state->min_height, state->max_height), width, height);
}

static void toplevel_activate(struct MdwView *view, bool active) {
    struct MdwToplevel *window = wl_container_of(view, window, view);
    wlr_xdg_toplevel_set_activated(window->xdg, active);
}

static void toplevel_close(struct MdwView *view) {
    struct MdwToplevel *window = wl_container_of(view, window, view);
    wlr_xdg_toplevel_send_close(window->xdg);
}

static void new_toplevel(struct wl_listener *listener, void *data) {
    MdwServer *server = wl_container_of(listener, server, new_toplevel);
    struct wlr_xdg_toplevel *xdg = data;
    struct MdwToplevel *window = calloc(1, sizeof(*window));
    if (!window) { wl_client_post_no_memory(wl_resource_get_client(xdg->resource)); return; }
    window->xdg = xdg;
    if (!mdw_view_init(server, &window->view, xdg->base->surface)) {
        free(window);
        wl_client_post_no_memory(wl_resource_get_client(xdg->resource));
        return;
    }
    window->view.configure = toplevel_configure;
    window->view.constrain = toplevel_constrain;
    window->view.keyboard_allowed = true;
    window->view.activate = toplevel_activate;
    window->view.close = toplevel_close;
    struct wlr_scene_tree *tree = wlr_scene_xdg_surface_create(&window->view.scene->tree, xdg->base);
    if (!tree) {
        mdw_view_finish(&window->view);
        free(window);
        wl_client_post_no_memory(wl_resource_get_client(xdg->resource));
        return;
    }
    xdg->base->data = tree;
    wl_list_insert(&server->windows, &window->link);
    listen_signal(&xdg->base->surface->events.map, &window->map, window_map);
    listen_signal(&xdg->base->surface->events.unmap, &window->unmap, window_unmap);
    listen_signal(&xdg->base->surface->events.commit, &window->commit, window_commit);
    listen_signal(&xdg->events.destroy, &window->destroy, window_destroy);
    listen_signal(&xdg->events.set_title, &window->title, window_title);
    listen_signal(&xdg->events.set_app_id, &window->app_id, window_app_id);
    listen_signal(&xdg->events.set_parent, &window->parent, window_parent);
    listen_signal(&xdg->events.request_fullscreen, &window->fullscreen, window_fullscreen);
    listen_signal(&xdg->events.request_maximize, &window->maximize, window_maximize);
    listen_signal(&xdg->events.request_minimize, &window->minimize, window_minimize);
    listen_signal(&xdg->events.request_move, &window->move, window_move);
    listen_signal(&xdg->events.request_resize, &window->resize, window_resize);
    mdw_view_observe(&window->view);
}

static void new_popup(struct wl_listener *listener, void *data) {
    MdwServer *server = wl_container_of(listener, server, new_popup);
    struct wlr_xdg_popup *xdg = data;
    // A layer-shell parent is assigned by get_popup before the initial commit.
    if (!xdg->parent) return;
    struct wlr_xdg_surface *parent = wlr_xdg_surface_try_from_wlr_surface(xdg->parent);
    if (!parent || !parent->data) { wlr_xdg_popup_destroy(xdg); return; }
    struct wlr_scene_tree *tree = parent->data;
    struct wlr_scene_node *root = &tree->node;
    while (root->parent) root = &root->parent->node;
    struct MdwView *view;
    wl_list_for_each(view, &server->views, link) {
        if (&view->scene->tree.node == root) { mdw_popup_create(view, xdg, tree); return; }
    }
    wlr_xdg_popup_destroy(xdg);
}

static void keyboard_modifiers(struct wl_listener *listener, void *data) {
    (void)data;
    MdwServer *server = wl_container_of(listener, server, modifiers);
    wlr_seat_keyboard_notify_modifiers(server->seat, &server->keyboard.modifiers);
}

static const struct wlr_keyboard_impl keyboard_impl = {.name = "magicdesk-host"};

MdwServer *mdw_server_create(bool software_only) {
    MdwServer *server = calloc(1, sizeof(*server));
    if (!server) return NULL;
    wl_list_init(&server->windows);
    wl_list_init(&server->views);
    wl_list_init(&server->outputs);
    wl_list_init(&server->layers);
    wl_list_init(&server->foreign_windows);
    server->display = wl_display_create();
    if (!server->display) goto fail;
    server->output_layout = wlr_output_layout_create(server->display);
    if (!server->output_layout ||
            !wlr_xdg_output_manager_v1_create(server->display, server->output_layout)) goto fail;
    server->backend = mdw_clock_create(wl_display_get_event_loop(server->display));
    if (!server->backend) goto fail;
    server->renderer = mdw_renderer_create(software_only);
    if (!server->renderer || !wlr_renderer_init_wl_display(server->renderer, server->display)) goto fail;
    if (!mdw_dmabuf_init(server->display, server->renderer)) goto fail;
    server->allocator = mdw_allocator_create(server->renderer);
    if (!server->allocator) goto fail;
    if (!wlr_compositor_create(server->display, 6, server->renderer) ||
            !wlr_subcompositor_create(server->display) ||
            !wlr_single_pixel_buffer_manager_v1_create(server->display) ||
            !wlr_presentation_create(server->display, server->backend, 2) ||
            !wlr_data_device_manager_create(server->display) ||
            !wlr_fractional_scale_manager_v1_create(server->display, 1) ||
            !wlr_viewporter_create(server->display)) goto fail;
    server->seat = wlr_seat_create(server->display, "magicdesk");
    if (!server->seat) goto fail;
    if (!mdw_content_init(server)) goto fail;
    wlr_keyboard_init(&server->keyboard, &keyboard_impl, "magicdesk-host");
    server->keyboard_initialized = true;
    listen_signal(&server->keyboard.events.modifiers, &server->modifiers, keyboard_modifiers);
    struct xkb_context *context = xkb_context_new(XKB_CONTEXT_NO_FLAGS);
    if (!context) goto fail;
    struct xkb_keymap *keymap = xkb_keymap_new_from_names(context, NULL, XKB_KEYMAP_COMPILE_NO_FLAGS);
    xkb_context_unref(context);
    if (!keymap) goto fail;
    bool keymap_ready = wlr_keyboard_set_keymap(&server->keyboard, keymap);
    xkb_keymap_unref(keymap);
    if (!keymap_ready) goto fail;
    wlr_keyboard_set_repeat_info(&server->keyboard, 25, 600);
    wlr_seat_set_keyboard(server->seat, &server->keyboard);
    wlr_seat_set_capabilities(server->seat,
        WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_TOUCH);
    if (!mdw_input_init(server) || !mdw_cursor_init(server) || !mdw_pointer_init(server)) goto fail;
    server->shell = wlr_xdg_shell_create(server->display, 6);
    if (!server->shell) goto fail;
    listen_signal(&server->shell->events.new_toplevel, &server->new_toplevel, new_toplevel);
    listen_signal(&server->shell->events.new_popup, &server->new_popup, new_popup);
    server->socket = wl_display_add_socket_auto(server->display);
    if (!server->socket || !wlr_backend_start(server->backend)) goto fail;
    return server;
fail:
    mdw_server_destroy(server);
    return NULL;
}

const char *mdw_server_socket(const MdwServer *server) {
    return server->socket;
}

const char *mdw_server_renderer_description(const MdwServer *server) {
    return mdg_device_description(mdw_renderer_device(server->renderer));
}

struct wlr_output *mdw_monitor_acquire(MdwServer *server, int width, int height) {
    if (server->initial_output && !server->initial_output_borrowed) {
        server->initial_output_borrowed = true;
        return server->initial_output;
    }
    return mdw_clock_output(server->backend, width, height);
}

void mdw_monitor_release(MdwServer *server, struct wlr_output *output) {
    if (!output) return;
    if (output != server->initial_output) { wlr_output_destroy(output); return; }
    // A registry global is not a ready replacement monitor: binding and its
    // geometry require another client/server exchange. Keep the primary global
    // and last geometry alive, but relinquish the host's rendering allocations.
    wlr_swapchain_destroy(output->swapchain);
    wlr_swapchain_destroy(output->cursor_swapchain);
    output->swapchain = output->cursor_swapchain = NULL;
    output->allocator = NULL;
    output->renderer = NULL;
    server->initial_output_borrowed = false;
    mdw_clock_set_refresh(output, 0);
}

static bool valid_scale(double scale) {
    return isfinite(scale) && scale >= .25 && scale <= 16;
}

bool mdw_server_initial_output(MdwServer *server, int width, int height, double scale) {
    if (!server || width < 1 || height < 1 || width > 16384 || height > 16384 ||
            !valid_scale(scale) || server->initial_output) return false;
    struct wlr_output *output = mdw_clock_output(server->backend, width, height);
    if (!output) return false;
    wlr_output_set_name(output, "MagicDesk");
    wlr_output_set_description(output, "MagicDesk logical monitor");
    struct wlr_output_state state;
    wlr_output_state_init(&state);
    wlr_output_state_set_enabled(&state, true);
    wlr_output_state_set_scale(&state, scale);
    wlr_output_state_set_custom_mode(&state, width, height, mdw_clock_refresh(output));
    bool committed = wlr_output_commit_state(output, &state);
    wlr_output_state_finish(&state);
    if (!committed) { wlr_output_destroy(output); return false; }
    server->initial_output = output;
    if (wlr_output_layout_add(server->output_layout, output, 0, 0)) return true;
    server->initial_output = NULL;
    wlr_output_destroy(output);
    return false;
}

int mdw_server_fd(MdwServer *server) {
    return wl_event_loop_get_fd(wl_display_get_event_loop(server->display));
}

int mdw_server_connect(MdwServer *server) {
    int descriptors[2];
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, descriptors) < 0) return -1;
    if (!wl_client_create(server->display, descriptors[0])) {
        close(descriptors[0]);
        close(descriptors[1]);
        return -1;
    }
    return descriptors[1];
}

void mdw_server_accept(MdwServer *server, int fd) {
    if (!server || !wl_client_create(server->display, fd)) close(fd);
}

bool mdw_output_refresh(MdwOutput *output) {
    if (!output || !output->output || !output->scene_output) return false;
    wlr_damage_ring_add_whole(&output->scene_output->damage_ring);
    if (output->visible) wlr_output_schedule_frame(output->output);
    return true;
}

void mdw_server_set_events(MdwServer *server, const MdwEvents *events) {
    server->events = events ? *events : (MdwEvents){0};
}

bool mdw_server_set_frame_clock(MdwServer *server, int refresh, void (*request)(void *), void *context) {
    return mdw_clock_set_host(server->backend, refresh, request, context);
}

void mdw_server_frame(MdwServer *server, int64_t time_ns) {
    mdw_clock_tick(server->backend, time_ns);
    wl_display_flush_clients(server->display);
}

static void surface_scale(struct wlr_surface *surface, int sx, int sy, void *data) {
    (void)sx; (void)sy;
    double scale = *(double *)data;
    wlr_surface_set_preferred_buffer_scale(surface, (int)ceil(scale));
    wlr_fractional_scale_v1_notify_scale(surface, scale);
}

static MdwOutput *create_output(MdwServer *server, uint64_t id, int width, int height, double scale, bool configure) {
    struct MdwView *view = find_view(server, id);
    if (!view || width < 1 || height < 1 || width > 4096 || height > 4096 || !valid_scale(scale)) return NULL;
    bool monitor = configure && view->configure;
    if (!monitor && scale != 1) return NULL;
    MdwOutput *output = calloc(1, sizeof(*output));
    if (!output) return NULL;
    output->server = server;
    output->view = view;
    output->visible = true;
    output->render_scale = 1;
    output->output = monitor ? mdw_monitor_acquire(server, width, height)
        : mdw_clock_output(server->backend, width, height);
    if (!output->output) { free(output); return NULL; }
    // Only application hosts are monitors. Shell and dependent render targets
    // borrow their owner's coordinates; advertising them causes monitor churn.
    // Hosts have independent local coordinate spaces, not a tiled desktop.
    if (monitor &&
            !wlr_output_layout_add(server->output_layout, output->output, 0, 0)) {
        mdw_monitor_release(server, output->output);
        free(output);
        return NULL;
    }
    if (!wlr_output_init_render(output->output, server->allocator, server->renderer)) {
        mdw_monitor_release(server, output->output);
        free(output);
        return NULL;
    }
    output->scene_output = wlr_scene_output_create(view->scene, output->output);
    if (!output->scene_output) { mdw_monitor_release(server, output->output); free(output); return NULL; }
    wl_list_insert(&server->outputs, &output->link);
    listen_signal(&output->output->events.frame, &output->frame, output_frame);
    listen_signal(&output->output->events.precommit, &output->precommit, output_precommit);
    listen_signal(&output->output->events.commit, &output->commit, output_commit);
    if (!(configure ? mdw_output_resize(output, width, height, scale) : mdw_output_viewport(output, 0, 0, width, height))) {
        mdw_output_destroy(output); return NULL;
    }
    return output;
}

MdwOutput *mdw_output_create(MdwServer *server, uint64_t id, int width, int height, double scale) {
    return create_output(server, id, width, height, scale, true);
}

MdwOutput *mdw_output_borrow_dependents(MdwOutput *parent) {
    if (!parent || !parent->view || !parent->output || parent->parent || parent->dependents) return NULL;
    MdwOutput *output = create_output(parent->server, parent->view->id, 1, 1, 1, false);
    if (!output) return NULL;
    output->parent = parent;
    parent->dependents = output;
    mdw_output_refresh(parent);
    return output;
}

bool mdw_output_resize(MdwOutput *output, int width, int height, double scale) {
    if (!output || output->parent || !output->view || width < 1 || height < 1 || width > 4096 || height > 4096 ||
            !valid_scale(scale) || (!output->view->configure && scale != 1)) return false;
    int logical_width = (int)fmax(1, round(width / scale));
    int logical_height = (int)fmax(1, round(height / scale));
    if (output->view->constrain) output->view->constrain(output->view, &logical_width, &logical_height);
    double previous = output->render_scale;
    output->render_scale = hosted_buffer_scale(logical_width, logical_height, scale, 4096);
    if (!mdw_output_viewport(output, 0, 0, (int)fmax(1, round(logical_width * output->render_scale)),
            (int)fmax(1, round(logical_height * output->render_scale)))) {
        output->render_scale = previous;
        return false;
    }
    output->requested_width = width; output->requested_height = height;
    // On first attach even 1x can replace another monitor's preferred scale.
    bool changed = output->scale != scale;
    output->scale = scale;
    if (changed && output->view->configure) wlr_surface_for_each_surface(output->view->surface, surface_scale, &scale);
    if (output->view->configure) output->view->configure(output->view, logical_width, logical_height);
    return true;
}

bool mdw_output_scale(MdwOutput *output, double scale) {
    if (!output || output->parent || !output->view || !output->view->configure ||
            !valid_scale(scale)) return false;
    return output->scale == scale || mdw_output_resize(output, output->requested_width, output->requested_height, scale);
}

bool mdw_output_viewport(MdwOutput *output, int x, int y, int width, int height) {
    if (!output || !output->view || !output->output ||
            width < 1 || height < 1 || width > 4096 || height > 4096 ||
            x < -16384 || y < -16384 || x > 16384 || y > 16384) return false;
    bool committed = true;
    // A disabled wlroots output cannot commit a new mode. Retain the requested
    // viewport and apply it atomically with the next enable, before rendering.
    if (output->visible) {
        struct wlr_output_state state;
        wlr_output_state_init(&state);
        wlr_output_state_set_render_format(&state, DRM_FORMAT_ABGR8888);
        wlr_output_state_set_enabled(&state, true);
        wlr_output_state_set_scale(&state, output->render_scale);
        wlr_output_state_set_custom_mode(&state, width, height, mdw_clock_refresh(output->output));
        committed = mdw_clock_commit_geometry(output->output, &state);
        wlr_output_state_finish(&state);
    }
    if (committed) {
        output->viewport_width = width; output->viewport_height = height;
        wlr_scene_output_set_position(output->scene_output, x, y);
        mdw_output_refresh(output);
        if (output->server->keyboard_owner == output) mdw_input_geometry(output->server);
    }
    return committed;
}

bool mdw_output_set_refresh(MdwOutput *output, int refresh) {
    return output && output->output && mdw_clock_set_refresh(output->output, refresh);
}

bool mdw_output_set_visible(MdwOutput *output, bool visible) {
    if (!output || !output->output) return false;
    if (output->visible == visible) return true;
    // Hiding a host stops its frames and input; it does not unplug its monitor.
    if (visible || !wlr_output_layout_get(output->server->output_layout, output->output)) {
        struct wlr_output_state state;
        wlr_output_state_init(&state);
        wlr_output_state_set_enabled(&state, visible);
        if (visible) {
            wlr_output_state_set_render_format(&state, DRM_FORMAT_ABGR8888);
            wlr_output_state_set_scale(&state, output->render_scale);
            wlr_output_state_set_custom_mode(&state, output->viewport_width, output->viewport_height, mdw_clock_refresh(output->output));
        }
        bool committed = visible ? mdw_clock_commit_geometry(output->output, &state) : wlr_output_commit_state(output->output, &state);
        wlr_output_state_finish(&state);
        if (!committed) return false;
    }
    output->visible = visible;
    if (visible) mdw_output_refresh(output);
    else {
        cancel_source_wait(output);
        mdw_output_focus(output, false);
    }
    return true;
}

static uint32_t time_msec(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint32_t)((uint64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000);
}

static bool accepts_input(MdwOutput *output) {
    return output && output->visible && output->view && output->view->surface->mapped;
}

static void key_event(MdwOutput *output, uint32_t code, bool down) {
    MdwServer *server = output->server;
    struct wlr_keyboard_key_event event = {
        .time_msec = time_msec(), .keycode = code, .update_state = true,
        .state = down ? WL_KEYBOARD_KEY_STATE_PRESSED : WL_KEYBOARD_KEY_STATE_RELEASED,
    };
    wlr_seat_keyboard_notify_key(server->seat, event.time_msec, code, event.state);
    wlr_keyboard_notify_key(&server->keyboard, &event);
    output->keys[code] = down;
}

static const uint32_t button_codes[] = {BTN_LEFT, BTN_MIDDLE, BTN_RIGHT, BTN_SIDE, BTN_EXTRA};

enum MdwButtonSource { HOST_BUTTON = 1, TOUCH_BUTTON = 2 };

static void button_source(MdwOutput *output, MdwButton button, enum MdwButtonSource source, bool down) {
    uint8_t old = output->buttons[button];
    uint8_t next = down ? old | source : old & ~source;
    output->buttons[button] = next;
    if (!!old == !!next || mdw_content_pointer_held(output->server)) return;
    struct wlr_seat *seat = output->server->seat;
    wlr_seat_pointer_notify_button(seat, time_msec(), button_codes[button],
        next ? WL_POINTER_BUTTON_STATE_PRESSED : WL_POINTER_BUTTON_STATE_RELEASED);
    wlr_seat_pointer_notify_frame(seat);
    if (output->repick_pointer && !seat->pointer_state.button_count) {
        output->repick_pointer = false;
        mdw_output_pointer(output, output->repick_x, output->repick_y);
    }
}

static void release_pointer(MdwOutput *output) {
    MdwServer *server = output->server;
    if (server->pointer_owner != output) return;
    output->repick_pointer = false;
    for (int button = 0; button < 5; ++button) {
        if (output->buttons[button]) {
            if (!mdw_content_pointer_held(server))
                wlr_seat_pointer_notify_button(server->seat, time_msec(), button_codes[button],
                    WL_POINTER_BUTTON_STATE_RELEASED);
            output->buttons[button] = false;
        }
    }
    wlr_seat_pointer_notify_frame(server->seat);
    wlr_seat_pointer_notify_clear_focus(server->seat);
    server->pointer_owner = NULL;
    mdw_input_refresh(server);
}

static void release_keyboard(MdwOutput *output) {
    MdwServer *server = output->server;
    if (server->keyboard_owner != output) return;
    for (uint32_t code = 0; code <= KEY_MAX; ++code) {
        if (output->keys[code]) key_event(output, code, false);
    }
    wlr_seat_keyboard_notify_clear_focus(server->seat);
    if (output->view) mdw_view_dismiss_popups(output->view);
    if (output->view && output->view->activate && output->view->surface->mapped)
        output->view->activate(output->view, false);
    server->keyboard_owner = NULL;
    mdw_input_refresh(server);
}

void mdw_view_keyboard(struct MdwView *view, bool allowed) {
    view->keyboard_allowed = allowed;
    MdwOutput *owner = view->server->keyboard_owner;
    if (!allowed && owner && owner->view == view) release_keyboard(owner);
}

static void claim_pointer(MdwOutput *output) {
    MdwServer *server = output->server;
    if (server->pointer_owner == output) return;
    if (server->pointer_owner && server->pointer_owner->pointer_contact)
        mdw_output_cancel_touch(server->pointer_owner);
    if (server->pointer_owner && server->pointer_owner->view == output->view) {
        server->pointer_owner->repick_pointer = false;
        memcpy(output->buttons, server->pointer_owner->buttons, sizeof(output->buttons));
        memset(server->pointer_owner->buttons, 0, sizeof(output->buttons));
        server->pointer_owner = output;
        mdw_input_refresh(server);
        return;
    }
    if (server->pointer_owner) release_pointer(server->pointer_owner);
    server->pointer_owner = output;
    mdw_input_refresh(server);
}

bool mdw_output_focus(MdwOutput *output, bool focused) {
    if (!output) return false;
    MdwServer *server = output->server;
    if (!focused) {
        mdw_output_cancel_touch(output);
        release_pointer(output);
        release_keyboard(output);
        return true;
    }
    if (!accepts_input(output)) return false;
    claim_pointer(output);
    if (!output->view->keyboard_allowed) return true;
    if (server->keyboard_owner == output) {
        mdw_pointer_refocus(server);
        return true;
    }
    // Android roots are presentation handles, not new Wayland focus domains.
    if (server->keyboard_owner && server->keyboard_owner->view == output->view) {
        memcpy(output->keys, server->keyboard_owner->keys, sizeof(output->keys));
        memset(server->keyboard_owner->keys, 0, sizeof(output->keys));
        server->keyboard_owner = output;
        mdw_input_refresh(server);
        return true;
    }
    if (server->keyboard_owner) release_keyboard(server->keyboard_owner);
    server->keyboard_owner = output;
    if (output->view->activate) output->view->activate(output->view, true);
    wlr_seat_keyboard_notify_enter(server->seat, output->view->surface,
        server->keyboard.keycodes, server->keyboard.num_keycodes, &server->keyboard.modifiers);
    mdw_input_refresh(server);
    return true;
}

static void input_scene_position(MdwOutput *output, double x, double y, double *sx, double *sy) {
    *sx = output->scene_output->x + x * output->output->width / output->render_scale;
    *sy = output->scene_output->y + y * output->output->height / output->render_scale;
}

static struct wlr_scene_surface *input_surface_at(MdwOutput *output, double sx, double sy,
        double *local_x, double *local_y) {
    // Hit-test the rendered scene, not the client's asynchronously acknowledged size.
    struct wlr_scene_node *node = wlr_scene_node_at(&output->view->scene->tree.node, sx, sy, local_x, local_y);
    return node && node->type == WLR_SCENE_NODE_BUFFER
        ? wlr_scene_surface_try_from_buffer(wlr_scene_buffer_from_node(node)) : NULL;
}

struct SurfaceOrigin {
    struct wlr_surface *surface;
    int x, y;
    bool found;
};

static void find_origin(struct wlr_scene_buffer *buffer, int x, int y, void *data) {
    struct SurfaceOrigin *origin = data;
    struct wlr_scene_surface *scene = wlr_scene_surface_try_from_buffer(buffer);
    if (scene && scene->surface == origin->surface) {
        origin->x = x;
        origin->y = y;
        origin->found = true;
    }
}

static struct SurfaceOrigin surface_origin(MdwOutput *output, struct wlr_surface *surface) {
    struct SurfaceOrigin origin = {.surface = surface};
    wlr_scene_node_for_each_buffer(&output->view->scene->tree.node, find_origin, &origin);
    return origin;
}

bool mdw_output_pointer(MdwOutput *output, double x, double y) {
    if (!accepts_input(output) || !isfinite(x) || !isfinite(y)) return false;
    // Pointer delivery selects its output independently of keyboard focus.
    claim_pointer(output);
    if (mdw_pointer_locked(output->server, output)) return true;
    double sx, sy, local_x, local_y;
    input_scene_position(output, x, y, &sx, &sy);
    struct wlr_scene_surface *scene_surface = input_surface_at(output, sx, sy, &local_x, &local_y);
    struct wlr_surface *surface = scene_surface ? scene_surface->surface : NULL;
    struct wlr_seat *seat = output->server->seat;
    struct wlr_seat_pointer_state *state = &seat->pointer_state;
    // Keep the implicit grab in its surface tree. A leave into empty space
    // discards the press in wlroots; a popup is a separate window too.
    output->repick_pointer = false;
    if (state->button_count && state->focused_surface && state->focused_surface != surface &&
            !wlr_seat_pointer_has_grab(seat) && (!surface ||
            wlr_surface_get_root_surface(surface) != wlr_surface_get_root_surface(state->focused_surface))) {
        struct SurfaceOrigin origin = surface_origin(output, state->focused_surface);
        if (origin.found) {
            surface = origin.surface;
            local_x = sx - origin.x;
            local_y = sy - origin.y;
            output->repick_pointer = true;
            output->repick_x = x;
            output->repick_y = y;
        }
    }
    if (surface) {
        bool same_surface = surface == state->focused_surface;
        if (same_surface)
            mdw_pointer_motion(output->server, local_x - state->sx, local_y - state->sy);
        mdw_pointer_enter(seat, surface, local_x, local_y);
        wlr_seat_pointer_notify_motion(seat, time_msec(), local_x, local_y);
        if (same_surface) mdw_pointer_moved(output->server);
    } else wlr_seat_pointer_notify_clear_focus(seat);
    wlr_seat_pointer_notify_frame(seat);
    return surface != NULL;
}

static void release_touch_contact(struct MdwTouchContact *contact) {
    if (!contact->node) return;
    wl_list_remove(&contact->node_destroy.link);
    contact->node = NULL;
    --contact->output->active_touches;
}

void mdw_output_touch_frame(MdwOutput *output) {
    if (!output || !output->touch_frame_pending) return;
    output->touch_frame_pending = false;
    struct wlr_seat *seat = output->server->seat;
    wlr_seat_touch_notify_frame(seat);
    if (output->active_touches == 0) output->server->touch_owner = NULL;
}

void mdw_output_cancel_touch(MdwOutput *output) {
    if (!output || output->server->touch_owner != output) return;
    if (output->pointer_contact) {
        button_source(output, MDW_PRIMARY, TOUCH_BUTTON, false);
        output->pointer_contact = 0;
    }
    mdw_output_touch_frame(output);
    struct wlr_seat *seat = output->server->seat;
    for (int32_t id = 0; id < (int32_t)(sizeof(output->contacts) / sizeof(output->contacts[0])); ++id) {
        release_touch_contact(&output->contacts[id]);
        struct wlr_touch_point *point = wlr_seat_touch_get_point(seat, id);
        // A cancel clears all contacts for this client, including contacts in popups.
        if (point) wlr_seat_touch_notify_cancel(seat, point->client);
    }
    output->server->touch_owner = NULL;
}

static void touch_node_destroyed(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwTouchContact *contact = wl_container_of(listener, contact, node_destroy);
    mdw_output_cancel_touch(contact->output);
}

void mdw_output_touch(MdwOutput *output, int32_t id, enum MdwTouchPhase phase, double x, double y) {
    if (!accepts_input(output) || !isfinite(x) || !isfinite(y) || id < 0 ||
            (size_t)id >= sizeof(output->contacts) / sizeof(output->contacts[0])) return;
    MdwServer *server = output->server;
    struct wlr_seat *seat = server->seat;
    struct MdwTouchContact *contact = &output->contacts[id];
    double sx, sy;
    input_scene_position(output, x, y, &sx, &sy);

    if (phase == MDW_TOUCH_BEGIN) {
        if (contact->node || output->pointer_contact) return;
        double local_x, local_y;
        struct wlr_scene_surface *surface = input_surface_at(output, sx, sy, &local_x, &local_y);
        if (!surface) return;
        bool direct = wlr_surface_accepts_touch(surface->surface, seat);
        if (!direct && output->active_touches) return;
        if (server->touch_owner != output) mdw_output_cancel_touch(server->touch_owner);
        if (direct) {
            if (!wlr_seat_touch_notify_down(seat, surface->surface, time_msec(), id, local_x, local_y)) return;
        } else {
            if (!mdw_output_pointer(output, x, y)) return;
            output->pointer_contact = id + 1;
            button_source(output, MDW_PRIMARY, TOUCH_BUTTON, true);
        }
        server->touch_owner = output;
        contact->output = output;
        contact->node = &surface->buffer->node;
        ++output->active_touches;
        listen_signal(&contact->node->events.destroy, &contact->node_destroy, touch_node_destroyed);
    } else {
        if (server->touch_owner != output || !contact->node) return;
        if (output->pointer_contact) {
            if (phase == MDW_TOUCH_UPDATE) mdw_output_pointer(output, x, y);
            else if (phase == MDW_TOUCH_END) mdw_output_cancel_touch(output);
            return;
        } else if (phase == MDW_TOUCH_UPDATE) {
            int node_x, node_y;
            if (!wlr_scene_node_coords(contact->node, &node_x, &node_y)) {
                mdw_output_cancel_touch(output);
                return;
            }
            // Keep the original surface even after the finger crosses a popup or edge.
            wlr_seat_touch_notify_motion(seat, time_msec(), id, sx - node_x, sy - node_y);
        } else if (phase == MDW_TOUCH_END) {
            release_touch_contact(contact);
            wlr_seat_touch_notify_up(seat, time_msec(), id);
        } else return;
    }
    output->touch_frame_pending = !output->pointer_contact;
}

bool mdw_output_pointer_capture(MdwOutput *output, uint64_t serial, bool captured) {
    return output && (!captured || accepts_input(output)) &&
        mdw_pointer_capture(output->server, output, serial, captured);
}

bool mdw_output_relative(MdwOutput *output, uint64_t serial, double dx, double dy) {
    return accepts_input(output) && isfinite(dx) && isfinite(dy) &&
        mdw_pointer_relative(output->server, output, serial,
            dx * output->output->width / output->render_scale,
            dy * output->output->height / output->render_scale);
}

bool mdw_output_caret(MdwOutput *output, struct wlr_surface *surface, const struct wlr_box *rect, float caret[4]) {
    if (!output || !output->view || !output->output || !surface || rect->width < 0 || rect->height < 0) return false;
    struct SurfaceOrigin geometry = surface_origin(output, surface);
    if (!geometry.found || output->viewport_width <= 0 || output->viewport_height <= 0) return false;
    double x = (double)geometry.x + rect->x - output->scene_output->x;
    double y = (double)geometry.y + rect->y - output->scene_output->y;
    caret[0] = x * output->render_scale / output->viewport_width;
    caret[1] = y * output->render_scale / output->viewport_height;
    caret[2] = (x + rect->width) * output->render_scale / output->viewport_width;
    caret[3] = (y + rect->height) * output->render_scale / output->viewport_height;
    return true;
}

bool mdw_output_button(MdwOutput *output, MdwButton button, bool down) {
    if (!accepts_input(output) || output->server->pointer_owner != output ||
            button < MDW_PRIMARY || button > MDW_FORWARD) return false;
    button_source(output, button, HOST_BUTTON, down);
    return true;
}

bool mdw_output_scroll(MdwOutput *output, double horizontal, double vertical) {
    if (!accepts_input(output) || output->server->pointer_owner != output ||
            !isfinite(horizontal) || !isfinite(vertical) ||
            fabs(horizontal) > 10000 || fabs(vertical) > 10000) return false;
    if (horizontal != 0) wlr_seat_pointer_notify_axis(output->server->seat, time_msec(),
        WL_POINTER_AXIS_HORIZONTAL_SCROLL, horizontal, 0, WL_POINTER_AXIS_SOURCE_CONTINUOUS,
        WL_POINTER_AXIS_RELATIVE_DIRECTION_IDENTICAL);
    if (vertical != 0) wlr_seat_pointer_notify_axis(output->server->seat, time_msec(),
        WL_POINTER_AXIS_VERTICAL_SCROLL, vertical, 0, WL_POINTER_AXIS_SOURCE_CONTINUOUS,
        WL_POINTER_AXIS_RELATIVE_DIRECTION_IDENTICAL);
    wlr_seat_pointer_notify_frame(output->server->seat);
    return true;
}

bool mdw_output_key(MdwOutput *output, uint32_t code, bool down) {
    if (!accepts_input(output) || output->server->keyboard_owner != output ||
            !output->view->keyboard_allowed || code == 0 || code > KEY_MAX) return false;
    if (output->keys[code] != down) key_event(output, code, down);
    return true;
}

void mdw_output_destroy(MdwOutput *output) {
    if (!output) return;
    if (output->parent) {
        output->parent->dependents = NULL;
        mdw_output_refresh(output->parent);
        output->parent = NULL;
    }
    if (output->dependents) {
        output->dependents->parent = NULL;
        release_output(output->dependents);
        output->dependents->view = NULL;
        output->dependents = NULL;
    }
    release_output(output);
    wl_list_remove(&output->link);
    free(output);
}

bool mdw_window_close(MdwServer *server, uint64_t id) {
    struct MdwView *view = find_view(server, id);
    if (!view || !view->close) return false;
    view->close(view);
    return true;
}

bool mdw_window_disconnect(MdwServer *server, uint64_t id) {
    struct MdwView *view = find_view(server, id);
    if (!view) return false;
    wl_client_destroy(wl_resource_get_client(view->surface->resource));
    return true;
}

bool mdw_output_text(MdwOutput *output, uint64_t editor, const char *text, bool composing, int cursor) {
    return accepts_input(output) && output->server->keyboard_owner == output &&
        mdw_input_text(output->server, editor, text, composing, cursor);
}

bool mdw_output_edit_text(MdwOutput *output, uint64_t editor, uint32_t revision, uint32_t before, uint32_t after,
        const char *replacement, bool composing, int cursor) {
    return accepts_input(output) && output->server->keyboard_owner == output &&
        mdw_input_edit_text(output->server, editor, revision, before, after, replacement, composing, cursor);
}

int mdw_server_dispatch(MdwServer *server, int timeout_ms) {
    struct wl_event_loop *loop = wl_display_get_event_loop(server->display);
    // Only a blocking dispatch needs to send host-generated idle events before
    // waiting for the client's reply. Nonblocking dispatch itself drains idles.
    if (timeout_ms != 0) {
        wl_event_loop_dispatch_idle(loop);
        wl_display_flush_clients(server->display);
    }
    int result = wl_event_loop_dispatch(loop, timeout_ms);
    wl_display_flush_clients(server->display);
    return result;
}

void mdw_server_destroy(MdwServer *server) {
    if (!server) return;
    MdwOutput *output, *next;
    wl_list_for_each_safe(output, next, &server->outputs, link) mdw_output_destroy(output);
    if (server->display) wl_display_destroy_clients(server->display);
    mdw_cursor_finish(server);
    mdw_pointer_finish(server);
    mdw_input_finish(server);
    mdw_shell_finish(server);
    if (server->initial_output) wlr_output_destroy(server->initial_output);
    server->initial_output = NULL;
    if (server->shell) {
        wl_list_remove(&server->new_toplevel.link);
        wl_list_remove(&server->new_popup.link);
    }
    if (server->keyboard_initialized) {
        wl_list_remove(&server->modifiers.link);
        wlr_keyboard_finish(&server->keyboard);
    }
    mdw_content_finish(server);
    if (server->gpu_ready) {
        wl_event_source_remove(server->gpu_ready);
        close(server->gpu_ready_fd);
    }
    if (server->backend) wlr_backend_destroy(server->backend);
    if (server->display) wl_display_destroy(server->display);
    if (server->allocator) wlr_allocator_destroy(server->allocator);
    if (server->renderer) wlr_renderer_destroy(server->renderer);
    free(server);
}
