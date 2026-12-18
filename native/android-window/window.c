#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "window.h"
#include "../magicdesk_fd_message.h"
#include <errno.h>
#include <unistd.h>
#include <sys/stat.h>

int md_initial_extent(int available, int limit) {
    if (available <= 0) return limit;
    int extent = available - available / 4;
    return extent < 320 ? 320 : extent > limit ? limit : extent;
}

void md_send(struct md_window *w, int type, int a, int b, int c) {
    if (w->closed || w->failed) return;
    struct md_packet p = {type, a, b, c};
    ssize_t n;
    do { n = send(w->socket, &p, sizeof(p), MSG_NOSIGNAL); } while (n < 0 && errno == EINTR);
    if (n != sizeof(p)) w->failed = true;
}

int md_x11_density(int pixels, int millimeters) {
    if (pixels <= 0 || millimeters <= 0) return 160;
    // A logical pixel is 1/96 inch on X11, 1/160 inch on Android.
    int dpi = (int)(pixels * 25.4 * 160 / (millimeters * 96.0) + 0.5);
    return dpi < 80 ? 80 : dpi > 640 ? 640 : dpi;
}

void md_size(struct md_window *w, int width, int height, int scale, int density) {
    if (width <= 0 || height <= 0 || scale <= 0) return;
    w->logical_width = width;
    w->logical_height = height;
    if (width < 320) width = 320;
    if (height < 320) height = 320;
    // Negotiate resolution, not window geometry. The preferred scale remains
    // with the compositor so a smaller window immediately regains detail.
    while (scale > 1 && (width > MD_MAX_SIDE / scale || height > MD_MAX_SIDE / scale
            || (int64_t)width * height > MD_MAX_PIXELS / scale / scale)) scale--;
    if (width > MD_MAX_SIDE || height > MD_MAX_SIDE || (int64_t)width * height > MD_MAX_PIXELS) {
        // Find the largest integral long edge that fits both limits. Use
        // the same ratio for DPI, preserving the app's logical layout.
        int large = width > height ? width : height, small = width > height ? height : width;
        int low = 320, high = large < MD_MAX_SIDE ? large : MD_MAX_SIDE;
        while (low < high) {
            int edge = (low + high + 1) / 2;
            if (edge * ((int64_t)small * edge / large) <= MD_MAX_PIXELS) low = edge;
            else high = edge - 1;
        }
        density = ((int64_t)density * low + large / 2) / large;
        if (density < 80) density = 80;
        width = (int64_t)width * low / large;
        height = (int64_t)height * low / large;
    }
    if (width < 320) width = 320;
    if (height < 320) height = 320;
    width *= scale;
    height *= scale;
    density *= scale;
    w->scale = scale;
    if (w->requested_width == width && w->requested_height == height && w->density == density) return;
    w->requested_width = width;
    w->requested_height = height;
    w->density = density;
    md_send(w, MD_SIZE, width, height, density);
}

static int map_axis(int value, int logical, int pixels) {
    if (logical <= 0 || logical == pixels || value < 0) return value;
    if (value >= logical) return pixels;
    return (int64_t)value * pixels / logical;
}

static void position(struct md_window *w, int type, int action, int x, int y) {
    md_send(w, type, action, map_axis(x, w->logical_width, w->requested_width),
            map_axis(y, w->logical_height, w->requested_height));
}

void md_scroll(struct md_window *w, int delta, int x, int y) {
    position(w, MD_SCROLL, delta, x, y);
}

void md_pointer(struct md_window *w, enum md_pointer action, int x, int y) {
    if (action == MD_PRESS) w->dragging = true;
    if (action == MD_RELEASE_BUTTON) w->dragging = false;
    if (action == MD_HOVER && w->dragging) action = MD_DRAG;
    position(w, MD_POINTER, action, x, y);
}

void md_focus(struct md_window *w, bool focus) {
    if (!focus) w->dragging = w->f11 = false;
    md_send(w, MD_FOCUS, focus, 0, 0);
}

// Only an app-initiated entry can be undone by the app. A manual exit
// suppresses re-entry until the next distinct immersive request.
static void fullscreen(struct md_window *w, bool enable, bool automatic) {
    w->automatic = enable && automatic;
    if (w->fullscreen == enable) return;
    w->fullscreen = enable;
    md_request_fullscreen(enable);
}

void md_observe_fullscreen(struct md_window *w, bool enabled) {
    w->fullscreen = enabled;
    if (!enabled) w->automatic = false;
}

static void immersive(struct md_window *w, bool enable) {
    if (w->immersive == enable) return;
    w->immersive = enable;
    if (enable ? !w->fullscreen : w->automatic) fullscreen(w, enable, true);
}

void md_key(struct md_window *w, int code, bool down) {
    if (code == 87) { // Linux KEY_F11
        if (down && !w->f11) fullscreen(w, !w->fullscreen, false);
        w->f11 = down;
        return;
    }
    md_send(w, MD_KEY, code, down, 0);
}

void md_receive(struct md_window *w, void (*pool)(struct md_window *, int),
        void (*frame)(struct md_window *, int)) {
    struct md_packet p;
    int fd, count;
    ssize_t n;
    do {
        n = md_recv_fds(w->socket, &p, sizeof(p), MSG_WAITALL, &fd, 1, &count);
    } while (n < 0 && errno == EINTR);
    if (n == 0) w->closed = true;
    else if (n != sizeof(p)) w->failed = true;
    else if (p.type == MD_POOL && count == 1 && p.a > 0 && p.b >= 320 && p.c >= 320
            && p.b <= MD_MAX_SIDE && p.c <= MD_MAX_SIDE && p.b * p.c <= MD_MAX_PIXELS) {
        struct stat st;
        if (fstat(fd, &st) || st.st_size != p.b * p.c * 4 * MD_SLOTS) w->failed = true;
        else {
            w->generation = p.a;
            w->width = p.b;
            w->height = p.c;
            pool(w, fd);
        }
    } else if (p.type == MD_IMMERSIVE && !count) {
        immersive(w, p.a != 0);
    } else if (p.type == MD_ACTIVATE && !count) {
        char token[MD_ACTIVATION_BYTES];
        if (recv(w->socket, token, sizeof(token), MSG_WAITALL) != sizeof(token)) w->failed = true;
        else {
            token[sizeof(token) - 1] = 0;
            md_activate(token);
            if (p.a) fullscreen(w, true, false);
        }
    } else if (p.type == MD_FRAME && !count && p.a > 0 && p.a == w->generation
            && p.b >= 0 && p.b < MD_SLOTS) frame(w, p.b);
    else w->failed = true;
    if (count) close(fd);
}
