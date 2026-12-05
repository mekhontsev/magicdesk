#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "bus_agent.h"
#include "bus_wire.h"
#include "../magicdesk_unix_connect.h"
#include <arpa/inet.h>
#include <errno.h>
#include "../magicdesk_child_fds.h"
#include "../magicdesk_parent_socket.h"
#include "../magicdesk_exec_status.h"
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <sys/signalfd.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

typedef struct { int socket, failed; unsigned matches[3]; DBusConnection *bus[3]; MdBusFds fds; } Agent;
static int transfer(int fd, void *buffer, size_t length, int writing) {
    unsigned char *p = buffer;
    while (length) {
        ssize_t n = writing ? send(fd, p, length, MSG_NOSIGNAL) : recv(fd, p, length, 0);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        p += n; length -= (size_t)n;
    }
    return 0;
}
static int send_frame(Agent *a, MdBusWire *w) {
    if (w->failed) return -1;
    uint32_t header = htonl((uint32_t)w->size);
    return transfer(a->socket, &header, sizeof(header), 1) || transfer(a->socket, w->data, w->size, 1) ? -1 : 0;
}
static void response_header(MdBusWire *w, uint32_t id, uint32_t kind, unsigned bus, DBusMessage *message,
        const char *error, const char *detail) {
    md_bus_write_u32(w, id); md_bus_write_u32(w, kind); md_bus_write_u32(w, bus);
    md_bus_write_text(w, message ? dbus_message_get_sender(message) : NULL);
    md_bus_write_text(w, message ? dbus_message_get_path(message) : NULL);
    md_bus_write_text(w, message ? dbus_message_get_interface(message) : NULL);
    md_bus_write_text(w, message ? dbus_message_get_member(message) : NULL);
    md_bus_write_text(w, error); md_bus_write_text(w, detail);
}
static int response(Agent *a, uint32_t id, uint32_t kind, unsigned bus, DBusMessage *message,
        const char *error, const char *detail) {
    MdBusWire w = {0}; uint64_t before = a->fds.next;
    response_header(&w, id, kind, bus, message, error, detail);
    int result = 0;
    if (message) result = md_bus_values_write(&w, message, &a->fds);
    else md_bus_write_u32(&w, 0);
    if (result || w.failed) {
        for (unsigned i = 0; i < MD_BUS_FD_LIMIT; ++i) if (a->fds.fd[i] >= 0 && a->fds.serial[i] > before) {
            close(a->fds.fd[i]); a->fds.fd[i] = -1;
        }
        md_bus_wire_clear(&w);
        if (!id) return -1; // Unsolicited events and the handshake have no request to answer.
        response_header(&w, id, 1, bus, NULL, "LIMIT_EXCEEDED", "D-Bus result exceeds transport limits");
        md_bus_write_u32(&w, 0);
    }
    result = send_frame(a, &w); md_bus_wire_clear(&w); return result;
}
static DBusHandlerResult signal_filter(DBusConnection *connection, DBusMessage *message, void *data) {
    Agent *a = data;
    if (dbus_message_get_type(message) != DBUS_MESSAGE_TYPE_SIGNAL) return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    unsigned bus = 0; while (bus < 3 && a->bus[bus] != connection) ++bus;
    if (bus < 3 && response(a, 0, 2, bus, message, NULL, NULL)) a->failed = 1;
    return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
}
static int remaining_timeout(int64_t deadline, DBusError *error) {
    int remaining = md_deadline_remaining(deadline);
    if (remaining > 0) return remaining;
    if (!remaining) dbus_set_error_const(error, DBUS_ERROR_TIMEOUT, "D-Bus request deadline exceeded");
    else dbus_set_error_const(error, DBUS_ERROR_FAILED, "Could not read monotonic clock");
    return 0;
}
static DBusConnection *connect_bus(Agent *a, unsigned bus, DBusError *error, int64_t deadline) {
    if (a->bus[bus]) return a->bus[bus];
    DBusConnection *connection = NULL;
    if (bus < 2) connection = dbus_bus_get_private(bus == 0 ? DBUS_BUS_SESSION : DBUS_BUS_SYSTEM, error);
    else {
        DBusConnection *session = connect_bus(a, 0, error, deadline); if (!session) return NULL;
        int timeout = remaining_timeout(deadline, error); if (!timeout) return NULL;
        DBusMessage *request = dbus_message_new_method_call("org.a11y.Bus", "/org/a11y/bus", "org.a11y.Bus", "GetAddress");
        if (!request) { dbus_set_error_const(error, DBUS_ERROR_NO_MEMORY, "Cannot allocate accessibility request"); return NULL; }
        DBusMessage *reply = dbus_connection_send_with_reply_and_block(session, request, timeout, error);
        dbus_message_unref(request); if (!reply) return NULL;
        const char *address = NULL;
        if (dbus_message_get_args(reply, error, DBUS_TYPE_STRING, &address, DBUS_TYPE_INVALID)) {
            connection = dbus_connection_open_private(address, error);
            if (connection && !dbus_bus_register(connection, error)) {
                dbus_connection_close(connection); dbus_connection_unref(connection); connection = NULL;
            }
        }
        dbus_message_unref(reply);
    }
    if (connection) {
        dbus_connection_set_exit_on_disconnect(connection, FALSE);
        dbus_connection_set_max_received_size(connection, MD_BUS_FRAME_LIMIT * 2);
        if (!dbus_connection_add_filter(connection, signal_filter, a, NULL)) {
            dbus_connection_close(connection); dbus_connection_unref(connection);
            dbus_set_error_const(error, DBUS_ERROR_NO_MEMORY, "Cannot observe D-Bus connection"); return NULL;
        }
        a->bus[bus] = connection;
    }
    return connection;
}
static int launch(Agent *a, MdBusWire *w, uint32_t id, int64_t deadline) {
    char *argv[257] = {0}, *env[33] = {0}; int result = -1;
    uint32_t argc = md_bus_read_u32(w), envc = 0;
    if (!argc || argc > 256) goto invalid;
    for (unsigned i = 0; i < argc; ++i) if (!(argv[i] = md_bus_read_text(w))) goto invalid;
    envc = md_bus_read_u32(w); if (envc > 32) goto invalid;
    for (unsigned i = 0; i < envc; ++i) {
        env[i] = md_bus_read_text(w);
        if (!env[i] || !strchr(env[i], '=') || env[i][0] == '=') goto invalid;
    }
    if (w->failed || w->at != w->size || !*argv[0]) goto invalid;
    int pipefd[2]; if (md_exec_pipe(pipefd)) goto unavailable;
    pid_t pid = fork();
    if (!pid) {
        close(pipefd[0]);
        struct sigaction action = {.sa_handler = SIG_DFL}; sigemptyset(&action.sa_mask);
        sigaction(SIGTERM, &action, NULL); sigaction(SIGCHLD, &action, NULL);
        sigset_t children; sigemptyset(&children); sigaddset(&children, SIGCHLD);
        if (sigprocmask(SIG_UNBLOCK, &children, NULL)) {
            md_exec_report_error(pipefd[1], errno); _exit(127);
        }
        if (md_child_close_fds(pipefd[1])) {
            md_exec_report_error(pipefd[1], errno); _exit(127);
        }
        unsetenv("MAGICDESK_AUTOMATION_TOKEN"); unsetenv("MAGICDESK_AUTOMATION_SOCKET"); unsetenv("MAGICDESK_AUTOMATION_HELPER");
        for (unsigned i = 0; i < envc; ++i) {
            char *equal = strchr(env[i], '='); *equal = 0;
            if (setenv(env[i], equal + 1, 1)) {
                md_exec_report_error(pipefd[1], errno); _exit(127);
            }
        }
        execvp(argv[0], argv);
        md_exec_report_error(pipefd[1], errno); _exit(127);
    }
    if (pid < 0) {
        int saved = errno; close(pipefd[0]); close(pipefd[1]); errno = saved; goto unavailable;
    }
    close(pipefd[1]);
    // EVENT_WAIT: exec closes the error pipe; deadline cancels only this newly created command.
    int status = md_exec_status(pipefd[0], deadline), error = errno;
    close(pipefd[0]);
    if (status != 0) {
        if (status < 0) kill(pid, SIGKILL);
        result = response(a, id, 1, 0, NULL, "LAUNCH_FAILED", strerror(error));
    } else {
        DBusMessage *message = dbus_message_new_signal("/org/magicdesk/automation", "org.magicdesk.Automation", "Launched");
        dbus_uint32_t value = (dbus_uint32_t)pid;
        if (!message || !dbus_message_append_args(message, DBUS_TYPE_UINT32, &value, DBUS_TYPE_INVALID)) {
            if (message) dbus_message_unref(message);
            goto done; // exec succeeded; never report a second, contradictory launch outcome.
        }
        result = response(a, id, 0, 0, message, NULL, NULL);
        dbus_message_unref(message);
    }
    goto done;
invalid:
    result = response(a, id, 1, 0, NULL, "INVALID_ARGUMENT", "Invalid Linux launch");
    goto done;
unavailable:
    result = response(a, id, 1, 0, NULL, "LAUNCH_FAILED", strerror(errno));
done:
    for (unsigned i = 0; argv[i]; ++i) free(argv[i]);
    for (unsigned i = 0; env[i]; ++i) free(env[i]);
    return result;
}
static int request(Agent *a, MdBusWire *w) {
    uint32_t id = md_bus_read_u32(w), op = md_bus_read_u32(w), bus = md_bus_read_u32(w), timeout = md_bus_read_u32(w);
    if (w->failed || !id || bus >= 3 || timeout < 1 || timeout > 10000) return -1;
    int64_t deadline = md_deadline_after(op == 6 && timeout > 5000 ? 5000 : (int)timeout);
    if (deadline < 0) return response(a, id, 1, bus, NULL, "CLOCK_FAILED", strerror(errno));
    if (op == 6) return launch(a, w, id, deadline);
    DBusError error = DBUS_ERROR_INIT;
    DBusMessage *message = NULL, *reply = NULL;
    char *destination = NULL, *path = NULL, *interface = NULL, *member = NULL, *text = NULL;
    int result = 0;
    if (op == 1) {
        destination = md_bus_read_text(w); path = md_bus_read_text(w);
        interface = md_bus_read_text(w); member = md_bus_read_text(w);
        if (!destination || !path || !interface || !member || !dbus_validate_bus_name(destination, NULL)
                || !dbus_validate_path(path, NULL) || !dbus_validate_interface(interface, NULL)
                || !dbus_validate_member(member, NULL)) goto invalid;
        message = dbus_message_new_method_call(destination, path, interface, member);
        if (!message || md_bus_values_read(w, message, &a->fds)) goto invalid;
    } else if (op == 2 || op == 3 || op == 5) {
        text = md_bus_read_text(w); if (!text || strlen(text) > 4096) goto invalid;
        if (op == 2 && a->matches[bus] >= 64) goto invalid;
    } else if (op != 4) goto invalid;
    if (w->failed || w->at != w->size) goto invalid;
    if (op == 5) {
        if (md_bus_fd_release(&a->fds, text)) goto invalid;
    } else if (op == 4) {
        if (a->bus[bus]) { dbus_connection_close(a->bus[bus]); dbus_connection_unref(a->bus[bus]); a->bus[bus] = NULL; a->matches[bus] = 0; }
    } else {
        DBusConnection *connection = connect_bus(a, bus, &error, deadline);
        int remaining = connection ? remaining_timeout(deadline, &error) : 0;
        if (remaining) {
            if (op == 1) reply = dbus_connection_send_with_reply_and_block(connection, message, remaining, &error);
            else {
                message = dbus_message_new_method_call(DBUS_SERVICE_DBUS, DBUS_PATH_DBUS, DBUS_INTERFACE_DBUS,
                        op == 2 ? "AddMatch" : "RemoveMatch");
                if (!message || !dbus_message_append_args(message, DBUS_TYPE_STRING, &text, DBUS_TYPE_INVALID)) goto invalid;
                reply = dbus_connection_send_with_reply_and_block(connection, message, remaining, &error);
                if (reply) { if (op == 2) ++a->matches[bus]; else if (a->matches[bus]) --a->matches[bus]; }
            }
        }
    }
    result = response(a, id, dbus_error_is_set(&error) ? 1 : 0, bus, reply, error.name, error.message);
    goto done;
invalid:
    result = response(a, id, 1, bus, NULL, "INVALID_ARGUMENT", "Invalid typed D-Bus request");
done:
    free(destination); free(path); free(interface); free(member); free(text);
    if (message) dbus_message_unref(message);
    if (reply) dbus_message_unref(reply);
    dbus_error_free(&error); return result;
}
static int hello(Agent *a, const char *private_bus) {
    DBusMessage *message = dbus_message_new_signal("/org/magicdesk/automation", "org.magicdesk.Automation", "Ready");
    if (!message) return -1;
    dbus_uint32_t uid = getuid(), pid = getpid();
    char directory[PATH_MAX], pipe_helper[PATH_MAX];
    const char *cwd = getcwd(directory, sizeof(directory));
    const char *shell = getenv("SHELL"), *helper = getenv("MAGICDESK_AUTOMATION_HELPER");
    const char *display = getenv("DISPLAY"), *wayland = getenv("WAYLAND_DISPLAY");
    if (!cwd) cwd = "/";
    if (!shell || *shell != '/' || access(shell, X_OK)) shell = "/bin/sh";
    const char *slash = helper ? strrchr(helper, '/') : NULL;
    int count = slash ? snprintf(pipe_helper, sizeof(pipe_helper), "%.*s/libmagicdesk_pty_bridge.so", (int)(slash - helper), helper) : -1;
    const char *pipe = count > 0 && (size_t)count < sizeof(pipe_helper) ? pipe_helper : "";
    if (!display) display = "";
    if (!wayland) wayland = "";
    int result = -1;
    if (dbus_message_append_args(message, DBUS_TYPE_UINT32, &uid, DBUS_TYPE_UINT32, &pid,
            DBUS_TYPE_STRING, &cwd, DBUS_TYPE_STRING, &shell, DBUS_TYPE_STRING, &pipe,
            DBUS_TYPE_STRING, &display, DBUS_TYPE_STRING, &wayland,
            DBUS_TYPE_STRING, &private_bus, DBUS_TYPE_INVALID))
        result = response(a, 0, 3, 0, message, NULL, NULL);
    dbus_message_unref(message); return result;
}
static int serve(int socket, const char *private_bus) {
    Agent a = {.socket = socket}; md_bus_fds_init(&a.fds);
    struct timeval timeout = {.tv_sec = 5};
    if (setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout))
            || setsockopt(socket, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout))) return 1;
    /* Never auto-reap a PID during its exec handshake. Only the idle event loop
     * reaps; children of synchronous library calls stay waitable for their owner. */
    struct sigaction action = {.sa_handler = SIG_DFL, .sa_flags = SA_NOCLDSTOP};
    sigemptyset(&action.sa_mask);
    sigset_t children; sigemptyset(&children); sigaddset(&children, SIGCHLD);
    if (sigaction(SIGCHLD, &action, NULL) || sigprocmask(SIG_BLOCK, &children, NULL)) return 1;
    int exits = signalfd(-1, &children, SFD_NONBLOCK | SFD_CLOEXEC);
    if (exits < 0) return 1;
    if (hello(&a, private_bus)) { close(exits); return 1; }
    while (!a.failed) {
        struct pollfd items[5] = {{.fd = socket, .events = POLLIN}, [4] = {.fd = exits, .events = POLLIN}};
        int queued = 0;
        for (unsigned i = 0; i < 3; ++i) {
            items[i + 1].fd = -1;
            if (!a.bus[i]) continue;
            if (!dbus_connection_get_is_connected(a.bus[i]) || !dbus_connection_get_unix_fd(a.bus[i], &items[i + 1].fd)) { a.failed = 1; break; }
            items[i + 1].events = POLLIN | (dbus_connection_has_messages_to_send(a.bus[i]) ? POLLOUT : 0);
            queued |= dbus_connection_get_dispatch_status(a.bus[i]) == DBUS_DISPATCH_DATA_REMAINS;
        }
        if (a.failed) break;
        // EVENT_WAIT: command, bus traffic or child exit; no idle polling.
        int n = poll(items, 5, queued ? 0 : -1);
        if (n < 0 && errno == EINTR) continue;
        if (n < 0 || items[0].revents & (POLLHUP | POLLERR | POLLNVAL)) break;
        if (items[4].revents & POLLIN) {
            struct signalfd_siginfo notice;
            if (read(exits, &notice, sizeof(notice)) < 0 && errno != EINTR && errno != EAGAIN) break;
            pid_t child;
            do { child = waitpid(-1, NULL, WNOHANG); } while (child > 0 || (child < 0 && errno == EINTR));
        }
        if (items[0].revents & POLLIN) {
            unsigned char header[4]; MdBusWire h = {.data = header, .size = sizeof(header)};
            if (transfer(socket, header, sizeof(header), 0)) break;
            uint32_t size = md_bus_read_u32(&h);
            if (size < 16 || size > MD_BUS_FRAME_LIMIT) break;
            MdBusWire w = {.data = malloc(size), .size = size, .capacity = size};
            if (!w.data) break;
            int failed = transfer(socket, w.data, size, 0) || request(&a, &w);
            md_bus_wire_clear(&w); if (failed) break;
        }
        for (unsigned i = 0; i < 3 && !a.failed; ++i) if (a.bus[i]) {
            if (!dbus_connection_read_write(a.bus[i], 0)) { a.failed = 1; break; }
            for (unsigned batch = 0; batch < 64 && dbus_connection_get_dispatch_status(a.bus[i]) == DBUS_DISPATCH_DATA_REMAINS; ++batch)
                if (dbus_connection_dispatch(a.bus[i]) == DBUS_DISPATCH_NEED_MEMORY) { a.failed = 1; break; }
        }
    }
    for (unsigned i = 0; i < 3; ++i) if (a.bus[i]) { dbus_connection_close(a.bus[i]); dbus_connection_unref(a.bus[i]); }
    close(exits); md_bus_fds_clear(&a.fds); return 0;
}
static int connect_owner(void) {
    const char *endpoint = getenv("MAGICDESK_AUTOMATION_SOCKET"), *token = getenv("MAGICDESK_AUTOMATION_TOKEN");
    if (!endpoint || !token || strlen(token) != 64 || strlen(endpoint) > 106 || !*endpoint) { errno = EINVAL; return -1; }
    int socket_fd = md_unix_connect(endpoint, MD_UNIX_WAIT);
    if (socket_fd < 0) return -1;
    struct timeval timeout = {.tv_sec = 5};
    unsigned char accepted;
    if (setsockopt(socket_fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout))
            || setsockopt(socket_fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout))
            || transfer(socket_fd, (void *)token, 64, 1) || transfer(socket_fd, &accepted, 1, 0) || accepted) {
        close(socket_fd); return -1;
    }
    return socket_fd;
}
static void clear_admission(void) {
    unsetenv("MAGICDESK_AUTOMATION_SOCKET"); unsetenv("MAGICDESK_AUTOMATION_TOKEN");
    unsetenv("MAGICDESK_AUTOMATION_HELPER");
    unsetenv("MAGICDESK_SESSION_BUS_ADDRESS");
}
int md_bus_agent_start(void) {
    if (!getenv("MAGICDESK_AUTOMATION_SOCKET") && !getenv("MAGICDESK_AUTOMATION_TOKEN")) return 0;
    int socket_fd = connect_owner();
    if (socket_fd < 0) return -1;
    pid_t parent = getpid(), worker = fork();
    if (worker < 0) { close(socket_fd); return -1; }
    if (!worker) {
        socket_fd = md_child_detach(socket_fd);
        if (socket_fd < 0) _exit(1);
        if (md_parent_socket_watch(socket_fd, parent)) _exit(1);
        _exit(serve(socket_fd, ""));
    }
    close(socket_fd);
    clear_admission();
    return 0;
}

