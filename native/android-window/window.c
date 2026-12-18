#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "window.h"
#include "../magicdesk_fd_message.h"
#include "../magicdesk_unix_connect.h"
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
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
    if (width > MD_MAX_SIDE || height > MD_MAX_SIDE || width * height > MD_MAX_PIXELS) {
        w->failed = true;
        return;
    }
    // Negotiate resolution, not window geometry. The preferred scale remains
    // with the compositor so a smaller window immediately regains detail.
    while (scale > 1 && (width > MD_MAX_SIDE / scale || height > MD_MAX_SIDE / scale
            || width * height > MD_MAX_PIXELS / scale / scale)) scale--;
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

void md_pointer(struct md_window *w, enum md_pointer action, int x, int y) {
    if (action == MD_PRESS) w->dragging = true;
    if (action == MD_RELEASE_BUTTON) w->dragging = false;
    if (action == MD_HOVER && w->dragging) action = MD_DRAG;
    md_send(w, MD_POINTER, action, x, y);
}

void md_focus(struct md_window *w, bool focus) {
    if (!focus) w->dragging = false;
    md_send(w, MD_FOCUS, focus, 0, 0);
}

void md_key(struct md_window *w, int code, bool down) {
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
    } else if (p.type == MD_ACTIVATE && !count) {
        char token[MD_ACTIVATION_BYTES];
        if (recv(w->socket, token, sizeof(token), MSG_WAITALL) != sizeof(token)) w->failed = true;
        else {
            token[sizeof(token) - 1] = 0;
            md_activate(token);
        }
    } else if (p.type == MD_FRAME && !count && p.a > 0 && p.a == w->generation
            && p.b >= 0 && p.b < MD_SLOTS) frame(w, p.b);
    else w->failed = true;
    if (count) close(fd);
}

// Install only in a freshly-created session directory. The menu and the
// command contain no credentials; both need the live session environment.
static int menu(const char *runtime, const char *helper) {
    if (!runtime || runtime[0] != '/' || !helper || helper[0] != '/') return 1;
    if (chdir(runtime) || mkdir("android", 0700) || chdir("android")
            || mkdir("applications", 0700) || mkdir("bin", 0700)
            || symlink(helper, "bin/magicdesk-android")) return 1;
    static const char entry[] =
        "[Desktop Entry]\nType=Application\nName=Android Apps\n"
        "Name[ru]=Приложения Android\n"
        "Name[de]=Android-Apps\n"
        "Name[es]=Aplicaciones de Android\n"
        "Name[fr]=Applications Android\n"
        "Name[pt_BR]=Aplicativos Android\n"
        "Name[ja]=Android アプリ\n"
        "Name[zh_CN]=Android 应用\n"
        "Exec=magicdesk-android\nIcon=phone\nTerminal=false\n"
        "Categories=System;\nStartupWMClass=MagicDeskAndroid\n";
    int fd = open("applications/magicdesk-android.desktop", O_CREAT | O_EXCL | O_WRONLY, 0600);
    if (fd < 0) return 1;
    bool ok = write(fd, entry, sizeof(entry) - 1) == sizeof(entry) - 1;
    return close(fd) || !ok;
}

int main(int argc, char **argv) {
    if (argc == 3 && !strcmp(argv[1], "--menu")) return menu(argv[2], getenv("MAGICDESK_ANDROID"));
    if (argc != 1) return 2;
    const char *endpoint = getenv("MAGICDESK_WINDOW_SOCKET");
    const char *secret = getenv("MAGICDESK_WINDOW_TOKEN");
    if (!endpoint || !*endpoint || !secret || strlen(secret) != 64) {
        fputs("Start this command inside a MagicDesk Linux desktop.\n", stderr);
        return 1;
    }
    struct md_window window = { .socket = md_unix_connect(endpoint, MD_UNIX_WAIT) };
    if (window.socket < 0) { perror("MagicDesk window connection"); return 1; }
    struct { char secret[64]; char activation[MD_ACTIVATION_BYTES]; } request = {0};
    memcpy(request.secret, secret, sizeof(request.secret));
    const char *token = getenv("XDG_ACTIVATION_TOKEN");
    if (token && strlen(token) < sizeof(request.activation)) strcpy(request.activation, token);
    // EVENT_WAIT: the Android user selects an app or closes the request.
    ssize_t n = send(window.socket, &request, sizeof(request), MSG_NOSIGNAL) == sizeof(request)
            ? recv(window.socket, window.title, sizeof(window.title), MSG_WAITALL) : -1;
    unsetenv("MAGICDESK_WINDOW_SOCKET");
    unsetenv("MAGICDESK_WINDOW_TOKEN");
    if (n != sizeof(window.title)) {
        fputs("No Android window was granted. Check the MagicDesk viewer.\n", stderr);
        close(window.socket);
        return 1;
    }
    window.title[sizeof(window.title) - 1] = 0;
    int result = *window.title ? md_run(&window) : 0;
    close(window.socket);
    return result;
}
