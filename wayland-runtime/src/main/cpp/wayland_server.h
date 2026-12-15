#ifndef MAGICDESK_WAYLAND_SERVER_H
#define MAGICDESK_WAYLAND_SERVER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <graphics.h>

typedef struct MdwServer MdwServer;
typedef struct MdwOutput MdwOutput;
typedef enum { MDW_PRIMARY, MDW_MIDDLE, MDW_SECONDARY, MDW_BACK, MDW_FORWARD } MdwButton;
typedef enum { MDW_TOPLEVEL_ACTIVATE, MDW_TOPLEVEL_MAXIMIZE, MDW_TOPLEVEL_FULLSCREEN,
    MDW_TOPLEVEL_UNMAXIMIZE, MDW_TOPLEVEL_UNFULLSCREEN, MDW_TOPLEVEL_CLOSE,
    MDW_TOPLEVEL_MINIMIZE, MDW_TOPLEVEL_UNMINIMIZE } MdwToplevelAction;

typedef struct {
	uint64_t id;
	uint64_t parent;
	const char *title;
	const char *app_id;
	bool mapped;
	int width;
	int height;
    int min_width, min_height, max_width, max_height;
    uint64_t request_serial;
    bool fullscreen;
    uint64_t maximize_serial;
    bool maximized;
    uint64_t minimize_serial;
    bool minimize_requested;
} MdwWindow;

typedef enum { MDW_BACKGROUND, MDW_BOTTOM, MDW_TOP, MDW_OVERLAY } MdwLayer;
typedef enum { MDW_KEYBOARD_NONE, MDW_KEYBOARD_ON_DEMAND, MDW_KEYBOARD_EXCLUSIVE } MdwKeyboard;
enum { MDW_ANCHOR_LEFT = 1, MDW_ANCHOR_TOP = 2, MDW_ANCHOR_RIGHT = 4, MDW_ANCHOR_BOTTOM = 8 };

typedef struct {
    uint64_t id;
    const char *name;
    bool mapped;
    bool configure_needed;
    MdwLayer layer;
    MdwKeyboard keyboard;
    uint32_t anchors;
    uint32_t width, height;
    int32_t margin_left, margin_top, margin_right, margin_bottom;
    int32_t exclusive_zone;
} MdwShellSurface;

typedef struct { int32_t left, top, right, bottom; } MdwRect;
typedef struct {
    uint64_t id, parent;
    int role; /* 0 owner, 1 popup, 2 subsurface, 3 other surface. */
    MdwRect bounds;
    bool mapped, enabled, focused;
} MdwSurfaceInspection;
size_t mdw_view_inspect(MdwServer *server, uint64_t view, MdwSurfaceInspection *nodes,
        size_t capacity, bool *found, bool *truncated);
enum { MDW_MAX_INPUT_RECTS = 512 };
typedef struct {
    uint64_t id, revision;
    bool mapped, input_complete;
    MdwRect paint;
    const MdwRect *input; /* Borrowed for this callback; surface-family coordinates. */
    size_t input_count;
    bool dependents;
} MdwViewGeometry;

typedef struct {
	MdgImage *image; /* Borrowed for this frame callback. */
	int width;
	int height;
} MdwFrame;

typedef struct {
    uint64_t editor; /* Zero disables input; renewed on each field enable. */
    uint32_t revision, cursor, anchor, purpose, hints;
    const char *surrounding; /* Borrowed UTF-8, null when the client supplies no context. */
    bool caret_valid;
    bool input_method_change;
    float caret[4]; /* Normalized output rectangle; no guessed baseline. */
} MdwTextState;

typedef struct {
	void (*window)(void *context, uint64_t id, const MdwWindow *window);
    /* Validated interactive pointer request; zero edges means move, otherwise xdg resize edges. */
    void (*window_gesture)(void *context, uint64_t id, uint32_t edges);
    void (*shell)(void *context, uint64_t id, const MdwShellSurface *surface);
    void (*geometry)(void *context, const MdwViewGeometry *geometry);
    void (*toplevel_action)(void *context, uint64_t id, MdwToplevelAction action);
    void (*text_input)(void *context, MdwOutput *output, const MdwTextState *state);
    /* Borrowed ARGB pixels, never rendered into the client image. Null selects the host default. */
    void (*cursor)(void *context, MdwOutput *output, const uint32_t *pixels,
        int width, int height, int hotspot_x, int hotspot_y, bool hidden);
    /* Nonzero serial requests relative capture; zero revokes it. Host confirms the exact serial. */
    void (*pointer_capture)(void *context, MdwOutput *output, uint64_t serial);
	void (*frame)(void *context, MdwOutput *output, const MdwFrame *frame);
	bool (*can_render)(void *context, MdwOutput *output);
	void (*error)(void *context, const char *message);
    void (*content_offer)(void *context, int channel, uint64_t id, MdwOutput *output, const char *types);
    void (*content_request)(void *context, int channel, uint64_t id, uint64_t request, const char *type);
    /* Borrowed sealed FD, or -1 when the producer rejected/timed out. */
    void (*content_reply)(void *context, uint64_t request, int fd);
    void (*drag_event)(void *context, MdwOutput *output, uint64_t offer, bool finished, bool accepted);
	void *context;
} MdwEvents;

