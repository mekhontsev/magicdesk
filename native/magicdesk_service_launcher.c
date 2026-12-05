#define _GNU_SOURCE
#include "magicdesk_exec_status.h"
#include "magicdesk_child_fds.h"
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <linux/capability.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

/* No ART/Binder threads exist here. Identity is established before exec. */
static int enter_shell(void) {
    const gid_t groups[] = {1004, 1007, 1011, 1015, 1028, 1078, 1079,
                           3001, 3002, 3003, 3006, 3009, 3011, 3012};
    int context = open("/proc/self/attr/current", O_WRONLY | O_CLOEXEC);
    if (context < 0) return -1;
    if (setgroups(sizeof(groups) / sizeof(groups[0]), groups) < 0
            || setresgid(2000, 2000, 2000) < 0
            || prctl(PR_SET_KEEPCAPS, 0L, 0L, 0L, 0L) < 0) goto fail;
    for (unsigned cap = 0; ; ++cap) {
        int present = prctl(PR_CAPBSET_READ, cap, 0L, 0L, 0L);
        if (present < 0) {
            if (errno == EINVAL) break;
            goto fail;
        }
        if (present && prctl(PR_CAPBSET_DROP, cap, 0L, 0L, 0L) < 0) goto fail;
    }
    if (setresuid(2000, 2000, 2000) < 0) goto fail;
    struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
    struct __user_cap_data_struct caps[2] = {{0}, {0}};
    if (syscall(SYS_capset, &header, caps) < 0) goto fail;
    const char domain[] = "u:r:shell:s0";
    if (write(context, domain, sizeof(domain)) != (ssize_t)sizeof(domain)) goto fail;
    close(context);
    return 0;
fail:
    {
        int saved = errno;
        close(context);
        errno = saved;
        return -1;
    }
}

static void child_failed(int fd) {
    md_exec_report_error(fd, errno);
    _exit(1);
}

int main(int argc, char **argv) {
    if (argc != 7 || argv[1][0] != '/'
            || (strcmp(argv[2], "COMMAND") && strcmp(argv[2], "UPDATE"))
            || (strcmp(argv[5], "0") && strcmp(argv[5], "2000"))
            || (getuid() != 0 && getuid() != 2000)
            || (getuid() != 0 && !strcmp(argv[5], "0"))) {
        fputs("invalid privileged service launch\n", stderr);
        return 1;
    }
    int status[2];
    if (md_exec_pipe(status) < 0) { perror("pipe"); return 1; }
    struct sigaction reserve = {.sa_handler = SIG_DFL}, inherited;
    sigemptyset(&reserve.sa_mask);
    if (sigaction(SIGCHLD, &reserve, &inherited)) { perror("sigaction"); return 1; }
    pid_t child = fork();
    if (child < 0) { perror("fork"); return 1; }
    if (!child) {
        close(status[0]);
        if (sigaction(SIGCHLD, &inherited, NULL) || setsid() < 0 || md_child_detach(status[1]) < 0)
            child_failed(status[1]);
        if (!strcmp(argv[5], "2000") && getuid() == 0 && enter_shell() < 0) child_failed(status[1]);
        if (setenv("CLASSPATH", argv[1], 1) < 0) child_failed(status[1]);
        char *args[] = {"/system/bin/app_process", "/system/bin", argv[6],
                       "io.github.mekhontsev.magicdesk.ShellServiceProcess",
                       argv[2], argv[3], argv[4], argv[5], NULL};
        execv(args[0], args);
        child_failed(status[1]);
    }
    close(status[1]);
    /* EVENT_WAIT: CLOEXEC EOF confirms exec; expiry cancels only this bootstrap. */
    int result = md_exec_status(status[0], md_deadline_after(10000));
    int failure = errno;
    close(status[0]);
    if (result != 0) {
        if (result < 0) kill(child, SIGKILL);
        while (waitpid(child, NULL, 0) < 0 && errno == EINTR) { }
        fprintf(stderr, "privileged service bootstrap failed: %s\n", strerror(failure));
        return 1;
    }
    printf("MAGICDESK_PID=%d\n", child);
    return 0;
}
