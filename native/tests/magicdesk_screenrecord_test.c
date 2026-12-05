#define main screenrecord_main
#include "../magicdesk_screenrecord.c"
#undef main
#include <assert.h>
#include <string.h>

static void finalized(int sig) {
    (void)sig;
    _exit(write(STDOUT_FILENO, "F", 1) == 1 ? 0 : 2);
}

static int mock_recorder(const char *mode) {
    if (!strcmp(mode, "fail")) return 37;
    assert(signal(SIGINT, !strcmp(mode, "stuck") ? SIG_IGN : finalized) != SIG_ERR);
    assert(write(STDOUT_FILENO, "R", 1) == 1);
    for (;;) pause();
}

static void exercise(const char *mode, int forced) {
    int owner[2], output[2], status;
    assert(pipe(owner) == 0 && pipe(output) == 0);
    pid_t helper = fork();
    assert(helper >= 0);
    if (!helper) {
        close(owner[1]); close(output[0]);
        assert(dup2(owner[0], STDIN_FILENO) >= 0 && dup2(output[1], STDOUT_FILENO) >= 0);
        close(owner[0]); close(output[1]);
        char *command[] = {"/proc/self/exe", (char *)mode, NULL};
        _exit(record_until_closed(command, 500));
    }
    close(owner[0]); close(output[1]);
    char marker;
    if (strcmp(mode, "fail")) {
        assert(read(output[0], &marker, 1) == 1 && marker == 'R');
        if (forced) assert(kill(helper, SIGKILL) == 0);
        close(owner[1]);
    }
    assert(waitpid(helper, &status, 0) == helper);
    if (forced) assert(WIFSIGNALED(status) && WTERMSIG(status) == SIGKILL);
    else if (!strcmp(mode, "fail")) {
        assert(WIFEXITED(status) && WEXITSTATUS(status) == 37);
        close(owner[1]);
    } else if (!strcmp(mode, "stuck")) assert(WIFEXITED(status) && WEXITSTATUS(status) != 0);
    else {
        assert(WIFEXITED(status) && WEXITSTATUS(status) == 0);
        assert(read(output[0], &marker, 1) == 1 && marker == 'F');
    }
    // The recorder holds the other copy; EOF proves even a forcibly orphaned recorder is gone.
    assert(read(output[0], &marker, 1) == 0);
    close(output[0]);
}

int main(int argc, char **argv) {
    if (argc == 2) return mock_recorder(argv[1]);
    exercise("normal", 0);
    exercise("fail", 0);
    exercise("stuck", 0);
    exercise("stuck", 1);
    puts("Recording lease: graceful close, early failure, deadline and helper death passed");
    return 0;
}
