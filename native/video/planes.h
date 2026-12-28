#pragma once

#include <stdint.h>
#include <string.h>

struct md_plane {
    const uint8_t *data;
    size_t bytes;
    int stride, step;
};

struct md_frame { struct md_plane planes[3]; };

static inline int md_frame_valid(const struct md_frame *frame, unsigned w, unsigned h) {
    if (!w || !h || ((w | h) & 1)) return 0;
    for (unsigned i = 0; i < 3; ++i) {
        const struct md_plane *p = frame->planes + i;
        if (!p->data || p->stride < 1 || (p->step != 1 && !(i && p->step == 2))) return 0;
        size_t row = ((i ? w / 2 : w) - 1) * (size_t)p->step + 1;
        size_t rows = i ? h / 2 : h;
        if (row > (size_t)p->stride || (rows - 1) * p->stride + row > p->bytes) return 0;
    }
    // For interleaved chroma the last sample of the second plane must
    // not overlap the first sample of the next row.
    const struct md_plane *u = &frame->planes[1], *v = &frame->planes[2];
    if (u->step == 2 && v->step == 2 && u->stride == v->stride &&
        (u->data + 1 == v->data || v->data + 1 == u->data) && (unsigned)u->stride < w) return 0;
    return 1;
}

static inline void md_copy_rows(uint8_t *dst, unsigned pitch, const struct md_plane *p,
                                unsigned width, unsigned rows) {
    if (width == pitch && pitch == (unsigned)p->stride) {
        memcpy(dst, p->data, (size_t)width * rows);
        return;
    }
    for (size_t row = 0; row < rows; ++row)
        memcpy(dst + row * pitch, p->data + row * p->stride, width);
}

// The image remains acquired for this copy. A YUV_420_888 plane descriptor
// covers samples, not necessarily the final row of padding.
static inline void md_copy_nv12(const struct md_frame *frame, unsigned w, unsigned h,
                                uint8_t *y, uint8_t *uv, unsigned pitch) {
    const struct md_plane *u = &frame->planes[1], *v = &frame->planes[2];
    md_copy_rows(y, pitch, &frame->planes[0], w, h);
    if (u->step == 2 && v->step == 2 && v->stride == u->stride && v->data == u->data + 1) {
        md_copy_rows(uv, pitch, u, w, h / 2);
        return;
    }
    for (size_t row = 0; row < h / 2; ++row) {
        const uint8_t *src_u = u->data + row * u->stride;
        const uint8_t *src_v = v->data + row * v->stride;
        for (size_t x = 0; x < w / 2; ++x) {
            uv[2*x] = src_u[x * u->step];
            uv[2*x + 1] = src_v[x * v->step];
        }
        uv += pitch;
    }
}
