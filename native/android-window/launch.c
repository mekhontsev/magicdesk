#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "window.h"
#include "../magicdesk_unix_connect.h"
#include <arpa/inet.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <sys/time.h>

#define APP_PREFIX "magicdesk-android-"
#define APP_CATEGORY "X-MagicDesk-Android"
enum { PACKAGE_BYTES = 224 };
enum { FULLSCREEN = 1, REQUEST_ICON = 2 };
struct request {
    char secret[64], activation[MD_ACTIVATION_BYTES], package[PACKAGE_BYTES];
    int32_t catalog, flags;
};
struct response { char title[MD_TITLE_BYTES], package[PACKAGE_BYTES]; };

static bool package_name(const char *s) {
    if (!*s || strlen(s) >= PACKAGE_BYTES) return false;
    bool start = true;
    for (; *s; s++) {
        if (!start && *s == '.') { start = true; continue; }
        if (!((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z')
                || (!start && ((*s >= '0' && *s <= '9') || *s == '_')))) return false;
        start = false;
    }
    return !start;
}

static int connect_session(struct request *request) {
    const char *endpoint = getenv("MAGICDESK_WINDOW_SOCKET");
    const char *secret = getenv("MAGICDESK_WINDOW_TOKEN");
    if (!endpoint || !*endpoint || !secret || strlen(secret) != sizeof(request->secret)) return -1;
    int fd = md_unix_connect(endpoint, MD_UNIX_WAIT);
    if (fd < 0) return -1;
    memcpy(request->secret, secret, sizeof(request->secret));
    ssize_t n = send(fd, request, sizeof(*request), MSG_NOSIGNAL);
    memset(request->secret, 0, sizeof(request->secret));
    if (n == sizeof(*request)) return fd;
    close(fd);
    return -1;
}

static bool save(const char *path, const void *data, size_t bytes) {
    int fd = open(path, O_CREAT | O_EXCL | O_WRONLY | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    bool ok = write(fd, data, bytes) == (ssize_t)bytes;
    if (close(fd) || !ok) { unlink(path); return false; }
    return true;
}

static bool field(int fd, void *data, size_t max, size_t *size) {
    uint32_t length;
    if (recv(fd, &length, 4, MSG_WAITALL) != 4) return false;
    *size = ntohl(length);
    return *size <= max && (!*size || recv(fd, data, *size, MSG_WAITALL) == (ssize_t)*size);
}

static bool window_icon(struct md_window *window, uint32_t icon[MD_ICON_WORDS]) {
    const size_t bytes = (MD_ICON_WORDS - 2) * sizeof(*icon);
    size_t length;
    if (!field(window->socket, icon + 2, bytes, &length)) return false;
    if (!length) return true;
    if (length != bytes) return false;
    icon[0] = icon[1] = MD_ICON_SIDE;
    window->icon = icon;
    return true;
}

static bool catalog(int fd) {
    static const char group[] =
        "<Menu><Name>Applications</Name><Menu><Name>Android</Name>"
        "<Directory>magicdesk-android.directory</Directory>"
        "<Include><Category>" APP_CATEGORY "</Category></Include></Menu></Menu>\n";
    static const char directory[] = "[Desktop Entry]\nType=Directory\nName=Android\nIcon=phone\n";
    uint32_t count;
    if (recv(fd, &count, 4, MSG_WAITALL) != 4 || ntohl(count) > 8192) return false;
    if (mkdir("icons", 0700) || mkdir("desktop-directories", 0700) || mkdir("menus", 0700)
            || mkdir("menus/applications-merged", 0700)
            || !save("desktop-directories/magicdesk-android.directory", directory, sizeof(directory)-1)
            || !save("menus/applications-merged/magicdesk-android.menu", group, sizeof(group)-1)) return false;
    FILE *index = fopen("packages", "wx");
    if (!index) return false;
    bool ok = true;
    for (uint32_t i = 0; i < ntohl(count); ++i) {
        char package[PACKAGE_BYTES], label[1024], path[320], entry[2048];
        unsigned char image[32768];
        size_t p, l, png;
        if (!field(fd, package, sizeof(package)-1, &p) || !field(fd, label, sizeof(label)-1, &l)
                || !field(fd, image, sizeof(image), &png)) { ok = false; break; }
        package[p] = label[l] = 0;
        if (p != strlen(package) || !package_name(package)) continue;
        // A label is data, never a desktop entry field or an Exec argument.
        for (size_t j = 0; j < l; j++)
            if ((unsigned char)label[j] < 32 || label[j] == '\\' || label[j] == 127) label[j] = ' ';
        if (!*label) strcpy(label, package);
        char icon[256] = "phone";
        if (png) {
            snprintf(path, sizeof(path), "icons/" APP_PREFIX "%s.png", package);
            if (save(path, image, png)) snprintf(icon, sizeof(icon), APP_PREFIX "%s", package);
        }
        int n = snprintf(entry, sizeof(entry), "[Desktop Entry]\nType=Application\nName=%s\n"
                "Exec=magicdesk-android %s\nIcon=%s\nStartupWMClass=" APP_PREFIX "%s\n"
                "Categories=" APP_CATEGORY ";\nKeywords=Android;%s;\nTerminal=false\n",
                label, package, icon, package, package);
        snprintf(path, sizeof(path), "applications/" APP_PREFIX "%s.desktop", package);
        if (n <= 0 || (size_t)n >= sizeof(entry) || !save(path, entry, n)
                || fprintf(index, "%s\t%s\n", package, label) < 0) { ok = false; break; }
    }
    return !fclose(index) && ok;
}

// Only the session owns this directory. Neither the menu nor the index contains a credential.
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
        "Categories=System;\n";
    if (!save("applications/magicdesk-android.desktop", entry, sizeof(entry)-1)) return 1;
    const char *publish = getenv("MAGICDESK_WINDOW_CATALOG");
    if (publish && !strcmp(publish, "1")) {
        struct request req = {.catalog = 1};
        int fd = connect_session(&req);
        // EVENT_WAIT: a stalled catalog must not prevent desktop startup.
        struct timeval limit = {.tv_sec = 10};
        if (fd < 0 || setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &limit, sizeof(limit)) || !catalog(fd))
            fputs("MagicDesk: Android application menu incomplete\n", stderr);
        if (fd >= 0) close(fd);
    }
    return 0;
}

