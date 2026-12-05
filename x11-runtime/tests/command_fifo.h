#ifndef MAGICDESK_X11_TEST_COMMAND_FIFO_H
#define MAGICDESK_X11_TEST_COMMAND_FIFO_H

#include <errno.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

struct command_line {
    char data[256];
    size_t used;
};

static inline void read_commands(struct command_line *line, int fd, void (*handle)(const char *)) {
    char input[256];
    ssize_t n = read(fd, input, sizeof input);
    if (n < 0 && (errno == EINTR || errno == EAGAIN)) return;
    if (n < 0) { perror("read command FIFO"); exit(EXIT_FAILURE); }
    if (!n) { fputs("command FIFO closed\n", stderr); exit(EXIT_FAILURE); }
    for (ssize_t i = 0; i < n; ++i) {
        if (input[i] == '\n') {
            line->data[line->used] = '\0';
            if (line->used) handle(line->data);
            line->used = 0;
        } else {
            if (!input[i] || line->used == sizeof line->data - 1) {
                fputs("invalid command line in FIFO\n", stderr);
                exit(EXIT_FAILURE);
            }
            line->data[line->used++] = input[i];
        }
    }
}

static inline void wait_for_command_or_x(struct command_line *line, int commands, int x,
        void (*handle)(const char *)) {
    struct pollfd fds[] = {{x, POLLIN, 0}, {commands, POLLIN, 0}};
    // EVENT_WAIT: X event or command data, bounded by the process owner.
    int result;
    do { result = poll(fds, 2, -1); } while (result < 0 && errno == EINTR);
    if (result < 0) { perror("poll"); exit(EXIT_FAILURE); }
    if ((fds[0].revents | fds[1].revents) & (POLLERR | POLLHUP | POLLNVAL)) {
        fputs("fixture connection lost\n", stderr);
        exit(EXIT_FAILURE);
    }
    if (fds[1].revents & POLLIN) read_commands(line, commands, handle);
}

#endif
