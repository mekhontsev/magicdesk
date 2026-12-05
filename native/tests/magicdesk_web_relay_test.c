#include "../linux-settings/web_session.c"
#include <assert.h>
#include <sys/wait.h>

static int local_listener(const char *name, int backlog) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_un addr = {0};
    socklen_t n = md_unix_address(&addr, name, 1);
    assert(fd >= 0 && n && bind(fd, (void *)&addr, n) == 0 && listen(fd, backlog) == 0);
    return fd;
}

static void expect_byte(int fd, char byte) {
    struct pollfd p = {.fd=fd, .events=POLLIN};
    // EVENT_WAIT: established flow delivers one byte, independent of pending admissions.
    assert(poll(&p, 1, 2000) == 1);
    char got;
    assert(read(fd, &got, 1) == 1 && got == byte);
}

static void relay_releases_inherited_writer(void) {
    char endpoint[64];
    snprintf(endpoint, sizeof(endpoint), "md-relay-lease-%d", getpid());
    int host = local_listener(endpoint, 1);
    int lease[2]; assert(pipe(lease) == 0);
    assert(setenv("MAGICDESK_WEB_ENDPOINT", endpoint, 1) == 0);
    assert(md_web_session_start() == 0);
    close(lease[1]);
    struct pollfd event = {.fd=lease[0], .events=POLLIN};
    // EVENT_WAIT: no relay-owned copy may keep another subsystem's writer alive.
    assert(poll(&event, 1, 2000) == 1);
    char byte;
    assert(read(lease[0], &byte, 1) == 0);
    close(lease[0]);
    unsigned port;
    assert(sscanf(getenv("http_proxy"), "http://127.0.0.1:%u", &port) == 1);
    struct sockaddr_in addr = {.sin_family=AF_INET, .sin_addr.s_addr=htonl(INADDR_LOOPBACK),
                               .sin_port=htons(port)};
    int guest = socket(AF_INET, SOCK_STREAM, 0);
    assert(guest >= 0 && connect(guest, (void *)&addr, sizeof(addr)) == 0);
    int peer = accept(host, NULL, NULL);
    assert(peer >= 0 && write(guest, "w", 1) == 1); expect_byte(peer, 'w');
    close(peer); close(guest); close(host);
}

static void low_descriptor_survives_detach(int low) {
    int channel[2]; assert(socketpair(AF_UNIX, SOCK_STREAM, 0, channel) == 0);
    pid_t child = fork(); assert(child >= 0);
    if (!child) {
        for (int i = 0; i <= 2; ++i) close(i);
        assert(dup2(channel[1], low) == low);
        int keep = md_child_detach(low);
        assert(keep > 2 && write(keep, "k", 1) == 1);
        char byte;
        assert(read(0, &byte, 1) == 0 && write(1, "x", 1) == 1 && write(2, "y", 1) == 1);
        for (int i = 0; i <= 2; ++i) assert(fcntl(i, F_GETFD) == 0);
        _exit(0);
    }
    close(channel[1]); expect_byte(channel[0], 'k');
    int status;
    assert(waitpid(child, &status, 0) == child && WIFEXITED(status) && WEXITSTATUS(status) == 0);
    close(channel[0]);
}

int main(void) {
    char host_name[64], guest_name[64];
    snprintf(host_name, sizeof(host_name), "md-relay-host-%d", getpid());
    snprintf(guest_name, sizeof(guest_name), "md-relay-guest-%d", getpid());
    int host = local_listener(host_name, 0), guest = local_listener(guest_name, 4);
    pid_t parent = getpid(), worker = fork();
    assert(worker >= 0);
    if (!worker) {
        assert(prctl(PR_SET_PDEATHSIG, SIGKILL) == 0 && getppid() == parent);
        close(host); relay(guest, host_name); _exit(1);
    }
    close(guest);
    int established = md_unix_connect(guest_name, MD_UNIX_WAIT);
    assert(established >= 0);
    int peer = accept(host, NULL, NULL);
    assert(peer >= 0);
    int queued = md_unix_connect(host_name, MD_UNIX_WAIT); // The host's sole pending slot.
    assert(queued >= 0);
    int excess = md_unix_connect(guest_name, MD_UNIX_WAIT);
    assert(excess >= 0);
    struct pollfd p = {.fd=excess, .events=POLLIN};
    // EVENT_WAIT: a full upstream queue rejects only the new connection.
    assert(poll(&p, 1, 2000) == 1);
    char byte;
    assert(read(excess, &byte, 1) == 0);
    assert(write(established, "a", 1) == 1); expect_byte(peer, 'a');
    assert(write(peer, "b", 1) == 1); expect_byte(established, 'b');
    int pending = accept(host, NULL, NULL);
    assert(pending >= 0); close(pending); close(queued);
    int next = md_unix_connect(guest_name, MD_UNIX_WAIT);
    assert(next >= 0);
    int next_peer = accept(host, NULL, NULL);
    assert(next_peer >= 0 && write(next, "c", 1) == 1); expect_byte(next_peer, 'c');
    close(next_peer); close(next); close(excess); close(peer); close(established); close(host);
    assert(kill(worker, SIGTERM) == 0 && waitpid(worker, NULL, 0) == worker);
    for (int i = 0; i <= 2; ++i) low_descriptor_survives_detach(i);
    relay_releases_inherited_writer();
    puts("Web relay: congested admission, unrelated writer release and low descriptor preservation passed");
    return 0;
}
