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
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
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

/* Frames are a kind byte, a big-endian u16 length and a bounded payload. */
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


/* The host validates the address again and answers with the request's dispatch result. */
static int forward_uri(void *owner, uint32_t request, const char *uri) {
    unsigned char payload[4 + MD_URI_LIMIT] = {request >> 24, request >> 16, request >> 8, request};
    size_t length = strlen(uri);
    if (!length || length > MD_URI_LIMIT) return -1;
    memcpy(payload + 4, uri, length);
    return send_frame(*(int *)owner, 5, payload, 4 + length);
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
    /* An OpenURI result: 1 when Android dispatched the address, 0 when it did not. */
    if (kind == 4 && length == 5 && read_u32(payload) && payload[4] <= 1) {
        md_settings_uri_opened(settings, read_u32(payload), payload[4]);
        return 0;
    }
    if (kind == 5 && length == 5 && payload[4] >= MD_TRAY_ACTIVATE && payload[4] <= MD_TRAY_SCROLL_DOWN)
        md_tray_action(tray, read_u32(payload), payload[4]);
    else if (kind == 6 && length == 4) md_tray_menu_shown(tray, read_u32(payload));
    else if (kind == 7 && length == 8) md_tray_menu_event(tray, read_u32(payload), (int32_t)read_u32(payload + 4));
    else return -1;
    return 0;
}

struct services { MdSettings *settings; MdBusService *notifications; MdTray *tray; int endpoint; };

static DBusHandlerResult name_lost(DBusConnection *bus, DBusMessage *signal, void *data) {
    (void)bus;
    if (!dbus_message_has_sender(signal, DBUS_SERVICE_DBUS)
            || !dbus_message_is_signal(signal, DBUS_INTERFACE_DBUS, "NameLost"))
        return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    const char *name;
    struct services *owned = data;
    if (dbus_message_get_args(signal, NULL, DBUS_TYPE_STRING, &name, DBUS_TYPE_INVALID)) {
        if (owned->settings->service.bus && !strcmp(name, owned->settings->service.name))
            md_settings_close(owned->settings);
        if (owned->tray->service.bus && !strcmp(name, owned->tray->service.name))
            md_tray_close(owned->tray);
        if (owned->notifications->bus && !strcmp(name, owned->notifications->name)) {
            md_service_drop(owned->notifications);
            if (send_frame(owned->endpoint, 4, "", 0)) shutdown(owned->endpoint, SHUT_RDWR);
        }
    }
    return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
}

static void serve(int ready) {
    int preferences = connect_preferences();
    unsigned char kind, payload[HOST_FRAME_LIMIT + 1], status = 0;
    size_t length;
    MdSettings settings = {0};
    MdTray tray = {0};
    MdNotifications notifications = {0};
    DBusConnection *bus = NULL;
    /* The host's first frame is the current color scheme. */
    if (preferences < 0 || read_frame(preferences, &kind, payload, &length)
            || kind != 1 || length != 1 || payload[0] > 2) goto done;
    bus = dbus_bus_get_private(DBUS_BUS_SESSION, NULL);
    if (!bus) goto done;
    dbus_connection_set_exit_on_disconnect(bus, FALSE);
    /* Image hints arrive inline, even though only bounded text/actions are forwarded. */
    dbus_connection_set_max_message_size(bus, 8 << 20);
    dbus_connection_set_max_received_size(bus, 16 << 20);
    struct services owned = {&settings, &notifications.service, &tray, preferences};
    if (!dbus_connection_add_filter(bus, name_lost, &owned, NULL)) goto done;
    md_settings_open(&settings, bus, payload[0], forward_uri, &preferences);
    md_notifications_open(&notifications, bus, forward_notification, forward_close, &preferences);
    md_tray_open(&tray, bus, forward_tray, &preferences);
    if (!settings.service.bus && !notifications.service.bus && !tray.service.bus) goto done;
    int busfd;
    if (!dbus_connection_get_unix_fd(bus, &busfd)) goto done;
    status = 1;
    if (write(ready, &status, 1) != 1) goto done;
    close(ready); ready = -1;
    for (;;) {
        if ((!settings.service.bus && !notifications.service.bus && !tray.service.bus) || !dbus_connection_get_is_connected(bus)) break;
        DBusDispatchStatus dispatch = dbus_connection_get_dispatch_status(bus);
        struct pollfd fds[] = {
            {.fd = preferences, .events = POLLIN},
            {.fd = busfd, .events = POLLIN | (dbus_connection_has_messages_to_send(bus) ? POLLOUT : 0)}
        };
        /* EVENT_WAIT: D-Bus traffic, a host frame or endpoint closure; no periodic wake-up. */
        int result = poll(fds, 2, dispatch == DBUS_DISPATCH_DATA_REMAINS ? 0 : -1);
        if (result < 0 && errno == EINTR) continue;
        if (result < 0 || (fds[0].revents & (POLLERR | POLLHUP | POLLNVAL))) break;
        /* EVENT_WAIT: the rest of a host frame; the endpoint's receive deadline ends the worker. */
        if ((fds[0].revents & POLLIN) && (read_frame(preferences, &kind, payload, &length)
                || host_frame(&settings, &notifications, &tray, kind, payload, length))) break;
        if (!dbus_connection_read_write(bus, 0)) break;
        for (unsigned i = 0; i < 64 && dbus_connection_get_dispatch_status(bus) == DBUS_DISPATCH_DATA_REMAINS; i++)
            if (dbus_connection_dispatch(bus) == DBUS_DISPATCH_NEED_MEMORY) goto done;
    }
done:
    if (bus) {
        md_tray_close(&tray);
        md_service_drop(&notifications.service);
        md_settings_close(&settings);
        /* EVENT_WAIT: final OpenURI responses reach the bus; expiry abandons them with the connection. */
        int64_t deadline = md_deadline_after(1000);
        while (dbus_connection_get_is_connected(bus) && dbus_connection_has_messages_to_send(bus)) {
            int left = md_deadline_remaining(deadline);
            if (left <= 0 || !dbus_connection_read_write(bus, left)) break;
        }
        dbus_connection_close(bus);
        dbus_connection_unref(bus);
    }
    if (preferences >= 0) close(preferences);
    /* EOF declines admission only after the failed worker has released its resources. */
    if (ready >= 0) close(ready);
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
        fprintf(stderr, "Usage: magicdesk-linux-settings -- PROGRAM ARG...\n");
        return 2;
    }
    const char *endpoint = getenv("MAGICDESK_APPEARANCE_SOCKET");
    if (!endpoint || !*endpoint) launch(argv + 2);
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
    pid_t worker = fork();
    if (!worker) {
        close(ready[0]);
        ready[1] = md_child_detach(ready[1]);
        if (ready[1] < 0) _exit(1);
        serve(ready[1]);
        _exit(0);
    }
    close(ready[1]);
    if (worker < 0) { close(ready[0]); launch(argv + 2); }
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
    }
    close(ready[0]);
    launch(argv + 2);
    return 127;
}
