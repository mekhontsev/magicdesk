#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "portal.h"
#include "notifications.h"
#include "tray.h"
#include "bus_agent.h"
#include "web_session.h"
#include "../magicdesk_child_fds.h"
#include "../magicdesk_deadline.h"
#include "../magicdesk_unix_connect.h"
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

static int connect_preferences(void) {
    const char *endpoint = getenv("MAGICDESK_APPEARANCE_SOCKET");
    const char *token = getenv("MAGICDESK_APPEARANCE_TOKEN");
    if (!endpoint || !token || strlen(token) != 64) return -1;
    struct sockaddr_un address = {0};
    socklen_t size = md_unix_address(&address, endpoint, 1);
    if (!size) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct timeval deadline = {.tv_sec = 5};
    /* EVENT_WAIT: authenticated settings subscription; expiry disables only the preference bridge. */
    if (fd < 0 || setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &deadline, sizeof(deadline))
            || setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &deadline, sizeof(deadline))
            || connect(fd, (struct sockaddr *)&address, size)) goto fail;
    size_t offset = 0;
    while (offset < 64) {
        ssize_t count = send(fd, token + offset, 64 - offset, MSG_NOSIGNAL);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) goto fail;
        offset += (size_t)count;
    }
    return fd;
fail:
    if (fd >= 0) close(fd);
    return -1;
}

#define OPEN_COMMAND "magicdesk-open"

static int send_all(int fd, const void *data, size_t size) {
    const unsigned char *bytes = data;
    while (size) {
        ssize_t count = send(fd, bytes, size, MSG_NOSIGNAL);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return -1;
        bytes += count;
        size -= (size_t)count;
    }
    return 0;
}

/*
 * Both directions use frames of a kind byte, a big-endian 16-bit length and a payload.
 * Helper to host: 1 address (UTF-8), 2 notification (md_notification_encode), 3 notification
 * closed by its application (u32 id), 4 tray item, 5 tray item removed (u32 id), 6 tray item
 * menu (see tray.c). Host to helper: 1 color scheme (u8), 2 invoked action (u32 id, UTF-8 key),
 * 3 notification closed in Android (u32 id, u8 reason), 4 tray action (u32 id, u8 action),
 * 5 tray menu shown (u32 id), 6 tray menu entry chosen (u32 id, i32 entry).
 */
#define HOST_FRAME_LIMIT 1024

static int send_frame(int fd, unsigned char kind, const void *payload, size_t length) {
    if (length > 0xffff) return -1;
    unsigned char header[3] = {kind, (unsigned char)(length >> 8), (unsigned char)length};
    return send_all(fd, header, sizeof(header)) || send_all(fd, payload, length) ? -1 : 0;
}

static int read_all(int fd, void *data, size_t size) {
    unsigned char *bytes = data;
    while (size) {
        ssize_t count = read(fd, bytes, size);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return -1;
        bytes += count;
        size -= (size_t)count;
    }
    return 0;
}

/* The payload buffer holds HOST_FRAME_LIMIT + 1 bytes; text payloads end with a NUL. */
static int read_frame(int fd, unsigned char *kind, unsigned char *payload, size_t *length) {
    unsigned char header[3];
    if (read_all(fd, header, sizeof(header))) return -1;
    *kind = header[0];
    *length = (size_t)header[1] << 8 | header[2];
    if (*length > HOST_FRAME_LIMIT || read_all(fd, payload, *length)) return -1;
    payload[*length] = 0;
    return 0;
}

static uint32_t read_u32(const unsigned char *bytes) {
    return (uint32_t)bytes[0] << 24 | (uint32_t)bytes[1] << 16 | (uint32_t)bytes[2] << 8 | bytes[3];
}

/* The host validates each address again before Android opens it. */
static int forward_uri(void *owner, const char *uri) {
    size_t length = strlen(uri);
    if (!length || length > MD_URI_LIMIT) return -1;
    return send_frame(*(int *)owner, 1, uri, length);
}

static int forward_notification(void *owner, const MdNotification *notification) {
    unsigned char payload[MD_NOTIFY_FRAME_BYTES];
    size_t length = md_notification_encode(notification, payload, sizeof(payload));
    return length ? send_frame(*(int *)owner, 2, payload, length) : -1;
}

static int forward_close(void *owner, uint32_t id) {
    unsigned char payload[4] = {id >> 24, id >> 16, id >> 8, id};
    return send_frame(*(int *)owner, 3, payload, sizeof(payload));
}

static int forward_tray(void *owner, unsigned char kind, const unsigned char *payload, size_t length) {
    return send_frame(*(int *)owner, kind, payload, length);
}

