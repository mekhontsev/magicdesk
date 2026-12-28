#define _GNU_SOURCE
#include "protocol.h"
#include <errno.h>
#include <fcntl.h>
#include <linux/futex.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>
#include <drm.h>

struct md_video {
    int fd;
    unsigned bytes, type;
    struct md_commands *commands;
    struct timespec deadline;
    uint32_t pending;
#ifdef MD_VIDEO_TIMING
    uint64_t frames, submit_ns, start_ns, total_ns;
#endif
};

#ifdef MD_VIDEO_TIMING
static uint64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}
#endif

static int submit(struct md_video *v, uint32_t command) {
    if (v->pending || clock_gettime(CLOCK_MONOTONIC, &v->deadline)) return -1;
    v->deadline.tv_sec += 5;
    v->pending = command;
    uint32_t *state = &v->commands->state;
    __atomic_store_n(state, command, __ATOMIC_RELEASE);
#ifdef MD_VIDEO_TIMING
    v->start_ns = now_ns();
#endif
    if (ioctl(v->fd, SHROOT_RENDER_SUBMIT_QUEUE, 0)) return -1;
#ifdef MD_VIDEO_TIMING
    if (command == MD_DECODE) v->submit_ns += now_ns() - v->start_ns;
#endif
    return 0;
}

int md_video_result(struct md_video *v, int wait) {
    uint32_t *state = &v->commands->state;
    if (!v->pending) return -1;
    for (;;) {
        uint32_t status = __atomic_load_n(state, __ATOMIC_ACQUIRE);
        if (status == MD_OK) break;
        if (status != v->pending) return -1;
        if (!wait) {
            struct timespec now;
            if (clock_gettime(CLOCK_MONOTONIC, &now)) return -1;
            return now.tv_sec < v->deadline.tv_sec ||
                   (now.tv_sec == v->deadline.tv_sec && now.tv_nsec < v->deadline.tv_nsec) ? 1 : -1;
        }
        if (syscall(SYS_futex, state, FUTEX_WAIT_BITSET, v->pending, &v->deadline, NULL,
                    FUTEX_BITSET_MATCH_ANY) && errno != EINTR && errno != EAGAIN) return -1;
    }
#ifdef MD_VIDEO_TIMING
    if (v->pending == MD_DECODE) {
        v->frames++;
        v->total_ns += now_ns() - v->start_ns;
    }
#endif
    v->pending = 0;
    return 0;
}

static int exchange(struct md_video *v, uint32_t command) {
    return submit(v, command) ? -1 : md_video_result(v, 1);
}

void md_video_close(struct md_video *v) {
    if (!v) return;
#ifdef MD_VIDEO_TIMING
    if (v->frames) fprintf(stderr, "video: %llu frames, submit %.1f us, observed completion %.1f us\n",
        (unsigned long long)v->frames, v->submit_ns / 1000.0 / v->frames,
        v->total_ns / 1000.0 / v->frames);
#endif
    if (v->fd >= 0) close(v->fd);
    if (v->commands != MAP_FAILED) munmap(v->commands, sizeof(*v->commands));
    free(v);
}

int md_video_device(int fd) {
    char name[sizeof("shroot")];
    struct drm_version v = { .name = name, .name_len = sizeof(name) };
    return !ioctl(fd, DRM_IOCTL_VERSION, &v) && v.name_len == sizeof(name) - 1 &&
           !memcmp(name, "shroot", sizeof(name) - 1) && v.version_major == 1 && v.version_minor >= 1;
}

int md_video_allocate(int render, unsigned width, unsigned height) {
    struct shroot_render_request r = { SHROOT_RENDER_SURFACE, 0, md_bytes(width, height), 0 };
    return ioctl(render, SHROOT_RENDER_ALLOC, &r);
}

