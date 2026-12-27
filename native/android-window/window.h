#pragma once

#include <stdbool.h>
#include <stdint.h>

// Local ARM64 protocol. Each pool is one sealed XRGB8888 memfd; the consumer
// owns a slot from FRAME until RELEASE, never until just the next socket read.
enum { MD_SLOTS = 3, MD_TITLE_BYTES = 256, MD_ACTIVATION_BYTES = 256 };
enum { MD_ICON_SIDE = 64, MD_ICON_WORDS = 2 + MD_ICON_SIDE * MD_ICON_SIDE };
enum { MD_MAX_PIXELS = 4194304, MD_MAX_SIDE = 8192 };
enum md_message {
    MD_POOL = 1, MD_FRAME, MD_ACTIVATE, MD_IMMERSIVE, MD_DROP_FD, MD_DROP_RESULT, MD_CLIPBOARD,
    MD_EXPORT_OFFER, MD_EXPORT_RESULT,
    MD_SIZE = 10, MD_RELEASE, MD_FOCUS, MD_VISIBLE, MD_KEY, MD_POINTER, MD_SCROLL, MD_DROP, MD_PASTE,
    MD_EXPORT_DROP, MD_EXPORT_CANCEL, MD_CLIENT
};
enum md_format { MD_NONE, MD_TEXT, MD_HTML, MD_PNG, MD_FILES };
enum md_format md_format(const char *mime);
enum md_pointer { MD_HOVER, MD_PRESS, MD_DRAG, MD_RELEASE_BUTTON, MD_LEAVE };
struct md_packet { int32_t type, a, b, c; };
struct md_window {
    int socket;
    int generation, width, height;
    int requested_width, requested_height, scale, density;
    int logical_width, logical_height;
    bool fullscreen, automatic, immersive, f11;
    bool closed, failed, dragging;
    int export_id;
    bool export_text;
    bool (*start_drag)(void);
    void (*export_result)(int fd, bool text);
    void (*drop_fd)(int fd);
    void (*drop_result)(bool accepted);
    void (*clipboard)(int fd);
    char title[MD_TITLE_BYTES];
    char app_id[256];
    const uint32_t *icon;
};

int md_run(struct md_window *window);
void md_activate(const char *token);
void md_request_fullscreen(bool fullscreen);
void md_observe_fullscreen(struct md_window *window, bool fullscreen);
struct md_extent { int width, height; };
struct md_extent md_initial_size(int width, int height, int density);
void md_send(struct md_window *window, int type, int a, int b, int c);
void md_drop(struct md_window *window, enum md_format format, int bytes,
        void (*write)(int), void (*finish)(bool));
int md_x11_density(int pixels, int millimeters);
void md_size(struct md_window *window, int width, int height, int preferred_scale, int density);
void md_pointer(struct md_window *window, enum md_pointer action, int x, int y);
void md_scroll(struct md_window *window, int delta, int x, int y);
void md_focus(struct md_window *window, bool focus);
void md_key(struct md_window *window, int code, bool down);
// The pool callback borrows the FD. Frame callbacks must eventually release
// each submitted slot, unless the pool has been replaced in the meantime.
void md_receive(struct md_window *window, void (*pool)(struct md_window *, int),
        void (*frame)(struct md_window *, int));
