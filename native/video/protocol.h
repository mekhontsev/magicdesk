#pragma once

#include "shroot_render.h"
#include <stdint.h>

enum { MD_SURFACES = 32, MD_PACKET_MAX = 8 * 1024 * 1024, MD_VIDEO_ABI = 2 };
enum { MD_VP9, MD_AVC_BASELINE, MD_AVC_MAIN, MD_AVC_HIGH, MD_HEVC_MAIN, MD_AV1, MD_PROFILES };
enum { MD_INIT = 1, MD_DECODE, MD_OK, MD_FAILED, MD_QUERY, MD_REFERENCE };
struct md_video_config { uint32_t type, width, height; };
struct md_video_limits { uint32_t min_width, min_height, max_width, max_height; };
struct md_video_catalog { struct md_video_limits profiles[8]; };
struct md_picture { uint32_t size, slot; };

/* One producer, one consumer. Release/acquire on state transfers ownership
 * of the command and the selected surface. The next submit follows completion. */
struct md_commands {
    uint32_t state, abi;
    struct md_video_config config;
    struct md_picture picture;
    struct md_video_catalog catalog;
    uint8_t data[MD_PACKET_MAX];
};

#ifdef __cplusplus
extern "C" {
#endif
struct md_video;
int md_video_device(int render);
int md_video_query(int render, struct md_video_catalog *catalog);
int md_video_allocate(int render, unsigned width, unsigned height);
struct md_video *md_video_open(int render, unsigned type, unsigned width, unsigned height);
void md_video_close(struct md_video *video);
uint8_t *md_video_packet(struct md_video *video);
/* Submission lends the packet and surface to the provider until result
 * returns 0. A poll returns 1 while busy. A negative result closes the queue
 * to further use; the caller must release it. */
int md_video_submit(struct md_video *video, unsigned slot, unsigned bytes, int attach_fd);
int md_video_result(struct md_video *video, int wait);
int md_video_reference(struct md_video *video, unsigned bytes);
#ifdef __cplusplus
}
#endif

static inline int md_video_size(unsigned w, unsigned h) {
    return w >= 2 && h >= 2 && w <= 4096 && h <= 4096 &&
           w * h <= 4096 * 2304 && !((w | h) & 1);
}

static inline int md_video_profile_size(const struct md_video_limits *limits, unsigned w, unsigned h) {
    return md_video_size(w, h) && w >= limits->min_width && w <= limits->max_width &&
           h >= limits->min_height && h <= limits->max_height;
}

static inline unsigned md_pitch(unsigned width) { return (width + 127u) & ~127u; }
static inline unsigned md_uv_offset(unsigned w, unsigned h) {
    return md_pitch(w) * ((h + 31u) & ~31u);
}
static inline unsigned md_bytes(unsigned w, unsigned h) {
    return md_uv_offset(w, h) * 3 / 2;
}
