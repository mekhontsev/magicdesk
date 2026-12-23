#define _GNU_SOURCE
#include "wire.h"
#include <errno.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/signalfd.h>
#include <sys/timerfd.h>
#include <sys/wait.h>
#include <unistd.h>

/* A host invocation owns access; execution stays in its inherited UID, PTY and process group. */
int md_command_shroot(int argc, char **argv);
int md_command_store(int argc, char **argv);
int main(int argc, char **argv) {
    if (argc > 1 && !strcmp(argv[1], "--store-access")) return md_command_store(argc - 2, argv + 2);
    if (argc > 1 && !strcmp(argv[1], "--shroot")) return md_command_shroot(argc - 2, argv + 2);
    if (argc < 3 || strcmp(argv[1], "--")) {
        fputs("usage: magicdesk-connect -- COMMAND [ARGUMENTS...]\n", stderr); return 2;
    }
    int owner = md_command_lease();
    if (owner < 0) { fprintf(stderr,"magicdesk-connect: %s\n",strerror(-owner)); return 3; }
    sigset_t mask, previous;
    sigemptyset(&mask);
    const int signals[] = {SIGCHLD, SIGTERM, SIGINT, SIGHUP, SIGQUIT};
    for (unsigned i=0;i<sizeof(signals)/sizeof(*signals);i++) sigaddset(&mask, signals[i]);
    pid_t parent = getppid();
    if (sigprocmask(SIG_BLOCK,&mask,&previous) || prctl(PR_SET_PDEATHSIG,SIGTERM) || getppid()!=parent) return 125;
    int events = signalfd(-1, &mask, SFD_CLOEXEC | SFD_NONBLOCK);
    if (events < 0) return 125;
    struct sigaction inherited_child, reap = {.sa_handler=SIG_DFL};
    sigemptyset(&reap.sa_mask);
    if (sigaction(SIGCHLD,&reap,&inherited_child)) return 125;
    pid_t host = getpid(), child = fork();
    if (child < 0) return 125;
    if (!child) {
        close(owner); close(events);
        if (prctl(PR_SET_PDEATHSIG,SIGKILL) || getppid()!=host
                || sigaction(SIGCHLD,&inherited_child,NULL) || sigprocmask(SIG_SETMASK,&previous,NULL)) _exit(125);
        execvp(argv[2],argv+2); perror("magicdesk-connect: exec"); _exit(127);
    }
    int status;
    struct pollfd waiters[] = {{.fd=events,.events=POLLIN}, {.fd=-1,.events=POLLIN}};
    for (;;) {
        pid_t exited = waitpid(child,&status,WNOHANG);
        if (exited == child) break;
        if (exited < 0) {
            if (errno == EINTR) continue;
            status = 125<<8; break;
        }
        // EVENT_WAIT: child exit, forwarded signal or expiry of the first cancellation's grace.
        int ready = poll(waiters,waiters[1].fd < 0 ? 1 : 2,-1);
        if (ready < 0 && errno == EINTR) continue;
        if (ready > 0 && !waiters[1].revents && waiters[0].revents == POLLIN) {
            struct signalfd_siginfo signal;
            ssize_t n = read(events,&signal,sizeof(signal));
            if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
            if (n == sizeof(signal)) {
                if (signal.ssi_signo == SIGCHLD) continue;
                kill(child,(int)signal.ssi_signo); kill(child,SIGCONT);
                if (owner < 0) continue;
                close(owner); owner=-1;
                const struct itimerspec grace = {.it_value.tv_sec=2};
                waiters[1].fd = timerfd_create(CLOCK_MONOTONIC,TFD_CLOEXEC);
                if (waiters[1].fd >= 0 && !timerfd_settime(waiters[1].fd,0,&grace,NULL)) continue;
            }
        }
        kill(child,SIGKILL);
        do { exited = waitpid(child,&status,0); } while (exited < 0 && errno == EINTR);
        if (exited != child) status = 125<<8;
        break;
    }
    if (owner >= 0) close(owner);
    if (waiters[1].fd >= 0) close(waiters[1].fd);
    close(events);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128+WTERMSIG(status);
}