/* A malformed host frame ends the worker, like a closed endpoint. */
static int host_frame(MdSettings *settings, MdNotifications *notifications, MdTray *tray,
        unsigned char kind, const unsigned char *payload, size_t length) {
    if (kind == 1 && length == 1 && payload[0] <= 2) {
        md_settings_changed(settings, payload[0]);
        return 0;
    }
    if (kind == 2 && length > 4 && !memchr(payload + 4, 0, length - 4)) {
        md_notifications_action(notifications, read_u32(payload), (const char *)payload + 4);
        return 0;
    }
    if (kind == 3 && length == 5) {
        md_notifications_closed(notifications, read_u32(payload), payload[4]);
        return 0;
    }
    if (kind == 4 && length == 5 && payload[4] >= MD_TRAY_ACTIVATE && payload[4] <= MD_TRAY_SCROLL_DOWN) {
        md_tray_action(tray, read_u32(payload), payload[4]);
        return 0;
    }
    if (kind == 5 && length == 4) {
        md_tray_menu_shown(tray, read_u32(payload));
        return 0;
    }
    if (kind == 6 && length == 8) {
        md_tray_menu_event(tray, read_u32(payload), (int32_t)read_u32(payload + 4));
        return 0;
    }
    return -1;
}

static void serve(int ready) {
    int preferences = connect_preferences();
    unsigned char kind, payload[HOST_FRAME_LIMIT + 1], status = 0;
    size_t length;
    MdSettings settings = {0};
    MdNotifications notifications = {0};
    MdTray tray = {0};
    /* The host's first frame is the current color scheme. */
    if (preferences < 0 || read_frame(preferences, &kind, payload, &length)
            || kind != 1 || length != 1 || payload[0] > 2) goto done;
    int admitted = md_settings_open(&settings, payload[0], forward_uri, &preferences);
    if (admitted <= 0) goto done;
    /* Optional: a notification server already on this bus keeps its name. */
    md_notifications_open(&notifications, settings.bus, forward_notification, forward_close, &preferences);
    /* Optional too: a tray host already on this bus keeps its items. */
    md_tray_open(&tray, settings.bus, forward_tray, &preferences);
    int busfd;
    if (!dbus_connection_get_unix_fd(settings.bus, &busfd)) goto done;
    status = 1;
    if (write(ready, &status, 1) != 1) goto done;
    close(ready); ready = -1;
    for (;;) {
        if (settings.replaced || !dbus_connection_get_is_connected(settings.bus)) break;
        DBusDispatchStatus dispatch = dbus_connection_get_dispatch_status(settings.bus);
        struct pollfd fds[] = {
            {.fd = preferences, .events = POLLIN},
            {.fd = busfd, .events = POLLIN | (dbus_connection_has_messages_to_send(settings.bus) ? POLLOUT : 0)}
        };
        /* EVENT_WAIT: D-Bus traffic, a host frame or endpoint closure; no periodic wake-up. */
        int result = poll(fds, 2, dispatch == DBUS_DISPATCH_DATA_REMAINS ? 0 : -1);
        if (result < 0 && errno == EINTR) continue;
        if (result < 0 || (fds[0].revents & (POLLERR | POLLHUP | POLLNVAL))) break;
        /* EVENT_WAIT: the rest of a host frame; the endpoint's receive deadline ends the worker. */
        if ((fds[0].revents & POLLIN) && (read_frame(preferences, &kind, payload, &length)
                || host_frame(&settings, &notifications, &tray, kind, payload, length))) break;
        if (!dbus_connection_read_write(settings.bus, 0)) break;
        for (unsigned i = 0; i < 64 && dbus_connection_get_dispatch_status(settings.bus) == DBUS_DISPATCH_DATA_REMAINS; i++)
            if (dbus_connection_dispatch(settings.bus) == DBUS_DISPATCH_NEED_MEMORY) goto done;
    }
done:
    md_tray_close(&tray);
    md_settings_close(&settings);
    if (preferences >= 0) close(preferences);
    /* EOF declines admission only after the failed worker has released its resources. */
    if (ready >= 0) close(ready);
}

