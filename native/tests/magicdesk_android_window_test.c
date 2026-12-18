#include <assert.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#define main window_main
#include "../android-window/window.c"
#undef main
#include "../android-window/pixels.h"

int md_run(struct md_window *window) { (void)window; return 0; }
static int activated;
void md_activate(const char *token) { assert(!strcmp(token, "focus")); activated++; }

static int pools, frames;
static void attach(struct md_window *window, int fd) {
    assert(window->generation == 3 && window->width == 450 && window->height == 700);
    assert(fcntl(fd, F_GETFD) & FD_CLOEXEC);
    pools++;
}
static void present(struct md_window *window, int slot) {
    assert(slot == 1 && window->generation == 3);
    frames++;
}

static void pool(int socket, int fd) {
    struct md_packet packet = {MD_POOL, 3, 450, 700};
    struct iovec vec = {&packet, sizeof(packet)};
    union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } control = {0};
    struct msghdr msg = { .msg_iov = &vec, .msg_iovlen = 1, .msg_control = control.bytes,
                          .msg_controllen = sizeof(control.bytes) };
    struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
    c->cmsg_level = SOL_SOCKET;
    c->cmsg_type = SCM_RIGHTS;
    c->cmsg_len = CMSG_LEN(sizeof(fd));
    memcpy(CMSG_DATA(c), &fd, sizeof(fd));
    assert(sendmsg(socket, &msg, 0) == sizeof(packet));
}

static void expect(int socket, int type, int a, int b, int c) {
    struct md_packet packet;
    assert(recv(socket, &packet, sizeof(packet), MSG_DONTWAIT) == sizeof(packet));
    assert(packet.type == type && packet.a == a && packet.b == b && packet.c == c);
}

int main(void) {
    assert(md_initial_extent(600, 900) == 450);
    assert(md_initial_extent(240, 900) == 320);
    assert(md_initial_extent(4096, 900) == 900);
    assert(md_initial_extent(0, 900) == 900);
    const uint32_t src[] = {0x00112233, 0xffabcdef, 0xeeeeeeee, 0xff0000ff, 0xffff0000};
    uint32_t dst[4];
    md_window_pixels(dst, src, 2, 2, 3);
    assert(dst[0] == 0xff332211 && dst[1] == 0xffefcdab);
    assert(dst[2] == 0xffff0000 && dst[3] == 0xff0000ff);

    int pair[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
    struct md_window client = {.socket = pair[0]}, server = {.socket = pair[1]};
    // A tall compositor requests 3x even when maximizing. Keep the same
    // logical size at the largest density that fits, then restore 3x.
    md_size(&client, 320, 672, 3, 160);
    expect(server.socket, MD_SIZE, 960, 2016, 480);
    md_size(&client, 600, 1326, 3, 160);
    expect(server.socket, MD_SIZE, 1200, 2652, 320);
    assert(client.scale == 2);
    md_size(&client, 600, 1326, 4, 160);
    md_size(&client, 320, 672, 3, 160);
    expect(server.socket, MD_SIZE, 960, 2016, 480);
    assert(client.scale == 3);
    assert(md_x11_density(1920, 508) == 160 && md_x11_density(0, 0) == 160);
    md_size(&client, 450, 700, 1, md_x11_density(1920, 254));
    expect(server.socket, MD_SIZE, 450, 700, 320);
    md_size(&client, 450, 700, 1, 160);
    md_size(&client, 450, 700, 1, 160);
    md_pointer(&client, MD_PRESS, 12, 15);
    md_pointer(&client, MD_HOVER, 14, 17);
    md_focus(&client, false);
    md_pointer(&client, MD_HOVER, 20, 17);
    expect(server.socket, MD_SIZE, 450, 700, 160);
    expect(server.socket, MD_POINTER, MD_PRESS, 12, 15);
    expect(server.socket, MD_POINTER, MD_DRAG, 14, 17);
    expect(server.socket, MD_FOCUS, 0, 0, 0);
    expect(server.socket, MD_POINTER, MD_HOVER, 20, 17);

    int fd = syscall(SYS_memfd_create, "test pool", MFD_CLOEXEC);
    assert(fd >= 0);
    pool(server.socket, fd);
    md_receive(&client, attach, present);
    assert(client.failed && !pools);
    client.failed = false;
    assert(ftruncate(fd, 450 * 700 * 4 * MD_SLOTS) == 0);
    pool(server.socket, fd);
    close(fd);
    md_send(&server, MD_FRAME, 3, 1, 0);
    md_receive(&client, attach, present);
    md_receive(&client, attach, present);
    assert(pools == 1 && frames == 1 && !client.failed);
    md_send(&server, MD_ACTIVATE, 0, 0, 0);
    char token[MD_ACTIVATION_BYTES] = "focus";
    assert(write(server.socket, token, sizeof(token)) == sizeof(token));
    md_receive(&client, attach, present);
    assert(activated == 1 && pools == 1 && frames == 1);
    md_send(&server, MD_FRAME, 2, 1, 0);
    md_receive(&client, attach, present);
    assert(client.failed && frames == 1);
    close(client.socket);
    close(server.socket);
    return 0;
}
