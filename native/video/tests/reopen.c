#define _GNU_SOURCE
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <seccomp.h>
#include <stdio.h>
#include <unistd.h>
#include <va/va.h>
#include <va/va_drm.h>

static void initialize(int fd) {
    VADisplay display = vaGetDisplayDRM(fd);
    assert(display);
    int major, minor;
    assert(vaInitialize(display, &major, &minor) == VA_STATUS_SUCCESS);
    VAConfigID config;
    assert(vaCreateConfig(display, VAProfileVP9Profile0, VAEntrypointVLD, NULL, 0,
                          &config) == VA_STATUS_SUCCESS);
    assert(vaDestroyConfig(display, config) == VA_STATUS_SUCCESS);
    assert(vaTerminate(display) == VA_STATUS_SUCCESS);
}

int main(int argc, char **argv) {
    assert(argc == 2);
    int fd = open(argv[1], O_RDWR | O_CLOEXEC);
    int other = open("/dev/null", O_RDWR | O_CLOEXEC);
    assert(fd >= 0 && other >= 0);
    initialize(fd);

    // A client probes profiles before restricting file access, then creates
    // a fresh display using the same open device when playback starts.
    scmp_filter_ctx filter = seccomp_init(SCMP_ACT_ALLOW);
    assert(filter);
    const int deny[] = {
        SCMP_SYS(open), SCMP_SYS(openat), SCMP_SYS(openat2),
        SCMP_SYS(access), SCMP_SYS(faccessat), SCMP_SYS(faccessat2)
    };
    for (size_t i = 0; i < sizeof(deny) / sizeof(*deny); ++i)
        if (deny[i] >= 0)
            assert(!seccomp_rule_add(filter, SCMP_ACT_ERRNO(EACCES), deny[i], 0));
    assert(!seccomp_load(filter));
    seccomp_release(filter);
    assert(open(argv[1], O_RDWR) == -1 && errno == EACCES);
    assert(access(argv[1], F_OK) == -1 && errno == EACCES);
    initialize(fd);
    assert(dup2(other, fd) == fd);
    assert(!vaGetDisplayDRM(fd));
    assert(!close(other) && !close(fd));
    puts("PASS reinitialize on retained render FD, reject reused FD");
}
