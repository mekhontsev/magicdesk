#define _GNU_SOURCE
#include "../protocol.h"
#include <assert.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

/* Independent of VA and presentation. Input: little-endian VP9 IVF, one
 * access unit per record. Check visibility after releasing the render FD. */

static double seconds(clockid_t id) {
    struct timespec now;
    assert(!clock_gettime(id, &now));
    return now.tv_sec + now.tv_nsec * 1e-9;
}

int main(int argc, char **argv) {
    assert(argc == 3);
    FILE *file = fopen(argv[2], "rb");
    assert(file);
    uint8_t header[32];
    assert(fread(header, 1, sizeof(header), file) == sizeof(header));
    assert(!memcmp(header, "DKIF\0\0\x20\0VP90", 12));
    unsigned w = header[12] + 256u * header[13], h = header[14] + 256u * header[15];
    assert(md_video_size(w, h));
    int render = open(argv[1], O_RDWR | O_CLOEXEC);
    assert(render >= 0 && md_video_device(render));
    struct md_video_catalog catalog;
    assert(!md_video_query(render, &catalog));
    struct md_video_limits limits = catalog.profiles[MD_VP9];
    assert(w >= limits.min_width && h >= limits.min_height &&
           w <= limits.max_width && h <= limits.max_height);
    int surface = md_video_allocate(render, w, h);
    assert(surface >= 0);
    struct md_video *video = md_video_open(render, MD_VP9, w, h);
    assert(video);
    close(render);
    const uint8_t *pixels = mmap(NULL, md_bytes(w, h), PROT_READ, MAP_SHARED, surface, 0);
    assert(pixels != MAP_FAILED);
    unsigned frames = 0, changes = 0, previous = 0, checksum = 0;
    double wall = seconds(CLOCK_MONOTONIC), cpu = seconds(CLOCK_PROCESS_CPUTIME_ID);
    uint32_t record[3];
    size_t bytes;
    while ((bytes = fread(record, 1, sizeof(record), file))) {
        assert(bytes == sizeof(record) && record[0] && record[0] <= MD_PACKET_MAX);
        assert(fread(md_video_packet(video), 1, record[0], file) == record[0]);
        assert(!md_video_submit(video, 0, record[0], frames ? -1 : surface));
        assert(!md_video_packet(video));
        assert(md_video_submit(video, 0, record[0], -1) < 0);
        int busy = md_video_result(video, 0);
        assert(busy == 0 || busy == 1);
        if (busy) assert(!md_video_result(video, 1));
        assert(md_video_packet(video));
        struct dma_buf_sync sync = { .flags = DMA_BUF_SYNC_READ | DMA_BUF_SYNC_START };
        assert(!ioctl(surface, DMA_BUF_IOCTL_SYNC, &sync));
        unsigned sample = 0;
        for (unsigned y = 0; y < h; y += 17)
            for (unsigned x = 0; x < w; x += 17)
                sample = sample * 33 + pixels[y * md_pitch(w) + x];
        sync.flags = DMA_BUF_SYNC_READ | DMA_BUF_SYNC_END;
        assert(!ioctl(surface, DMA_BUF_IOCTL_SYNC, &sync));
        changes += frames && previous != sample;
        previous = sample;
        checksum = checksum * 33 + sample;
        frames++;
    }
    assert(!ferror(file) && frames);
    printf("%ux%u frames=%u changes=%u checksum=%08x wall=%.3f client_cpu=%.3f\n",
           w, h, frames, changes, checksum, seconds(CLOCK_MONOTONIC) - wall,
           seconds(CLOCK_PROCESS_CPUTIME_ID) - cpu);
    md_video_close(video);
    assert(!munmap((void *)pixels, md_bytes(w, h)));
    close(surface);
    fclose(file);
    return 0;
}
