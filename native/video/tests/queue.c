#define _GNU_SOURCE
#include "../protocol.h"
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

int main(int argc, char **argv) {
    assert(argc == 3);
    int render = open(argv[1], O_RDWR | O_CLOEXEC);
    assert(render >= 0);
    struct md_video_catalog catalog;
    if (!strcmp(argv[2], "none")) {
        assert(!md_video_device(render));
        assert(md_video_query(render, &catalog) < 0 && errno == ENOTTY);
    } else if (!strcmp(argv[2], "foreign")) {
        assert(md_video_device(render));
        assert(md_video_query(render, &catalog) < 0);
        assert(errno == EACCES || errno == EPERM);
    } else if (!strcmp(argv[2], "missing")) {
        assert(md_video_device(render));
        assert(md_video_query(render, &catalog) < 0 && errno == ECONNREFUSED);
    } else {
        assert(!strcmp(argv[2], "live") && md_video_device(render));
        struct shroot_render_request req = { SHROOT_RENDER_COMMANDS, 0, sizeof(struct md_commands), 0 };
        int queue = ioctl(render, SHROOT_RENDER_ALLOC, &req);
        assert(queue >= 0);
        int file = open(argv[0], O_RDONLY | O_CLOEXEC);
        assert(file >= 0);
        struct shroot_render_attachment surface = { file, 0, 4096 };
        assert(ioctl(queue, SHROOT_RENDER_ATTACH, &surface) < 0 && errno == EINVAL);
        assert(!close(file) && !close(queue));
        for (int i = 0; i < 32; i++) {
            assert(!md_video_query(render, &catalog));
            struct md_video_limits bounds = catalog.profiles[MD_VP9];
            assert(bounds.min_width && bounds.min_width <= bounds.max_width);
            assert(bounds.min_height && bounds.min_height <= bounds.max_height);
            assert(!md_video_open(render, MD_VP9, bounds.max_width + 2, bounds.min_height));
            if (bounds.min_width > 2)
                assert(!md_video_open(render, MD_VP9, 2, bounds.min_height));
        }
    }
    assert(!close(render));
    printf("PASS %s\n", argv[2]);
    return 0;
}