/* Delegates one address to the session's OpenURI provider; files stay in the Linux session. */
static int open_uri(const char *uri) {
    if (!md_uri_forwardable(uri)) {
        fprintf(stderr, "MagicDesk: only web and mail addresses open in Android\n");
        return 2;
    }
    DBusError error = DBUS_ERROR_INIT;
    DBusConnection *bus = dbus_bus_get_private(DBUS_BUS_SESSION, &error);
    DBusMessage *call = NULL, *reply = NULL;
    DBusMessageIter root, options;
    const char *parent = "";
    if (!bus) goto done;
    dbus_connection_set_exit_on_disconnect(bus, FALSE);
    call = dbus_message_new_method_call("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop",
            "org.freedesktop.portal.OpenURI", "OpenURI");
    if (!call || !dbus_message_append_args(call, DBUS_TYPE_STRING, &parent, DBUS_TYPE_STRING, &uri, DBUS_TYPE_INVALID))
        goto done;
    dbus_message_iter_init_append(call, &root);
    if (!dbus_message_iter_open_container(&root, DBUS_TYPE_ARRAY, "{sv}", &options)
            || !dbus_message_iter_close_container(&root, &options)) goto done;
    /* EVENT_WAIT: portal method reply; expiry reports failure to the calling application. */
    reply = dbus_connection_send_with_reply_and_block(bus, call, 10000, &error);
done:
    if (!reply) fprintf(stderr, "MagicDesk: cannot open the address: %s\n",
            dbus_error_is_set(&error) ? error.message : "session bus unavailable");
    dbus_error_free(&error);
    int status = reply ? 0 : 1;
    if (reply) dbus_message_unref(reply);
    if (call) dbus_message_unref(call);
    if (bus) { dbus_connection_close(bus); dbus_connection_unref(bus); }
    return status;
}

/* Session-private handlers for applications that resolve addresses through XDG data or $BROWSER. */
static char handlers[PATH_MAX];

static int write_file(const char *path, const char *text) {
    int fd = open(path, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return -1;
    size_t length = strlen(text), offset = 0;
    while (offset < length) {
        ssize_t count = write(fd, text + offset, length - offset);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) { close(fd); return -1; }
        offset += (size_t)count;
    }
    return close(fd);
}

static void remove_handlers(void) {
    if (!*handlers) return;
    char path[PATH_MAX + 64];
    snprintf(path, sizeof(path), "%s/applications/" OPEN_COMMAND ".desktop", handlers); unlink(path);
    snprintf(path, sizeof(path), "%s/applications/mimeinfo.cache", handlers); unlink(path);
    snprintf(path, sizeof(path), "%s/applications", handlers); rmdir(path);
    snprintf(path, sizeof(path), "%s/" OPEN_COMMAND, handlers); unlink(path);
    rmdir(handlers);
    *handlers = 0;
}

