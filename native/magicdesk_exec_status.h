#ifndef MAGICDESK_EXEC_STATUS_H
#define MAGICDESK_EXEC_STATUS_H
#include "magicdesk_deadline.h"
#include <fcntl.h>
#include <unistd.h>

/* Keep the writer out of stdio even when a launcher was started with closed descriptors. */
static inline int md_exec_pipe(int fds[2]) {
    if (pipe2(fds, O_CLOEXEC)) return -1;
    if (fds[1] <= STDERR_FILENO) {
        int writer = fcntl(fds[1], F_DUPFD_CLOEXEC, STDERR_FILENO + 1);
        int error = errno;
        close(fds[1]);
        if (writer < 0) { close(fds[0]); errno = error; return -1; }
        fds[1] = writer;
    }
    return 0;
}

/* One atomic errno record, or CLOEXEC EOF. Interrupted reporting must not look like success. */
static inline void md_exec_report_error(int fd, int error) {
    ssize_t n;
    do { n = write(fd, &error, sizeof(error)); } while (n < 0 && errno == EINTR);
}

/* Returns 0 for exec, 1 for a child-reported errno, -1 for a failed observation. */
static inline int md_exec_status(int fd, int64_t deadline) {
    struct pollfd event = {.fd = fd, .events = POLLIN};
    for (;;) {
        if (md_poll_until(&event, deadline) <= 0) return -1;
        int error;
        ssize_t n = read(fd, &error, sizeof(error));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return (int)n;
        if (n != sizeof(error) || error <= 0) { errno = EPROTO; return -1; }
        errno = error;
        return 1;
    }
}
#endif
