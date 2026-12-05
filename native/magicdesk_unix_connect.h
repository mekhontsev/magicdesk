#ifndef MAGICDESK_UNIX_CONNECT_H
#define MAGICDESK_UNIX_CONNECT_H
#include <errno.h>
#include <stddef.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/time.h>
#include <unistd.h>

/* One byte is reserved for the abstract prefix OR the filesystem terminator. */
static inline socklen_t md_unix_address(struct sockaddr_un *address, const char *name, int abstract) {
    size_t length = strlen(name);
    if (!length) { errno = EINVAL; return 0; }
    if (length >= sizeof(address->sun_path)) { errno = ENAMETOOLONG; return 0; }
    address->sun_family = AF_UNIX;
    if (abstract) {
        address->sun_path[0] = 0;
        memcpy(address->sun_path + 1, name, length);
    } else memcpy(address->sun_path, name, length + 1);
    return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + length + 1);
}

enum md_unix_admission { MD_UNIX_WAIT, MD_UNIX_TRY };
static inline int md_unix_connect(const char *name, enum md_unix_admission admission) {
    struct sockaddr_un address = {0};
    socklen_t size = md_unix_address(&address, name, name[0] != '/');
    if (!size) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | (admission == MD_UNIX_TRY ? SOCK_NONBLOCK : 0), 0);
    if (fd < 0) return -1;
    struct timeval timeout = {.tv_sec = 5};
    if (admission == MD_UNIX_WAIT && setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout))) {
        int error = errno; close(fd); errno = error; return -1;
    }
    if (connect(fd, (struct sockaddr *)&address, size)) {
        int error = errno; close(fd); errno = error; return -1;
    }
    return fd;
}
#endif