/* Desktop Exec values need no quoting for these characters. */
static int plain_path(const char *path) {
    if (path[0] != '/') return 0;
    for (const char *c = path; *c; c++)
        if (!((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z') || (*c >= '0' && *c <= '9') || strchr("/._-", *c)))
            return 0;
    return 1;
}

static void prepare_handlers(const char *helper) {
    const char *runtime = getenv("XDG_RUNTIME_DIR");
    struct stat status;
    /* Only a private runtime directory owned by this user can hold executable handlers. */
    if (!runtime || !plain_path(runtime) || strlen(runtime) > 512 || helper[0] != '/'
            || stat(runtime, &status) || !S_ISDIR(status.st_mode) || status.st_uid != getuid()
            || (status.st_mode & 077)) return;
    snprintf(handlers, sizeof(handlers), "%s/magicdesk-open.XXXXXX", runtime);
    if (!mkdtemp(handlers)) { *handlers = 0; return; }
    char command[PATH_MAX + 64], path[PATH_MAX + 64], entry[PATH_MAX + 512];
    snprintf(command, sizeof(command), "%s/" OPEN_COMMAND, handlers);
    snprintf(path, sizeof(path), "%s/applications", handlers);
    snprintf(entry, sizeof(entry), "[Desktop Entry]\nType=Application\nName=Android\n"
            "Comment=Open web and mail addresses in Android\nNoDisplay=true\nExec=%s %%u\n"
            "MimeType=x-scheme-handler/http;x-scheme-handler/https;x-scheme-handler/mailto;\n", command);
    if (mkdir(path, 0700) || symlink(helper, command)) { remove_handlers(); return; }
    snprintf(path, sizeof(path), "%s/applications/" OPEN_COMMAND ".desktop", handlers);
    if (write_file(path, entry)) { remove_handlers(); return; }
    snprintf(path, sizeof(path), "%s/applications/mimeinfo.cache", handlers);
    if (write_file(path, "[MIME Cache]\nx-scheme-handler/http=" OPEN_COMMAND ".desktop;\n"
            "x-scheme-handler/https=" OPEN_COMMAND ".desktop;\nx-scheme-handler/mailto=" OPEN_COMMAND ".desktop;\n"))
        remove_handlers();
}

static void publish_handlers(void) {
    if (!*handlers) return;
    const char *data = getenv("XDG_DATA_DIRS");
    char value[16384];
    /* Appended: handlers and defaults installed in the Linux environment keep precedence. */
    int length = snprintf(value, sizeof(value), "%s:%s", data && *data ? data : "/usr/local/share:/usr/share", handlers);
    if (length <= 0 || (size_t)length >= sizeof(value)) return;
    setenv("XDG_DATA_DIRS", value, 1);
    if (getenv("BROWSER")) return;
    snprintf(value, sizeof(value), "%s/" OPEN_COMMAND, handlers);
    setenv("BROWSER", value, 1);
}

static void launch(char **command) {
    unsetenv("MAGICDESK_APPEARANCE_SOCKET");
    unsetenv("MAGICDESK_APPEARANCE_TOKEN");
    unsetenv("MAGICDESK_APPEARANCE_HELPER");
    unsetenv("MAGICDESK_COLOR_SCHEME");
    unsetenv("MAGICDESK_APPEARANCE_BUS_STARTED");
    execvp(command[0], command);
    perror("Linux application");
    exit(127);
}

int main(int argc, char **argv) {
    const char *invoked = strrchr(argv[0], '/');
    if (!strcmp(invoked ? invoked + 1 : argv[0], OPEN_COMMAND)) {
        if (argc == 2) return open_uri(argv[1]);
        fprintf(stderr, "Usage: " OPEN_COMMAND " URI\n");
        return 2;
    }
    if (argc == 3 && !strcmp(argv[1], "--open-uri")) return open_uri(argv[2]);
    if (argc>=3 && !strcmp(argv[1],"--connected-login")) {
        if (getenv("MAGICDESK_WEB_ENDPOINT") && md_web_session_start()) { perror("Temporary web proxy"); return 1; }
        if (getenv("MAGICDESK_AUTOMATION_SOCKET") && md_bus_session_start(argv[0])) {
            perror("Linux automation (requires dbus-run-session)"); return 1;
        }
        execvp(argv[2],argv+2); perror("Linux login shell"); return 127;
    }
    if (argc == 3 && !strcmp(argv[1], "--session-agent")) {
        char *end; errno = 0;
        long fd = strtol(argv[2], &end, 10);
        if (errno || !*argv[2] || *end || fd < 3 || fd > 0x7fffffff) return 2;
        return md_bus_session_serve((int)fd);
    }
    if (argc >= 3 && !strcmp(argv[1], "--session")) {
        if (md_bus_session_start(argv[0])) {
            perror("Linux session bus unavailable"); return 1;
        }
        execvp(argv[2], argv + 2);
        perror("Linux session application"); return 127;
    }
    if (argc >= 3 && !strcmp(argv[1], "--automation")) {
        if (md_bus_agent_start()) perror("Linux automation unavailable");
        execvp(argv[2], argv + 2);
        perror("Linux automation application"); return 127;
    }
    if (argc < 3 || strcmp(argv[1], "--")) {
        fprintf(stderr, "Usage: magicdesk-linux-settings -- PROGRAM ARG...\n"
                "       magicdesk-linux-settings --open-uri URI\n");
        return 2;
    }
    const char *preferences = getenv("MAGICDESK_APPEARANCE_SOCKET");
    /* A guest session forwards an empty endpoint when its server has no preferences. */
    if (!preferences || !*preferences) launch(argv + 2);
    if (!getenv("DBUS_SESSION_BUS_ADDRESS")) {
        if (!getenv("MAGICDESK_APPEARANCE_BUS_STARTED")) {
            char **bus = calloc((size_t)argc + 3, sizeof(*bus));
            if (bus) {
                bus[0] = "dbus-run-session"; bus[1] = "--";
                for (int i = 0; i < argc; i++) bus[i + 2] = argv[i];
                setenv("MAGICDESK_APPEARANCE_BUS_STARTED", "1", 1);
                execvp(bus[0], bus);
                free(bus);
            }
        }
        fprintf(stderr, "MagicDesk appearance: no session bus; launching without Settings portal\n");
        launch(argv + 2);
    }
    int ready[2];
    if (pipe2(ready, O_CLOEXEC)) launch(argv + 2);
    prepare_handlers(argv[0]);
    pid_t worker = fork();
    if (!worker) {
        close(ready[0]);
        ready[1] = md_child_detach(ready[1]);
        if (ready[1] < 0) _exit(1);
        serve(ready[1]);
        remove_handlers();
        _exit(0);
    }
    close(ready[1]);
    if (worker < 0) { close(ready[0]); remove_handlers(); launch(argv + 2); }
    struct pollfd event = {.fd = ready[0], .events = POLLIN};
    /* EVENT_WAIT: provider registered or declined; expiry cancels the helper, not the application. */
    unsigned char active = 0;
    int result = md_poll_until(&event, md_deadline_after(5000));
    if (result > 0) {
        do { result = (int)read(ready[0], &active, 1); } while (result < 0 && errno == EINTR);
    } else {
        /* No admission reply: even a worker inheriting ignored/blocked TERM must exit. */
        kill(worker, SIGKILL);
    }
    if (result != 1 || active != 1) {
        while (waitpid(worker, NULL, 0) < 0 && errno == EINTR) { }
        remove_handlers();
    }
    close(ready[0]);
    publish_handlers();
    launch(argv + 2);
    return 127;
}
