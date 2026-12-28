#include "../planes.h"
#include <assert.h>
#include <stdio.h>

static void check(struct md_frame frame) {
    enum { W = 4, H = 4, PITCH = 8 };
    uint8_t pixels[PITCH * 6];
    assert(md_frame_valid(&frame, W, H));
    memset(pixels, 0xcc, sizeof(pixels));
    md_copy_nv12(&frame, W, H, pixels, pixels + PITCH * H, PITCH);
    for (unsigned row = 0; row < 6; ++row)
        for (unsigned col = 0; col < PITCH; ++col)
            assert(pixels[row * PITCH + col] == (col < W ? row * W + col : 0xcc));

    for (int p = 0; p < 3; ++p) {
        struct md_frame bad = frame;
        unsigned step = bad.planes[p].step;
        bad.planes[p].bytes = (p ? 1 : 3) * bad.planes[p].stride + (p ? 1 : 3) * step;
        assert(!md_frame_valid(&bad, W, H));
        bad = frame;
        bad.planes[p].stride = 1;
        assert(!md_frame_valid(&bad, W, H));
        bad = frame;
        bad.planes[p].step = 0;
        assert(!md_frame_valid(&bad, W, H));
    }
}

int main(void) {
    const uint8_t y[] = {0,1,2,3,99, 4,5,6,7,99, 8,9,10,11,99, 12,13,14,15};
    const uint8_t u[] = {16,18,99,20,22}, v[] = {17,19,21,23};
    const uint8_t uv[] = {16,17,18,19,99,99,20,21,22,23};
    const uint8_t vu[] = {17,16,19,18,99,99,21,20,23,22};
    struct md_frame frame = { .planes = {
        {y, sizeof(y), 5, 1}, {u, sizeof(u), 3, 1}, {v, sizeof(v), 2, 1}
    }};
    check(frame);
    // Each plane ends at the last sample, not the final row's padding.
    frame.planes[1] = (struct md_plane){uv, 9, 6, 2};
    frame.planes[2] = (struct md_plane){uv + 1, 9, 6, 2};
    check(frame);
    struct md_frame overlap = frame;
    overlap.planes[1].stride = overlap.planes[2].stride = 3;
    assert(!md_frame_valid(&overlap, 4, 4));
    frame.planes[1].data = vu + 1;
    frame.planes[2].data = vu;
    check(frame);
    overlap = frame;
    overlap.planes[1].stride = overlap.planes[2].stride = 3;
    assert(!md_frame_valid(&overlap, 4, 4));
    frame.planes[1].data = NULL;
    assert(!md_frame_valid(&frame, 4, 4));
    puts("PASS planar, interleaved UV/VU, plane bounds and padding");
}