static int list(void) {
    const char *path = getenv("MAGICDESK_ANDROID_MENU");
    FILE *index = path && !chdir(path) ? fopen("packages", "r") : NULL;
    if (!index) {
        fputs("No Android app catalog in this session. Run magicdesk-android to choose an app in the viewer.\n", stderr);
        return 1;
    }
    char line[1280];
    while (fgets(line, sizeof(line), index)) fputs(line, stdout);
    int failed = ferror(index);
    fclose(index);
    return failed || ferror(stdout);
}

int main(int argc, char **argv) {
    static const char usage[] = "Usage: magicdesk-android [--fullscreen] [PACKAGE] | --list\n";
    if (argc == 3 && !strcmp(argv[1], "--menu")) return menu(argv[2], getenv("MAGICDESK_ANDROID"));
    if (argc == 2 && !strcmp(argv[1], "--list")) return list();
    if (argc == 2 && !strcmp(argv[1], "--help")) { fputs(usage, stdout); return 0; }
    struct request req = {0};
    for (int i = 1; i < argc; ++i) {
        if (!(req.flags & FULLSCREEN) && !strcmp(argv[i], "--fullscreen")) req.flags |= FULLSCREEN;
        else if (!*req.package && package_name(argv[i])) strcpy(req.package, argv[i]);
        else { fputs(usage, stderr); return 2; }
    }
    const char *token = getenv("XDG_ACTIVATION_TOKEN");
    if (token && strlen(token) < sizeof(req.activation)) strcpy(req.activation, token);
#ifdef MD_WINDOW_ICON
    req.flags |= REQUEST_ICON;
#endif
    struct md_window window = { .socket = connect_session(&req), .fullscreen = (req.flags & FULLSCREEN) != 0 };
    if (window.socket < 0) {
        fputs("Start this command inside a MagicDesk Linux desktop.\n", stderr);
        return 1;
    }
    unsetenv("MAGICDESK_WINDOW_SOCKET");
    unsetenv("MAGICDESK_WINDOW_TOKEN");
    // EVENT_WAIT: the Android user selects an app or closes the request.
    struct response reply;
    int result = 1;
    if (recv(window.socket, &reply, sizeof(reply), MSG_WAITALL) != sizeof(reply))
        fputs("No Android window was granted. Check the MagicDesk viewer.\n", stderr);
    else if (!*reply.title) result = 0; // Re-activated an existing window.
    else if (!reply.package[PACKAGE_BYTES-1] && package_name(reply.package)) {
        memcpy(window.title, reply.title, sizeof(window.title)-1);
        snprintf(window.app_id, sizeof(window.app_id), APP_PREFIX "%s", reply.package);
        uint32_t icon[MD_ICON_WORDS];
        if (!(req.flags & REQUEST_ICON) || window_icon(&window, icon)) result = md_run(&window);
    }
    close(window.socket);
    return result;
}
