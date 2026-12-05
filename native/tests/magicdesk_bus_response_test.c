/* Fault injection applies only to this host fixture. */
#include "../linux-settings/bus_agent.c"
#include <assert.h>

static int sends, fail_send, fail_allocations;
static int interrupted, timed_polls, clock_shift, fail_clock;
int __real_clock_gettime(clockid_t, struct timespec *);
int __real_poll(struct pollfd *, nfds_t, int);
int __wrap_clock_gettime(clockid_t clock, struct timespec *value) {
    if (fail_clock && clock == CLOCK_MONOTONIC) { errno = EIO; return -1; }
    int result = __real_clock_gettime(clock, value);
    if (!result && clock == CLOCK_MONOTONIC) value->tv_sec += clock_shift;
    return result;
}
int __wrap_poll(struct pollfd *fds, nfds_t n, int timeout) {
    if (interrupted && timeout > 0 && ++timed_polls == 1) {
        clock_shift = 6;
        errno = EINTR;
        return -1;
    }
    return __real_poll(fds, n, timeout);
}
ssize_t __real_send(int, const void *, size_t, int);
void *__real_realloc(void *, size_t);

ssize_t __wrap_send(int fd, const void *data, size_t size, int flags) {
    if (++sends == fail_send) { errno = EPIPE; return -1; }
    return __real_send(fd, data, size, flags);
}

void *__wrap_realloc(void *p, size_t n) {
    if (fail_allocations > 0) { --fail_allocations; errno = ENOMEM; return NULL; }
    return __real_realloc(p, n);
}

static void check_nested_frame(void) {
    DBusMessage *msg = dbus_message_new_signal("/test", "org.test.Bus", "Values");
    assert(msg);
    DBusMessageIter top, array; dbus_message_iter_init_append(msg, &top);
    assert(dbus_message_iter_open_container(&top, DBUS_TYPE_ARRAY, "u", &array));
    for (uint32_t i = 0; i < 2048; ++i)
        assert(dbus_message_iter_append_basic(&array, DBUS_TYPE_UINT32, &i));
    assert(dbus_message_iter_close_container(&top, &array));
    const char *last = "sibling";
    assert(dbus_message_iter_append_basic(&top, DBUS_TYPE_STRING, &last));
    MdBusWire frame = {0}; MdBusFds fds; md_bus_fds_init(&fds);
    assert(!md_bus_values_write(&frame, msg, &fds));
    assert(md_bus_read_u32(&frame) == 2);
    char *signature = md_bus_read_text(&frame);
    assert(signature && !strcmp(signature, "au")); free(signature);
    assert(md_bus_read_u32(&frame) == 2048);
    for (uint32_t i = 0; i < 2048; ++i) {
        char *type = md_bus_read_text(&frame), *item = md_bus_read_text(&frame), expected[16];
        snprintf(expected, sizeof(expected), "%u", i);
        assert(type && !strcmp(type, "u") && item && !strcmp(item, expected));
        free(type); free(item);
    }
    char *type = md_bus_read_text(&frame), *item = md_bus_read_text(&frame);
    assert(type && !strcmp(type, "s") && item && !strcmp(item, last) && frame.at == frame.size);
    free(type); free(item); md_bus_wire_clear(&frame); dbus_message_unref(msg);
}

static void check_exec_ack(void) {
    int channel[2];
    assert(md_exec_pipe(channel) == 0);
    fail_clock = 1;
    assert(md_deadline_after(5000) == -1 && errno == EIO);
    assert(md_exec_status(channel[0], 9000) == -1 && errno == EIO);
    fail_clock = 0;
    md_exec_report_error(channel[1], ENOENT);
    assert(md_exec_status(channel[0], md_deadline_after(5000)) == 1 && errno == ENOENT);
    assert(write(channel[1], "x", 1) == 1);
    close(channel[1]);
    assert(md_exec_status(channel[0], md_deadline_after(5000)) == -1 && errno == EPROTO);
    assert(md_exec_status(channel[0], md_deadline_after(5000)) == 0);
    close(channel[0]);
    pid_t pid = fork();
    assert(pid >= 0);
    if (!pid) {
        close(0); close(1); close(2);
        assert(md_exec_pipe(channel) == 0 && channel[1] > 2);
        assert(md_child_detach(channel[1]) == channel[1]);
        for (int i = 0; i < 3; ++i) assert(fcntl(i, F_GETFD) == 0);
        assert(fcntl(channel[1], F_GETFD) == FD_CLOEXEC);
        _exit(0);
    }
    int status;
    assert(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && !WEXITSTATUS(status));
}

int main(void) {
    check_exec_ack();
    check_nested_frame();
    int peers[2];
    assert(!socketpair(AF_UNIX, SOCK_STREAM, 0, peers));
    Agent agent = {.socket = peers[0]};
    md_bus_fds_init(&agent.fds);
    agent.fds.fd[0] = dup(peers[0]); agent.fds.serial[0] = 1;
    assert(agent.fds.fd[0] >= 0);
    assert(md_bus_fd_release(&agent.fds, "fd:\n1") < 0);
    assert(md_bus_fd_release(&agent.fds, "fd:+1") < 0);
    assert(md_bus_fd_release(&agent.fds, "fd:1") == 0);
    MdBusWire cmd = {0};
    md_bus_write_u32(&cmd, 1);
    md_bus_write_text(&cmd, "/no-such-magicdesk-test-executable");
    md_bus_write_u32(&cmd, 0);
    fail_send = 2;
    assert(launch(&agent, &cmd, 19, md_deadline_after(5000)) == -1);
    assert(sends == 2);
    md_bus_wire_clear(&cmd);
    assert(waitpid(-1, NULL, 0) > 0);

    interrupted = 1;
    MdBusWire call = {0};
    md_bus_write_u32(&call, 21); md_bus_write_u32(&call, 6); md_bus_write_u32(&call, 0); md_bus_write_u32(&call, 5000);
    md_bus_write_u32(&call, 1); md_bus_write_text(&call, "/no-such-magicdesk-test-executable"); md_bus_write_u32(&call, 0);
    assert(request(&agent, &call) == 0);
    assert(timed_polls == 1);
    md_bus_wire_clear(&call);
    interrupted = clock_shift = 0;
    assert(waitpid(-1, NULL, 0) > 0);

    sends = 0;
    fail_send = 0;
    fail_allocations = 3;
    assert(response(&agent, 20, 0, 0, NULL, NULL, NULL) == -1);
    assert(!sends);
    close(peers[0]); close(peers[1]);
    return 0;
}