int md_bus_session_serve(int ready) {
    const char *address = getenv("DBUS_SESSION_BUS_ADDRESS");
    int socket_fd = -1, result = 1;
    if (ready < 3 || fcntl(ready, F_SETFD, FD_CLOEXEC) < 0 || !address || !*address
            || strlen(address) >= 4095 || strchr(address, '\n')) goto done;
    socket_fd = connect_owner();
    if (socket_fd < 0) goto done;
    size_t length = strlen(address);
    /* The readiness record fits within PIPE_BUF and is sent only after authenticated admission. */
    char record[4096]; memcpy(record, address, length); record[length++] = '\n';
    ssize_t written;
    do { written = write(ready, record, length); } while (written < 0 && errno == EINTR);
    if (written != (ssize_t)length) goto done;
    close(ready); ready = -1;
    /* Session ownership, not launcher parent death, terminates this agent and dbus-run-session. */
    result = serve(socket_fd, address);
done:
    if (ready >= 3) close(ready);
    if (socket_fd >= 0) close(socket_fd);
    return result;
}

static int session_address(const char *address) {
    if (setenv("DBUS_SESSION_BUS_ADDRESS", address, 1)) return -1;
    /* Match dbus-run-session: activation metadata must not identify an inherited bus. */
    unsetenv("DBUS_SESSION_BUS_PID"); unsetenv("DBUS_SESSION_BUS_WINDOWID");
    unsetenv("DBUS_STARTER_ADDRESS"); unsetenv("DBUS_STARTER_BUS_TYPE");
    return 0;
}

