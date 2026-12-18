#define _GNU_SOURCE
#include "fd_stream.h"
#include "../../../../native/magicdesk_fd_message.h"
#include <errno.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

void mdh_stream_clear(MdhFdStream *s) {
    for (int i = 0; i < s->count; ++i) close(s->fds[i]);
    *s = (MdhFdStream){0};
}

int mdh_stream_receive(MdhFdStream *s, int fd, int (*admit)(int, void *), void *context) {
    _Static_assert(MDH_STREAM_FDS <= MD_MAX_RIGHTS, "FD stream exceeds ancillary data buffer");
    if (s->used || s->count || s->eof) { errno = EINVAL; return -1; }
    ssize_t n = md_recv_fds(fd, s->bytes, sizeof(s->bytes), MSG_DONTWAIT,
                            s->fds, MDH_STREAM_FDS, &s->count);
    if (n < 0) return errno == EAGAIN || errno == EINTR ? 0 : -1;
    if (admit) for (int i = 0; i < s->count; ++i) if (admit(s->fds[i], context) < 0) goto reject;
    if (n == 0) {
        if (s->count) { errno = EPROTO; goto reject; }
        s->eof = true;
    }
    s->used = (size_t)n;
    return 0;
reject: {
    int error = errno;
    mdh_stream_clear(s);
    errno = error;
    return -1;
}}

int mdh_stream_send(MdhFdStream *s, int fd) {
    if (!s->used) { errno = EINVAL; return -1; }
    union { struct cmsghdr alignment; char bytes[CMSG_SPACE(MDH_STREAM_FDS * sizeof(int))]; } control;
    struct iovec iov = {s->bytes + s->sent, s->used - s->sent};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1};
    if (s->count) {
        msg.msg_control = control.bytes;
        msg.msg_controllen = CMSG_SPACE(s->count * sizeof(int));
        struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
        c->cmsg_level = SOL_SOCKET; c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(s->count * sizeof(int));
        memcpy(CMSG_DATA(c), s->fds, s->count * sizeof(int));
    }
    ssize_t n = sendmsg(fd, &msg, MSG_NOSIGNAL | MSG_DONTWAIT);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return 0;
    if (n <= 0) return -1;
    for (int i = 0; i < s->count; ++i) close(s->fds[i]);
    s->count = 0;
    s->sent += (size_t)n;
    if (s->sent == s->used) s->used = s->sent = 0;
    return 0;
}
