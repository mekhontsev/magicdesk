#pragma once

#include <stddef.h>
#include <stdint.h>

// Android RGBA to native-endian XRGB8888. Ignore allocator padding and
// composite as opaque; neither X11 nor Wayland needs a second conversion.
static inline void md_window_pixels(uint32_t *restrict dst, const uint32_t *restrict src,
        size_t width, size_t height, size_t stride) {
    for (size_t y = 0; y < height; y++) {
        for (size_t x = 0; x < width; x++)
            dst[x] = (__builtin_bswap32(src[x]) >> 8) | 0xff000000u;
        dst += width;
        src += stride;
    }
}
