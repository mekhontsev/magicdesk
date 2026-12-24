#pragma once

#include <errno.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

enum { MD_MAX_RIGHTS = 28 };

static inline int md_send_fd_message(int socket, int fd, void *data, size_t size) {
    struct iovec io = {data, size};
    union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } ancillary = {0};
    struct msghdr message = {.msg_iov = &io, .msg_iovlen = 1};
    if (fd >= 0) {
        message.msg_control = ancillary.bytes;
        message.msg_controllen = sizeof(ancillary.bytes);
        struct cmsghdr *c = CMSG_FIRSTHDR(&message);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(c), &fd, sizeof(fd));
    }
    ssize_t n;
    do { n = sendmsg(socket, &message, MSG_NOSIGNAL); } while (n < 0 && errno == EINTR);
    if (n >= 0 && (size_t)n != size) { errno = EIO; return -1; }
    return n < 0 ? -1 : 0;
}
static inline int md_send_file(int socket, int fd, int error) {
    unsigned char status = error > 0 && error < 256 ? (unsigned char)error : fd < 0 ? EIO : 0;
    return md_send_fd_message(socket, fd, &status, 1);
}

/* Either transfer every received FD to the caller, or keep none. Padding in
 * CMSG_SPACE can accommodate another FD even with a one-FD receive buffer. */
static inline ssize_t md_recv_fds(int socket, void *data, size_t size, int flags,
                                  int *fds, int capacity, int *count) {
    union { struct cmsghdr align; char bytes[CMSG_SPACE(MD_MAX_RIGHTS * sizeof(int))]; } control;
    *count = 0;
    if (capacity < 1 || capacity > MD_MAX_RIGHTS) { errno = EINVAL; return -1; }
    struct iovec iov = {data, size};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = control.bytes,
                         .msg_controllen = CMSG_SPACE(capacity * sizeof(int))};
    ssize_t n = recvmsg(socket, &msg, flags | MSG_CMSG_CLOEXEC);
    if (n < 0) return -1;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
        size_t received = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
        for (size_t i = 0; i < received; ++i) {
            int fd;
            memcpy(&fd, CMSG_DATA(c) + i * sizeof(fd), sizeof(fd));
            if (*count < capacity) fds[(*count)++] = fd;
            else { close(fd); msg.msg_flags |= MSG_CTRUNC; }
        }
    }
    if (msg.msg_flags & (MSG_CTRUNC | MSG_TRUNC)) {
        while (*count) close(fds[--*count]);
        errno = EMSGSIZE;
        return -1;
    }
    return n;
}

/* One status byte, one descriptor on success, none on rejection. Return
 * a remote errno as a positive value; a local protocol/IO error is -1. */
static inline int md_receive_file(int socket, int *file) {
    unsigned char status;
    int count, fd;
    ssize_t n;
    do { n = md_recv_fds(socket, &status, 1, 0, &fd, 1, &count); } while (n < 0 && errno == EINTR);
    if (n < 0) return -1;
    if (n != 1 || count != (status == 0)) {
        if (count) close(fd);
        errno = EPROTO;
        return -1;
    }
    if (!status) *file = fd;
    return status;
}
