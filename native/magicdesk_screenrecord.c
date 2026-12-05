#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "magicdesk_deadline.h"
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <sys/prctl.h>
#include <sys/signalfd.h>
#include <sys/wait.h>
#include <unistd.h>

/* stdin is an owner lease. The only process we signal is our unreaped child. */
static int record_until_closed(char *const command[], int grace_ms) {
    sigset_t exited, inherited;
    sigemptyset(&exited);
    sigaddset(&exited, SIGCHLD);
    struct sigaction reap = { .sa_handler = SIG_DFL, .sa_flags = SA_NOCLDSTOP };
    sigemptyset(&reap.sa_mask);
    if (sigprocmask(SIG_BLOCK, &exited, &inherited) || sigaction(SIGCHLD, &reap, NULL)) return 125;
    int events = signalfd(-1, &exited, SFD_CLOEXEC | SFD_NONBLOCK);
    if (events < 0) return 125;
    pid_t owner = getpid(), child = fork();
    if (!child) {
        sigdelset(&inherited, SIGINT);
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != owner
                || signal(SIGINT, SIG_DFL) == SIG_ERR || sigprocmask(SIG_SETMASK, &inherited, NULL)) _exit(125);
        int input = open("/dev/null", O_RDONLY);
        if (input < 0 || dup2(input, STDIN_FILENO) < 0) _exit(125);
        if (input != STDIN_FILENO) close(input);
        execv(command[0], command);
        perror("exec screenrecord");
        _exit(127);
    }
    if (child < 0) { close(events); return 125; }
    struct pollfd fds[] = {{.fd = events, .events = POLLIN}, {.fd = STDIN_FILENO, .events = POLLIN}};
    int status, result = 125;
    int64_t deadline = -1;
    for (;;) {
        pid_t found = waitpid(child, &status, WNOHANG);
        if (found == child) {
            result = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
            break;
        }
        if (found < 0) { if (errno == EINTR) continue; break; }
        // EVENT_WAIT: lease closure or child exit. Only finalization has a deadline.
        int ready = fds[1].fd < 0 ? md_poll_until(&fds[0], deadline) : poll(fds, 2, -1);
        if (ready < 0 && errno == EINTR) continue;
        if (ready <= 0 || (fds[0].revents & ~POLLIN)) {
            if (ready == 0) fputs("screenrecord finalization timed out\n", stderr);
            kill(child, SIGKILL);
            while (waitpid(child, NULL, 0) < 0 && errno == EINTR) {}
            break;
        }
        if (fds[0].revents & POLLIN) {
            struct signalfd_siginfo event;
            (void)read(events, &event, sizeof(event));
        }
        if (fds[1].fd >= 0 && fds[1].revents) {
            kill(child, SIGINT);
            fds[1].fd = -1;
            deadline = md_deadline_after(grace_ms);
        }
    }
    close(events);
    return result;
}

int main(int argc, char **argv) {
    (void)argc;
    argv[0] = "/system/bin/screenrecord";
    return record_until_closed(argv, 8000);
}
