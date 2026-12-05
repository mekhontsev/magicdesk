#ifndef MAGICDESK_DEADLINE_H
#define MAGICDESK_DEADLINE_H
#include <errno.h>
#include <limits.h>
#include <poll.h>
#include <stdint.h>
#include <time.h>

static inline int64_t md_monotonic_millis(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1;
    return (int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

static inline int64_t md_deadline_after(int milliseconds) {
    int64_t now = md_monotonic_millis();
    return now < 0 ? -1 : now + milliseconds;
}

/* Zero means expired; a clock error is never converted to a poll timeout. */
static inline int md_deadline_remaining(int64_t deadline) {
    if (deadline < 0) return -1;
    int64_t now = md_monotonic_millis();
    if (now < 0) return -1;
    if (now >= deadline) { errno = ETIMEDOUT; return 0; }
    return deadline - now > INT_MAX ? INT_MAX : (int)(deadline - now);
}

static inline int md_poll_until(struct pollfd *fd, int64_t deadline) {
    for (;;) {
        int left = md_deadline_remaining(deadline);
        if (left <= 0) return left;
        int result = poll(fd, 1, left);
        if (result < 0 && errno == EINTR) continue;
        if (!result) errno = ETIMEDOUT;
        return result;
    }
}
#endif
