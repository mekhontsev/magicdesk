#ifndef MAGICDESK_CHILD_FDS_H
#define MAGICDESK_CHILD_FDS_H
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <unistd.h>

/* Only in a forked child: keep stdio and one explicit descriptor. */
static inline int md_child_close_fds(int keep) {
    DIR *directory = opendir("/proc/self/fd");
    if (!directory) return -1;
    const int scanner = dirfd(directory);
    for (;;) {
        errno = 0;
        struct dirent *entry = readdir(directory);
        if (!entry) {
            int error = errno;
            if (!error) return closedir(directory);
            closedir(directory); errno = error; return -1;
        }
        char *end;
        long fd = strtol(entry->d_name, &end, 10);
        if (!*end && fd > STDERR_FILENO && fd != scanner && fd != keep) close((int)fd);
    }
}

/* Detached workers must not own the application's terminal or pipe endpoints. */
static inline int md_child_detach(int keep) {
    if (keep <= STDERR_FILENO) {
        keep = fcntl(keep, F_DUPFD_CLOEXEC, STDERR_FILENO + 1);
        if (keep < 0) return -1;
    }
    if (md_child_close_fds(keep)) return -1;
    int null = open("/dev/null", O_RDWR);
    if (null < 0) return -1;
    for (int i = 0; i <= STDERR_FILENO; ++i) {
        if (dup2(null, i) < 0) return -1;
    }
    if (null > STDERR_FILENO) close(null);
    return keep;
}
#endif