enum { MDW_CONTENT_CLIPBOARD, MDW_CONTENT_DRAG };
void mdw_content_enable(MdwServer *server, bool enabled);
bool mdw_content_publish(MdwServer *server, int channel, uint64_t id, const char *types);
bool mdw_content_read(MdwServer *server, int channel, uint64_t id, uint64_t request, const char *type);
void mdw_content_reply(MdwServer *server, uint64_t request, int fd);
typedef enum { MDW_DRAG_BEGIN, MDW_DRAG_ENTER, MDW_DRAG_MOVE, MDW_DRAG_LEAVE,
    MDW_DRAG_DROP, MDW_DRAG_FINISH, MDW_DRAG_ABORT } MdwDragAction;
void mdw_content_drag(MdwServer *server, MdwOutput *output, MdwDragAction action,
    uint64_t offer, double x, double y, bool accepted);

MdwServer *mdw_server_create(bool software_only);
// Initial geometry of the session's persistent primary monitor. Application and
// workspace hosts borrow it; creating it acquires no rendering or input owner.
bool mdw_server_initial_output(MdwServer *server, int width, int height, double scale);
void mdw_server_set_events(MdwServer *server, const MdwEvents *events);
/* Optional one-shot host clock; null retains the native event-loop timer. */
bool mdw_server_set_frame_clock(MdwServer *server, int refresh, void (*request)(void *), void *context);
void mdw_server_frame(MdwServer *server, int64_t time_ns);
const char *mdw_server_socket(const MdwServer *server);
/* Immutable startup metadata; no driver queries. */
const char *mdw_server_renderer_description(const MdwServer *server);
int mdw_server_fd(MdwServer *server);
int mdw_server_connect(MdwServer *server);
// Consumes a connected Unix FD, including on rejection. Serialized with protocol dispatch.
void mdw_server_accept(MdwServer *server, int fd);
int mdw_server_dispatch(MdwServer *server, int timeout_ms);
void mdw_server_destroy(MdwServer *server);
/* Explicit shell admission. Removing the output closes its shell surfaces, not applications. */
bool mdw_server_shell_output(MdwServer *server, int width, int height);
bool mdw_server_shell_refresh(MdwServer *server, int refresh);
bool mdw_server_toplevel(MdwServer *server, uint64_t id, const char *title, const char *app_id,
        bool active, bool maximized, bool fullscreen, bool minimized, bool removed);
bool mdw_shell_surface_configure(MdwServer *server, uint64_t id,
    int x, int y, int width, int height);
MdwOutput *mdw_output_create(MdwServer *server, uint64_t window, int width, int height, double scale);
MdwOutput *mdw_output_borrow_dependents(MdwOutput *parent);
bool mdw_output_resize(MdwOutput *output, int width, int height, double scale);
bool mdw_output_scale(MdwOutput *output, double scale);
/* Select rendered family coordinates without configuring the client's content size. */
bool mdw_output_viewport(MdwOutput *output, int x, int y, int width, int height);
bool mdw_output_set_visible(MdwOutput *output, bool visible);
bool mdw_output_set_refresh(MdwOutput *output, int refresh);
bool mdw_output_refresh(MdwOutput *output);
void mdw_output_frame_consumed(MdwOutput *output);
bool mdw_output_focus(MdwOutput *output, bool focused);
bool mdw_output_pointer(MdwOutput *output, double x, double y);
// Phase values mirror HostedTouchPhase across the Android transport.
enum MdwTouchPhase { MDW_TOUCH_BEGIN, MDW_TOUCH_UPDATE, MDW_TOUCH_END };
void mdw_output_touch(MdwOutput *output, int32_t contact, enum MdwTouchPhase phase, double x, double y);
void mdw_output_touch_frame(MdwOutput *output);
void mdw_output_cancel_touch(MdwOutput *output);
bool mdw_output_pointer_capture(MdwOutput *output, uint64_t serial, bool captured);
/* Relative deltas use fractions of the rendered viewport, without absolute-position clamping. */
bool mdw_output_relative(MdwOutput *output, uint64_t serial, double dx, double dy);
bool mdw_output_button(MdwOutput *output, MdwButton button, bool down);
bool mdw_output_scroll(MdwOutput *output, double horizontal, double vertical);
bool mdw_output_key(MdwOutput *output, uint32_t evdev_code, bool down);
bool mdw_output_text(MdwOutput *output, uint64_t editor, const char *text, bool composing, int cursor);
bool mdw_output_edit_text(MdwOutput *output, uint64_t editor, uint32_t revision, uint32_t before, uint32_t after,
    const char *replacement, bool composing, int cursor);
void mdw_output_destroy(MdwOutput *output);
bool mdw_window_close(MdwServer *server, uint64_t window);
bool mdw_window_disconnect(MdwServer *server, uint64_t window);
bool mdw_window_confirm_fullscreen(MdwServer *server, uint64_t window, uint64_t request_serial, bool fullscreen);
bool mdw_window_confirm_maximized(MdwServer *server, uint64_t window, uint64_t serial, bool maximized);
bool mdw_window_confirm_minimize(MdwServer *server, uint64_t id, uint64_t serial);

#endif
