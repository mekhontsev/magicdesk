#ifndef MAGICDESK_PARENT_SOCKET_H
#define MAGICDESK_PARENT_SOCKET_H
#include <errno.h>
#include <signal.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <unistd.h>

/* One command-owned stream per helper process. Wake the protocol loop so it
 * can release imports, descriptors and connections on its normal exit path. */
static volatile sig_atomic_t md_parent_socket = -1;
static inline void md_parent_socket_stop(int signo) {
    (void)signo;
    int saved = errno;
    if (md_parent_socket >= 0) shutdown(md_parent_socket, SHUT_RDWR);
    errno = saved;
}

static inline int md_parent_socket_watch(int fd, pid_t parent) {
    md_parent_socket = fd;
    struct sigaction action = {.sa_handler = md_parent_socket_stop};
    sigemptyset(&action.sa_mask);
    sigset_t term;
    sigemptyset(&term); sigaddset(&term, SIGTERM);
    if (sigaction(SIGTERM, &action, NULL) || sigprocmask(SIG_UNBLOCK, &term, NULL)
            || prctl(PR_SET_PDEATHSIG, SIGTERM)) return -1;
    if (getppid() != parent) { errno = ESRCH; return -1; }
    return 0;
}
#endif
