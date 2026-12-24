#include "wayland_renderer.h"
#include <assert.h>
#include <drm_fourcc.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wlr/render/allocator.h>
#include <wlr/render/drm_format_set.h>
#include <wlr/render/interface.h>
#include <wlr/render/pass.h>
#include <wlr/render/pixman.h>

static void render(struct wlr_renderer *renderer, struct wlr_buffer *target, unsigned transform, bool blend) {
    const uint32_t pixels[4] = {0xffee1122, 0xff22dd33, 0xff4433cc, 0xffbb9977};
    struct wlr_texture *texture = wlr_texture_from_pixels(renderer, DRM_FORMAT_ARGB8888, 8, 2, 2, pixels);
    assert(texture);
    struct wlr_render_pass *pass = wlr_renderer_begin_buffer_pass(renderer, target, NULL);
    assert(pass);
    wlr_render_pass_add_rect(pass, &(struct wlr_render_rect_options){
        .color = {.2f, .1f, .3f, .5f}, .blend_mode = WLR_RENDER_BLEND_MODE_NONE});
    pixman_region32_t clip;
    pixman_region32_init_rect(&clip, 2, 1, 11, 9);
    float alpha = blend ? .5f : 1;
    wlr_render_pass_add_texture(pass, &(struct wlr_render_texture_options){
        .texture = texture, .dst_box = {0, 0, 16, 12}, .clip = &clip, .transform = transform, .alpha = &alpha,
        .filter_mode = WLR_SCALE_FILTER_NEAREST, .blend_mode = blend ? WLR_RENDER_BLEND_MODE_PREMULTIPLIED : WLR_RENDER_BLEND_MODE_NONE});
    pixman_region32_fini(&clip);
    assert(wlr_render_pass_submit(pass));
    wlr_texture_destroy(texture);
}
static void update_damage(struct wlr_renderer *renderer, struct wlr_buffer *target, struct wlr_buffer *source) {
    uint32_t expected[12][16] = {{0}}, actual[12][16];
    struct wlr_texture *texture = wlr_texture_from_pixels(renderer, DRM_FORMAT_ABGR8888, sizeof(expected[0]),
        16, 12, expected);
    assert(texture);
    MdgDevice *device = mdw_renderer_device(renderer);
    for (unsigned step = 0; step < 4; ++step) {
        pixman_region32_t damage;
        pixman_region32_init(&damage);
        if (step == 0 || step == 3) {
            assert(pixman_region32_union_rect(&damage, &damage, 3, 1, 4, 2));
            assert(pixman_region32_union_rect(&damage, &damage, 14, 9, 2, 3));
        } else if (step == 2) {
            assert(pixman_region32_union_rect(&damage, &damage, 0, 0, 16, 12));
        }
        void *data; uint32_t drm; size_t stride;
        assert(wlr_buffer_begin_data_ptr_access(source, WLR_BUFFER_DATA_PTR_ACCESS_WRITE, &data, &drm, &stride));
        assert(drm == DRM_FORMAT_ABGR8888);
        for (int y = 0; y < 12; ++y) for (int x = 0; x < 16; ++x) {
            uint32_t pixel = 0xff000000u | (step + 1) << 16 | y << 8 | x;
            ((uint32_t *)((uint8_t *)data + y * stride))[x] = pixel;
            if (pixman_region32_contains_point(&damage, x, y, NULL)) expected[y][x] = pixel;
        }
        wlr_buffer_end_data_ptr_access(source);
        MdgStats before = mdg_device_stats(device);
        assert(wlr_texture_update_from_buffer(texture, source, &damage));
        pixman_region32_fini(&damage);
        struct wlr_render_pass *pass = wlr_renderer_begin_buffer_pass(renderer, target, NULL);
        assert(pass);
        wlr_render_pass_add_texture(pass, &(struct wlr_render_texture_options){.texture = texture,
            .filter_mode = WLR_SCALE_FILTER_NEAREST, .blend_mode = WLR_RENDER_BLEND_MODE_NONE});
        assert(wlr_render_pass_submit(pass));
        MdgStats after = mdg_device_stats(device);
        if (after.gpu_frames != before.gpu_frames) {
            size_t bytes = step == 1 ? 0 : step == 3 ? (4 * 2 + 2 * 3) * 4 : sizeof(expected);
            assert(after.cpu_upload_bytes - before.cpu_upload_bytes == bytes);
        }
        assert(mdg_image_read(mdw_buffer_image(target), actual, sizeof(actual[0])));
        assert(memcmp(expected, actual, sizeof(expected)) == 0);
    }
    wlr_texture_destroy(texture);
}
int main(int argc, char **argv) {
    bool software = argc > 1 && !strcmp(argv[1], "--software");
    struct wlr_renderer *renderer = mdw_renderer_create(software), *reference = wlr_pixman_renderer_create();
    assert(renderer && reference);
    if (software) assert(!mdg_device_gpu(mdw_renderer_device(renderer)));
    struct wlr_allocator *allocator = mdw_allocator_create(renderer);
    assert(allocator);
    const struct wlr_drm_format_set *formats = mdw_renderer_target_formats(renderer);
    const struct wlr_drm_format *format = wlr_drm_format_set_get(formats, DRM_FORMAT_ABGR8888);
    assert(format);
    struct wlr_buffer *actual = wlr_allocator_create_buffer(allocator, 16, 12, format);
    struct wlr_buffer *expected = wlr_allocator_create_buffer(allocator, 16, 12, format);
    assert(actual && expected);
    update_damage(renderer, actual, expected);
    for (unsigned transform = 0; transform < 8; ++transform) for (unsigned blend = 0; blend < 2; ++blend) {
        render(reference, expected, transform, blend);
        render(renderer, actual, transform, blend);
        uint8_t a[16 * 12 * 4], e[sizeof(a)];
        assert(mdg_image_read(mdw_buffer_image(actual), a, 16 * 4));
        assert(mdg_image_read(mdw_buffer_image(expected), e, 16 * 4));
        for (unsigned i = 0; i < sizeof(a); ++i) if (abs((int)a[i] - e[i]) > 2) {
            fprintf(stderr, "transform=%u blend=%u pixel=%u,%u channel=%u actual=%u expected=%u\n",
                transform, blend, i / 4 % 16, i / 64, i % 4, a[i], e[i]);
            abort();
        }
        mdg_device_collect(mdw_renderer_device(renderer));
    }
    wlr_buffer_drop(actual); wlr_buffer_drop(expected);
    wlr_renderer_destroy(reference); wlr_allocator_destroy(allocator); wlr_renderer_destroy(renderer);
    puts("renderer matches wlroots transforms, clipping, colors and blending");
}
