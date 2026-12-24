#ifndef MAGICDESK_WAYLAND_INTERNAL_H
#define MAGICDESK_WAYLAND_INTERNAL_H

#include "wayland_server.h"
#include <wayland-server-core.h>
#include <wlr/types/wlr_keyboard.h>
#include <wlr/types/wlr_scene.h>

struct wlr_xdg_popup;

/* One rendered surface family, independent of its xdg or shell role. */
struct MdwView {
    struct wl_list link;
    MdwServer *server;
    uint64_t id;
    struct wlr_surface *surface;
    struct wlr_scene *scene;
    struct wl_list watches, popups;
    struct wl_event_source *geometry_idle;
    pixman_region32_t input, geometry_scratch;
    pixman_region32_t dependent_input;
    struct wlr_box dependent_paint;
    bool dependent_complete;
    struct wlr_box paint, popup_bounds;
    uint64_t geometry_revision;
    bool geometry_mapped, geometry_complete, collecting_complete, finishing;
    bool transparent;
    bool keyboard_allowed;
    void (*configure)(struct MdwView *, int width, int height);
    void (*constrain)(struct MdwView *, int *width, int *height);
    void (*activate)(struct MdwView *, bool active);
    void (*close)(struct MdwView *);
};

struct MdwServer {
    struct wl_display *display;
    struct wlr_backend *backend;
    struct wlr_renderer *renderer;
    struct wlr_allocator *allocator;
    struct wlr_output_layout *output_layout;
    struct wl_event_source *gpu_ready;
    int gpu_ready_fd;
    struct wlr_xdg_shell *shell;
    struct wlr_layer_shell_v1 *layer_shell;
    struct wlr_output *shell_output;
    struct wlr_output *initial_output;
    bool initial_output_borrowed;
    struct wlr_foreign_toplevel_manager_v1 *foreign_manager;
    struct wl_list foreign_windows;
    struct wlr_seat *seat;
    struct wlr_keyboard keyboard;
    struct MdwInput *input;
    struct MdwCursor *cursor;
    struct MdwPointer *pointer;
    struct MdwContent *content;
    bool keyboard_initialized;
    struct wl_listener modifiers;
    MdwOutput *pointer_owner, *keyboard_owner;
    MdwOutput *touch_owner;
    struct wl_listener new_toplevel, new_popup;
    struct wl_listener new_layer;
    struct wl_list windows, views, outputs, layers;
    uint64_t next_id;
    MdwEvents events;
    const char *socket;
};

bool mdw_view_init(MdwServer *server, struct MdwView *view, struct wlr_surface *surface);
void mdw_view_finish(struct MdwView *view);
void mdw_view_unmap(struct MdwView *view);
void mdw_view_keyboard(struct MdwView *view, bool allowed);
void mdw_view_observe(struct MdwView *view);
void mdw_view_geometry_finish(struct MdwView *view);
void mdw_popup_create(struct MdwView *view, struct wlr_xdg_popup *popup, struct wlr_scene_tree *parent);
void mdw_view_popup_bounds(struct MdwView *view, const struct wlr_box *bounds);
void mdw_view_dismiss_popups(struct MdwView *view);
void mdw_shell_finish(MdwServer *server);
void mdw_toplevels_clear(MdwServer *server);
bool mdw_toplevels_prepare(MdwServer *server);
struct wlr_output *mdw_monitor_acquire(MdwServer *server, int width, int height);
void mdw_monitor_release(MdwServer *server, struct wlr_output *output);
bool mdw_scene_render_transparent(struct wlr_scene_output *output);
bool mdw_scene_render_family(struct wlr_scene_output *output, struct wlr_surface *owner, bool dependents);
bool mdw_input_init(MdwServer *server);
bool mdw_cursor_init(MdwServer *server);
bool mdw_pointer_init(MdwServer *server);
void mdw_pointer_finish(MdwServer *server);
void mdw_pointer_refresh(MdwServer *server);
void mdw_pointer_moved(MdwServer *server);
void mdw_pointer_refocus(MdwServer *server);
void mdw_pointer_enter(struct wlr_seat *seat, struct wlr_surface *surface, double x, double y);
bool mdw_pointer_locked(MdwServer *server, MdwOutput *output);
bool mdw_pointer_capture(MdwServer *server, MdwOutput *output, uint64_t serial, bool captured);
bool mdw_pointer_relative(MdwServer *server, MdwOutput *output, uint64_t serial, double dx, double dy);
void mdw_pointer_motion(MdwServer *server, double dx, double dy);
void mdw_cursor_finish(MdwServer *server);
void mdw_cursor_refresh(MdwServer *server);
void mdw_input_finish(MdwServer *server);
void mdw_input_refresh(MdwServer *server);
void mdw_input_geometry(MdwServer *server);
bool mdw_output_caret(MdwOutput *output, struct wlr_surface *surface, const struct wlr_box *rect, float caret[4]);
bool mdw_input_text(MdwServer *server, uint64_t editor, const char *text, bool composing, int cursor);
bool mdw_input_edit_text(MdwServer *server, uint64_t editor, uint32_t revision, uint32_t before, uint32_t after,
    const char *replacement, bool composing, int cursor);
bool mdw_content_init(MdwServer *server);
void mdw_content_finish(MdwServer *server);
bool mdw_content_pointer_held(MdwServer *server);
void mdw_content_output_released(MdwServer *server, MdwOutput *output);

#endif