static struct md_video *queue_open(int render) {
    struct md_video *v = calloc(1, sizeof(*v));
    if (!v) return NULL;
    v->commands = MAP_FAILED;
    struct shroot_render_request req = { SHROOT_RENDER_COMMANDS, 0, sizeof(*v->commands), 0 };
    v->fd = ioctl(render, SHROOT_RENDER_ALLOC, &req);
    if (v->fd < 0) goto fail;
    v->commands = mmap(NULL, req.bytes, PROT_READ | PROT_WRITE, MAP_SHARED, v->fd, 0);
    if (v->commands == MAP_FAILED) goto fail;
    v->commands->abi = MD_VIDEO_ABI;
    return v;
fail:
#ifdef MD_VIDEO_TIMING
    perror("video: creating render queue");
#endif
    md_video_close(v);
    return NULL;
}

int md_video_query(int render, struct md_video_catalog *catalog) {
    struct md_video *v = queue_open(render);
    if (!v) return -1;
    int status = exchange(v, MD_QUERY);
    if (!status) *catalog = v->commands->catalog;
    md_video_close(v);
    return status;
}

struct md_video *md_video_open(int render, unsigned type, unsigned width, unsigned height) {
    if (type >= MD_PROFILES || !md_video_size(width, height)) return NULL;
    struct md_video *v = queue_open(render);
    if (!v) return NULL;
    v->bytes = md_bytes(width, height);
    v->type = type;
    v->commands->config = (struct md_video_config){ type, width, height };
    if (!exchange(v, MD_INIT)) return v;
    md_video_close(v);
    return NULL;
}

/* VA expects even a non-displayed reference to have a readable surface.
 * Materialize it with show_existing_frame in the same VP9 superframe.
 * The second frame changes no reference slots and is not sent to the player. */
static unsigned vp9_packet(uint8_t *p, unsigned n) {
    if (!n || (p[0] & 0xf0) != 0x80) return 0;
    if (p[0] & (8 | 2)) return n; /* show_existing_frame or show_frame */
    if (n < 3 || n > MD_PACKET_MAX - 9) return 0;
    unsigned refresh = 0xff; /* key frame */
    if (p[0] & 4) {
        unsigned offset = 1;
        if (p[1] & 0x80) offset += 3; /* intra-only sync code */
        if (n < offset + 2) return 0;
        unsigned skip = (p[0] & 1) ? 1 : 3; /* intra_only, optional reset_frame_context */
        refresh = (((p[offset] << 8) | p[offset + 1]) >> (8 - skip)) & 0xff;
    }
    if (!refresh) return 0;
    p[n] = 0x88 | __builtin_ctz(refresh);
    /* Two frames, three little-endian bytes per size. */
    p[n + 1] = p[n + 8] = 0xd1;
    for (unsigned i = 0; i < 3; ++i) {
        p[n + 2 + i] = n >> (8 * i);
        p[n + 5 + i] = i == 0;
    }
    return n + 9;
}

uint8_t *md_video_packet(struct md_video *v) { return v->pending ? NULL : v->commands->data; }

int md_video_reference(struct md_video *v, unsigned bytes) {
    if (v->pending || v->type != MD_AV1 || !bytes || bytes > MD_PACKET_MAX) return -1;
    v->commands->picture = (struct md_picture){ bytes, 0 };
    return exchange(v, MD_REFERENCE);
}

int md_video_submit(struct md_video *v, unsigned slot, unsigned bytes, int attach_fd) {
    if (v->pending || !bytes || bytes > MD_PACKET_MAX || slot >= MD_SURFACES) return -1;
    if (attach_fd >= 0) {
        struct shroot_render_attachment attr = { attach_fd, slot, v->bytes };
        if (ioctl(v->fd, SHROOT_RENDER_ATTACH, &attr)) {
#ifdef MD_VIDEO_TIMING
            perror("video: attaching DMA-BUF");
#endif
            return -1;
        }
    }
    struct md_commands *q = v->commands;
    if (v->type == MD_VP9) bytes = vp9_packet(q->data, bytes);
    if (!bytes) return -1;
    q->picture = (struct md_picture){ bytes, slot };
    return submit(v, MD_DECODE);
}
