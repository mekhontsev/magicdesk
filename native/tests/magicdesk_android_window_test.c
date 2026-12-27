#include <assert.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#define main window_main
#include "../android-window/window.c"
#include "../android-window/launch.c"
#undef main
#include "../android-window/pixels.h"
#include "../android-window/selection.h"

int md_run(struct md_window *window) { (void)window; return 0; }
static int activated;
static int transitions;
static bool requested;
void md_request_fullscreen(bool enable) { transitions++; requested = enable; }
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

static void publish(int socket, int fd, int type) {
    struct md_packet packet = {type, 3, 450, 700};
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

static int drops;
static void writer(int fd) {
    assert(fcntl(fd, F_GETFD) & FD_CLOEXEC);
    assert(write(fd, "abc", 3) == 3);
    close(fd);
}
static void dropped(bool accepted) { drops += accepted ? 1 : -1; }

static void expect(int socket, int type, int a, int b, int c) {
    struct md_packet packet;
    assert(recv(socket, &packet, sizeof(packet), MSG_DONTWAIT) == sizeof(packet));
    assert(packet.type == type && packet.a == a && packet.b == b && packet.c == c);
}

static void put_string(int fd, const char *s) {
    uint32_t length = htonl(strlen(s));
    assert(write(fd, &length, 4) == 4);
    assert(write(fd, s, strlen(s)) == (ssize_t)strlen(s));
}

static void window_icon_test(void) {
    int pair[2];
    assert(!socketpair(AF_UNIX, SOCK_STREAM, 0, pair));
    struct md_window window = {.socket = pair[1]};
    uint32_t icon[MD_ICON_WORDS], pixels[64 * 64] = {0x80785634};
    put_string(pair[0], "");
    assert(window_icon(&window, icon) && !window.icon);
    put_string(pair[0], "bad");
    assert(!window_icon(&window, icon) && !window.icon);
    uint32_t length = htonl(sizeof(pixels));
    assert(write(pair[0], &length, 4) == 4);
    assert(write(pair[0], pixels, sizeof(pixels)) == sizeof(pixels));
    assert(window_icon(&window, icon) && window.icon == icon);
    assert(icon[0] == 64 && icon[1] == 64 && !memcmp(icon + 2, pixels, sizeof(pixels)));
    assert(write(pair[0], &length, 4) == 4);
    close(pair[0]);
    assert(!window_icon(&window, icon));
    close(pair[1]);
}

static void read_entry(const char *path, char *data, size_t capacity) {
    FILE *f = fopen(path, "r");
    assert(f);
    size_t n = fread(data, 1, capacity, f);
    assert(n && n < capacity && feof(f));
    data[n] = 0;
    assert(!fclose(f));
}

static void menu_test(void) {
    assert(sizeof(struct request) == 552 && sizeof(struct response) == 480);
    assert(package_name("org.example.Test_app2"));
    assert(!package_name("") && !package_name("../foo") && !package_name("a/b"));
    assert(!package_name("a..b") && !package_name("a.") && !package_name("a --fullscreen"));
    assert(!package_name("a\nExec=x") && !package_name("a.%U"));
    int cwd = open(".", O_RDONLY | O_DIRECTORY);
    char tmp[] = "./md-menu-XXXXXX";
    assert(cwd >= 0 && mkdtemp(tmp) && !chdir(tmp));
    char *runtime = getcwd(NULL, 0);
    assert(runtime && !setenv("MAGICDESK_WINDOW_CATALOG", "0", 1));
    const char helper[] = "/test/helper";
    assert(!menu(runtime, helper));
    free(runtime);
    char data[2048];
    const char *picker = "applications/magicdesk-android.desktop";
    read_entry(picker, data, sizeof(data));
    assert(strstr(data, "\nExec=magicdesk-android\n"));
    assert(readlink("bin/magicdesk-android", data, sizeof(data)) == sizeof(helper)-1);
    assert(!memcmp(data, helper, sizeof(helper)-1));
    assert(access("packages", F_OK) == -1 && errno == ENOENT);
    int pair[2];
    assert(!socketpair(AF_UNIX, SOCK_STREAM, 0, pair));
    uint32_t count = htonl(2);
    assert(write(pair[0], &count, sizeof(count)) == sizeof(count));
    put_string(pair[0], "org.demo");
    put_string(pair[0], "Editor\nExec=bad\\\t");
    put_string(pair[0], "png");
    put_string(pair[0], "../escape");
    put_string(pair[0], "Test");
    put_string(pair[0], "");
    close(pair[0]);
    assert(catalog(pair[1]));
    close(pair[1]);
    const char *app = "applications/magicdesk-android-org.demo.desktop";
    read_entry(app, data, sizeof(data));
    assert(strstr(data, "\nExec=magicdesk-android org.demo\n"));
    assert(strstr(data, "\nStartupWMClass=magicdesk-android-org.demo\n"));
    assert(!strstr(data, "\nExec=bad") && !strchr(data, '\\') && !strchr(data, '\t'));
    assert(strstr(data, "\nCategories=X-MagicDesk-Android;\n"));
    const char *group = "menus/applications-merged/magicdesk-android.menu";
    read_entry(group, data, sizeof(data));
    assert(strstr(data, "<Category>X-MagicDesk-Android</Category>"));
    assert(!unlink(app) && !unlink("icons/magicdesk-android-org.demo.png"));
    assert(!unlink(picker) && !unlink("bin/magicdesk-android") && !rmdir("bin"));
    assert(!unlink(group));
    assert(!unlink("desktop-directories/magicdesk-android.directory"));
    assert(!unlink("packages") && !rmdir("applications") && !rmdir("icons"));
    assert(!rmdir("desktop-directories") && !rmdir("menus/applications-merged") && !rmdir("menus"));
    assert(!chdir("..") && !rmdir("android") && !fchdir(cwd) && !rmdir(tmp));
    close(cwd);
}

static int selection_fd(const char *text, bool sealed) {
    int fd = syscall(SYS_memfd_create, "selection", MFD_CLOEXEC | MFD_ALLOW_SEALING);
    assert(fd >= 0 && write(fd, text, strlen(text)) == (ssize_t)strlen(text));
    if (sealed) assert(!fcntl(fd, F_ADD_SEALS, F_SEAL_SHRINK | F_SEAL_GROW | F_SEAL_WRITE));
    return fd;
}

static void selection_test(void) {
    assert(!md_selection_change(NULL, selection_fd("mutable", false)));
    struct md_selection *first = md_selection_change(NULL, selection_fd("865791", true));
    assert(first && !md_selection_change(first, selection_fd("865791", true)));
    struct md_selection *reader = md_selection_retain(first);
    struct md_selection *next = md_selection_change(first, selection_fd("865792", true));
    md_selection_release(first);
    assert(next && next->length == 6 && !memcmp(next->bytes, "865792", 6));
    assert(reader->length == 6 && !memcmp(reader->bytes, "865791", 6));
    md_selection_release(reader);
    md_selection_release(next);
}

static int starts;
static bool start_drag(void) { ++starts; return true; }
static void export_test(struct md_window *client, struct md_window *server) {
    md_send(server, MD_EXPORT_OFFER, 1, 0, 0);
    md_receive(client, attach, present);
    expect(server->socket, MD_EXPORT_CANCEL, 1, 0, 0);
    for (int id = 2; id <= 4; id++) {
        md_pointer(client, MD_PRESS, 25, 30);
        expect(server->socket, MD_POINTER, MD_PRESS, 25, 30);
        md_send(server, MD_EXPORT_OFFER, id, 1, 0);
        md_receive(client, attach, present);
        md_send(server, MD_EXPORT_RESULT, id - 1, 0, 0);
        md_receive(client, attach, present);
        assert(client->export_id == id && client->export_text);
        if (id == 4) client->start_drag = start_drag;
        md_pointer(client, MD_HOVER, -1, 30);
        if (id == 2) {
            md_pointer(client, MD_RELEASE_BUTTON, 0, 0);
            expect(server->socket, MD_POINTER, MD_RELEASE_BUTTON, 0, 0);
        } else if (id == 3) {
            md_pointer(client, MD_RELEASE_BUTTON, 450, 30);
            expect(server->socket, MD_EXPORT_DROP, id, 0, 0);
        } else assert(starts == 1 && !client->dragging);
        md_send(server, MD_EXPORT_RESULT, id, 0, 0);
        md_receive(client, attach, present);
        assert(!client->export_id && !client->failed);
    }
    client->start_drag = NULL;
}

int main(void) {
    selection_test();
    menu_test();
    window_icon_test();
    struct md_extent size = md_initial_size(600, 240, 160);
    assert(size.width == 450 && size.height == 320);
    size = md_initial_size(0, 0, 160);
    assert(size.width == 900 && size.height == 700);
    size = md_initial_size(1920, 1080, 160);
    assert(size.width == 900 && size.height == 700);
    size = md_initial_size(3840, 2160, md_x11_density(3840, 508));
    assert(size.width == 1800 && size.height == 1400);
    size = md_initial_size(2560, 1600, 420);
    assert(size.width == 1920 && size.height == 1200);
    const uint32_t src[] = {0x00112233, 0xffabcdef, 0xeeeeeeee, 0xff0000ff, 0xffff0000};
    uint32_t dst[4];
    md_window_pixels(dst, src, 2, 2, 3);
    assert(dst[0] == 0xff332211 && dst[1] == 0xffefcdab);
    assert(dst[2] == 0xffff0000 && dst[3] == 0xff0000ff);

    int pair[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
    struct md_window client = {.socket = pair[0]}, server = {.socket = pair[1]};
    immersive(&client, true);
    assert(transitions == 1 && requested);
    md_observe_fullscreen(&client, true);
    md_key(&client, 87, true);
    md_key(&client, 87, true);
    md_key(&client, 87, false);
    immersive(&client, true);
    assert(transitions == 2 && !requested);
    immersive(&client, false);
    immersive(&client, true);
    immersive(&client, false);
    assert(transitions == 4 && !requested);
    md_observe_fullscreen(&client, true);
    immersive(&client, true);
    immersive(&client, false);
    assert(transitions == 4 && client.fullscreen);
    md_observe_fullscreen(&client, false);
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

    export_test(&client, &server);
    // The desktop size is not a request for an equally large frame pool.
    md_size(&client, 3840, 2160, 1, 160);
    assert(!client.failed && client.requested_width <= MD_MAX_SIDE);
    assert(client.requested_width * client.requested_height <= MD_MAX_PIXELS);
    assert(client.requested_width > 1920 && client.requested_height > 1080);
    expect(server.socket, MD_SIZE, client.requested_width, client.requested_height, client.density);
    md_pointer(&client, MD_PRESS, 3839, 2159);
    expect(server.socket, MD_POINTER, MD_PRESS, client.requested_width-1, client.requested_height-1);
    md_pointer(&client, MD_RELEASE_BUTTON, 0, 0);
    expect(server.socket, MD_POINTER, MD_RELEASE_BUTTON, 0, 0);
    md_size(&client, 450, 700, 1, 160);
    expect(server.socket, MD_SIZE, 450, 700, 160);

    int fd = syscall(SYS_memfd_create, "test pool", MFD_CLOEXEC);
    assert(fd >= 0);
    publish(server.socket, fd, MD_POOL);
    md_receive(&client, attach, present);
    assert(client.failed && !pools);
    client.failed = false;
    assert(ftruncate(fd, 450 * 700 * 4 * MD_SLOTS) == 0);
    publish(server.socket, fd, MD_POOL);
    close(fd);
    md_send(&server, MD_FRAME, 3, 1, 0);
    md_receive(&client, attach, present);
    md_receive(&client, attach, present);
    assert(pools == 1 && frames == 1 && !client.failed);
    md_send(&server, MD_ACTIVATE, 1, 0, 0);
    char token[MD_ACTIVATION_BYTES] = "focus";
    assert(write(server.socket, token, sizeof(token)) == sizeof(token));
    md_receive(&client, attach, present);
    assert(activated == 1 && pools == 1 && frames == 1 && requested && client.fullscreen);
    assert(md_format("text/plain;charset=UTF-8") == MD_TEXT && md_format("text/uri-list") == MD_FILES);
    assert(md_format("application/x-executable") == MD_NONE && md_format("image/png") == MD_PNG);
    md_drop(&client, MD_TEXT, 3, writer, dropped);
    expect(server.socket, MD_DROP, MD_TEXT, 3, 3);
    int data[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, data) == 0);
    publish(server.socket, data[1], MD_DROP_FD);
    close(data[1]);
    md_receive(&client, attach, present);
    char content[4];
    assert(read(data[0], content, sizeof(content)) == 3 && !memcmp(content, "abc", 3));
    assert(read(data[0], content, sizeof(content)) == 0 && !drops);
    close(data[0]);
    md_send(&server, MD_DROP_RESULT, 1, 0, 0);
    md_receive(&client, attach, present);
    assert(drops == 1 && !client.failed);
    md_drop(&client, MD_FILES, 0, writer, dropped);
    expect(server.socket, MD_DROP, MD_FILES, 0, 3);
    md_send(&server, MD_DROP_RESULT, 0, 0, 0);
    md_receive(&client, attach, present);
    assert(!drops && !client.failed && !client.drop_fd && !client.drop_result);
    md_send(&server, MD_FRAME, 2, 1, 0);
    md_receive(&client, attach, present);
    assert(client.failed && frames == 1);
    close(client.socket);
    close(server.socket);
    return 0;
}
