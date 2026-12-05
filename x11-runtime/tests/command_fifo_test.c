#include "command_fifo.h"
#include <assert.h>
#include <string.h>

static size_t received;
static void command(const char *text) {
    static const char *expected[] = {"main", "gap", "promote"};
    assert(received < sizeof expected / sizeof expected[0]);
    assert(strcmp(text, expected[received++]) == 0);
}

int main(void) {
    int input[2];
    assert(pipe(input) == 0);
    struct command_line line = {0};
    assert(write(input[1], "ma", 2) == 2);
    wait_for_command_or_x(&line, input[0], -1, command);
    assert(received == 0);
    static const char middle[] = "in\n\ngap\npro";
    assert(write(input[1], middle, sizeof middle - 1) == (ssize_t)sizeof middle - 1);
    wait_for_command_or_x(&line, input[0], -1, command);
    assert(received == 2);
    assert(write(input[1], "mote\n", 5) == 5);
    wait_for_command_or_x(&line, input[0], -1, command);
    assert(received == 3 && !line.used);
    close(input[1]);
    close(input[0]);
    return 0;
}
