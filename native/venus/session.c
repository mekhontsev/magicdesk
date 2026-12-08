#define _GNU_SOURCE 1
#include <errno.h>
#include <limits.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <vulkan/vulkan.h>
#include "vtest_server.h"

static uid_t allowed_uid;

int md_venus_listen(const char *name) {
    struct sockaddr_un address = {.sun_family = AF_UNIX};
    size_t n = strlen(name);
    if (!n || n >= sizeof(address.sun_path)) { errno = EINVAL; return -1; }
    memcpy(address.sun_path + 1, name, n);
    int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    if (bind(fd, (void *)&address, offsetof(struct sockaddr_un, sun_path) + 1 + n)
            || listen(fd, 16)) {
        int e = errno; close(fd); errno = e; return -1;
    }
    puts("READY"); fflush(stdout);
    return fd;
}

static int peer_is(int fd, uid_t uid) {
    struct ucred peer;
    socklen_t len = sizeof(peer);
    return !getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &peer, &len) && len == sizeof(peer) && peer.uid == uid;
}

int md_venus_accept(int listener) {
    int control = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
    if (control < 0) return -1;
    int client = -1;
    struct timeval timeout = {.tv_sec = 2};
    if (peer_is(control, getuid()) && !setsockopt(control, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout))) {
        char tag;
        struct iovec iov = {&tag, sizeof(tag)};
        union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } data;
        struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = data.bytes,
                             .msg_controllen = sizeof(data.bytes)};
        ssize_t n = recvmsg(control, &msg, MSG_CMSG_CLOEXEC);
        for (struct cmsghdr *c = n < 0 ? NULL : CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
            if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
            size_t count = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
            for (size_t i = 0; i < count; ++i) {
                int fd; memcpy(&fd, CMSG_DATA(c) + i * sizeof(fd), sizeof(fd));
                if (n == 1 && tag == 1 && !(msg.msg_flags & (MSG_CTRUNC | MSG_TRUNC)) && count == 1
                        && client < 0 && fd < FD_SETSIZE && peer_is(fd, allowed_uid)) client = fd;
                else close(fd);
            }
        }
    }
    close(control);
    return client;
}

static int host_device(void) {
    const VkInstanceCreateInfo create = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    VkInstance instance;
    VkResult result = vkCreateInstance(&create, NULL, &instance);
    if (result != VK_SUCCESS) {
        fprintf(stderr, "Android vkCreateInstance: %d\n", result); return 1;
    }
    uint32_t count = 1;
    VkPhysicalDevice device;
    result = vkEnumeratePhysicalDevices(instance, &count, &device);
    int found = (result == VK_SUCCESS || result == VK_INCOMPLETE) && count;
    if (found) {
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(device, &props);
        printf("HOST %.*s (vendor 0x%x, device 0x%x)\n", VK_MAX_PHYSICAL_DEVICE_NAME_SIZE,
                props.deviceName, props.vendorID, props.deviceID);
    } else fprintf(stderr, "No Android Vulkan device (result %d)\n", result);
    vkDestroyInstance(instance, NULL);
    return !found;
}

int main(int argc, char **argv) {
    if (argc != 3 || !*argv[2]) return 2;
    char *end;
    errno = 0;
    unsigned long uid = strtoul(argv[2], &end, 10);
    if (errno || *end || uid > UINT_MAX) return 2;
    allowed_uid = (uid_t)uid;
    if (host_device()) return 1;
    char *args[] = {argv[0], "--no-fork", "--multi-clients", "--venus",
                    "--no-virgl", "--socket-path", argv[1], NULL};
    return vtest_main(7, args);
}