int md_bus_session_start(const char *helper) {
    const char *shared = getenv("MAGICDESK_SESSION_BUS_ADDRESS");
    if (shared && *shared) {
        int result = session_address(shared);
        clear_admission();
        return result;
    }
    int ready[2];
    if (pipe2(ready, O_CLOEXEC)) return -1;
    struct sigaction child_action = {.sa_handler = SIG_DFL}, previous_child_action;
    sigemptyset(&child_action.sa_mask);
    /* Keep the child waitable until startup commits, even if the caller ignores SIGCHLD. */
    if (sigaction(SIGCHLD, &child_action, &previous_child_action)) {
        int error = errno; close(ready[0]); close(ready[1]); errno = error; return -1;
    }
    pid_t worker = fork();
    if (!worker) {
        close(ready[0]);
        /* Detached launchers may close their UNIX session. The authenticated owner socket
         * still cancels this private bus; no daemon or temporary socket is globally retained. */
        if (setsid() < 0) _exit(1);
        ready[1] = md_child_detach(ready[1]);
        if (ready[1] < 0 || fcntl(ready[1], F_SETFD, 0)) _exit(1);
        struct sigaction action = {.sa_handler = SIG_DFL}; sigemptyset(&action.sa_mask);
        sigaction(SIGCHLD, &action, NULL); sigaction(SIGTERM, &action, NULL); sigaction(SIGHUP, &action, NULL);
        sigprocmask(SIG_SETMASK, &action.sa_mask, NULL);
        char descriptor[32]; snprintf(descriptor, sizeof(descriptor), "%d", ready[1]);
        execlp("dbus-run-session", "dbus-run-session", "--", helper, "--session-agent", descriptor, (char *)NULL);
        _exit(127);
    }
    close(ready[1]);
    char address[4096]; size_t length = 0;
    int result = -1;
    int64_t deadline = worker > 0 ? md_deadline_after(10000) : -1;
    while (deadline >= 0 && length < sizeof(address) - 1) {
        struct pollfd event = {.fd = ready[0], .events = POLLIN};
        /* EVENT_WAIT: private bus address after owner admission; expiry cancels only this startup. */
        if (md_poll_until(&event, deadline) <= 0) break;
        ssize_t n = read(ready[0], address + length, sizeof(address) - 1 - length);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) { if (!n) errno = EPIPE; break; }
        length += (size_t)n;
        if (address[length - 1] == '\n') {
            address[--length] = 0;
            if (length && !strchr(address, '\n')) result = session_address(address);
            else errno = EPROTO;
            break;
        }
    }
    int error = errno;
    close(ready[0]);
    if (result && worker > 0) {
        /* The unreaped child reserves the process-group identity throughout failed startup. */
        kill(-worker, SIGKILL); kill(worker, SIGKILL);
        while (waitpid(worker, NULL, 0) < 0 && errno == EINTR) { }
    }
    sigaction(SIGCHLD, &previous_child_action, NULL);
    clear_admission();
    errno = error;
    return result;
}
