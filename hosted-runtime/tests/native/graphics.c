#include "graphics.h"
#include "graphics_internal.h"
#include <assert.h>
#include <limits.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <poll.h>
#include <fcntl.h>
#include <unistd.h>
#if defined(__ANDROID__) && !defined(MDG_PORTABLE_TEST)
#include <android/hardware_buffer.h>
#endif

#ifdef MDG_TEST_VULKAN_ENTRY
static unsigned vulkan_entries;
bool __real_mdg_vk_create(MdgDevice *device);
bool __wrap_mdg_vk_create(MdgDevice *device) {
    ++vulkan_entries;
    return __real_mdg_vk_create(device);
}
#endif

static void expect(const uint8_t *pixels, unsigned x, unsigned y, unsigned stride,
        unsigned red, unsigned green, unsigned blue, unsigned alpha) {
    const uint8_t *p = pixels + y * stride + x * 4;
    unsigned expected[] = {red, green, blue, alpha};
    for (unsigned i = 0; i < 4; ++i) {
        if (abs((int)p[i] - (int)expected[i]) > 1) {
            fprintf(stderr, "pixel %u,%u: %u,%u,%u,%u expected %u,%u,%u,%u\n",
                x, y, p[0], p[1], p[2], p[3], red, green, blue, alpha);
            assert(false);
        }
    }
}

static void await_readback(MdgReadback *readback) {
    for (unsigned attempt = 0; attempt < 8; ++attempt) {
        int fd;
        MdgReadbackStatus status = mdg_readback_poll(readback, &fd);
        if (status == MDG_READBACK_READY) { assert(fd == -1); return; }
        assert(status == MDG_READBACK_PENDING && fd >= 0);
        struct pollfd event = {.fd = fd, .events = POLLIN};
        // EVENT_WAIT: fixture fence completion; an expired bound fails the test.
        assert(poll(&event, 1, 5000) == 1 && event.revents == POLLIN);
        close(fd);
    }
    assert(false);
}

static MdgPass *sample(MdgDevice *device, MdgImage *target, MdgImage *image, bool swap) {
    MdgPass *pass = mdg_pass_begin(device, target, (float[]){0,0,0,0}, false);
    MdgDraw draw = {.image = image, .source = {0,0,8,8}, .destination = {0,0,8,8},
        .clip = {0,0,8,8}, .opacity = 1, .swap_red_blue = swap};
    assert(pass && mdg_pass_draw(pass, &draw) && mdg_pass_draw(pass, &draw));
    return pass;
}

static void check_upload(MdgDevice *device, MdgPass *pass, uint64_t bytes, bool require_gpu) {
    MdgStats before = mdg_device_stats(device);
    assert(mdg_pass_submit_and_wait(pass));
    MdgStats after = mdg_device_stats(device);
    if (require_gpu) assert(after.gpu_frames == before.gpu_frames + 1);
    if (after.gpu_frames != before.gpu_frames)
        assert(after.cpu_upload_bytes - before.cpu_upload_bytes == bytes);
}

static void check_updates(MdgDevice *device, MdgImage *target, bool require_gpu) {
    uint8_t rows[8][36] = {0}, pixels[256];
    rows[2][4] = 45; rows[2][6] = 129; rows[2][7] = 201;
    MdgImage *image = mdg_image_snapshot(device, 8, 8, 36, MDG_BGRA, rows);
    assert(image);
    memset(rows, 0, sizeof(rows));
    check_upload(device, sample(device, target, image, false), 256, require_gpu);
    assert(mdg_image_read(target, pixels, 32));
    expect(pixels, 1, 2, 32, 129, 0, 45, 201);
    check_upload(device, sample(device, target, image, true), 0, require_gpu);
    assert(mdg_image_read(target, pixels, 32));
    expect(pixels, 1, 2, 32, 45, 0, 129, 201);
    assert(!mdg_image_update(image, 31, rows, (MdgClip){0,0,1,1}));
    assert(!mdg_image_update(image, 36, rows, (MdgClip){1,2,INT_MAX,1}));
    assert(!mdg_image_update(image, 36, rows, (MdgClip){0,-1,1,1}));
    rows[0][2] = 76; rows[0][3] = 255;
    assert(mdg_image_update(image, 36, rows, (MdgClip){0,0,1,1}));
    int channel[2], fd = -1;
    assert(pipe(channel) == 0);
    mdg_image_set_fence(image, channel[0]);
    MdgPass *pass = sample(device, target, image, false);
    assert(mdg_pass_submit(pass, &fd) == MDG_SUBMIT_DEFERRED && fd >= 0);
    close(fd);
    mdg_pass_cancel(pass);
    mdg_image_set_fence(image, -1);
    close(channel[1]);
    rows[7][28] = 150; rows[7][31] = 255;
    assert(mdg_image_update(image, 36, rows, (MdgClip){7,7,1,1}));
    check_upload(device, sample(device, target, image, false), 8, require_gpu);
    assert(mdg_image_read(target, pixels, 32));
    expect(pixels, 0, 0, 32, 76, 0, 0, 255);
    expect(pixels, 1, 2, 32, 129, 0, 45, 201);
    expect(pixels, 7, 7, 32, 0, 0, 150, 255);
    for (int i = 0; i < 64; ++i) {
        int x = i % 8, y = i / 8;
        rows[y][x*4+1] = i;
        assert(mdg_image_update(image, 36, rows, (MdgClip){x,y,1,1}));
    }
    check_upload(device, sample(device, target, image, false), 256, require_gpu);
    assert(mdg_image_read(target, pixels, 32));
    for (int i = 0; i < 64; ++i) assert(pixels[i*4+1] == i);
    mdg_image_unref(image);
    image = mdg_image_cpu(device, 8, 8, 36, MDG_BGRX, rows);
    assert(image && !mdg_image_update(image, 36, rows, (MdgClip){0,0,1,1}));
    check_upload(device, sample(device, target, image, false), 256, require_gpu);
    rows[2][4] = 29;
    check_upload(device, sample(device, target, image, false), 256, require_gpu);
    assert(mdg_image_read(target, pixels, 32));
    expect(pixels, 1, 2, 32, 0, 17, 29, 255);
    mdg_image_unref(image);
}

int main(int argc, char **argv) {
    int channel[2]; assert(pipe(channel) == 0);
    assert(mdg_fence_status(-1, 0) == 1);
    assert(mdg_fence_status(channel[0], 0) == 0 && mdg_fence_status(channel[0], 3) == 0);
    assert(write(channel[1], "x", 1) == 1);
    assert(mdg_fence_status(channel[0], 0) == 1 && mdg_wait_fence(channel[0]));
    close(channel[1]);
    assert(mdg_fence_status(channel[0], 0) < 0 && !mdg_wait_fence(channel[0]));
    close(channel[0]);
    bool software = argc > 1 && !strcmp(argv[1], "--software");
    bool require_gpu = argc > 1 && !strcmp(argv[1], "--gpu");
    MdgDevice *device = mdg_device_create(software);
    assert(device);
#ifdef MDG_TEST_VULKAN_ENTRY
    assert(vulkan_entries == (software ? 0u : 1u));
#endif
    printf("renderer=%s\n", mdg_device_name(device)); fflush(stdout);
    const char *description = mdg_device_description(device);
    assert(description && strlen(description) < 512);
    assert(strstr(description, mdg_device_linear_dmabuf(device)
        ? ", linearDmaBufImport=true" : ", linearDmaBufImport=false"));
    if (mdg_device_gpu(device)) {
        assert(strstr(description, "backend=vulkan, device=") && strstr(description, "api=")
            && strstr(description, "vendorId=0x") && strstr(description, "driverVersion=0x"));
    } else assert(strstr(description, "backend=software, selection="));
    printf("startup=%s\n", description);
    if (require_gpu) assert(mdg_device_gpu(device));
    if (software) assert(!mdg_device_linear_dmabuf(device));
    assert(!mdg_device_linear_dmabuf(NULL));
    assert(!mdg_image_linear_dmabuf(device, NULL, NULL));
    assert(!mdg_image_linear_dmabuf(device, &(MdgLinearDmaBuf){.fd = -1}, NULL));
    MdgImage *previous = mdg_image_create(device, 8, 8);
    uint64_t previous_id = mdg_image_allocation(previous);
    assert(previous_id);
    mdg_image_unref(previous);
    MdgImage *target = mdg_image_create(device, 8, 8);
    assert(mdg_image_allocation(target) && mdg_image_allocation(target) != previous_id);
    static const uint8_t source[] = {
        255,0,0,255, 0,255,0,255,
        0,0,255,255, 255,255,255,255};
    MdgImage *texture = mdg_image_cpu(device, 2, 2, 8, MDG_RGBA, source);
    assert(texture && !mdg_image_allocation(texture));
    assert(!mdg_image_cpu(device, 2, 2, SIZE_MAX, MDG_RGBA, source));
    uint8_t rows[24];
    memset(rows, 0x5a, sizeof(rows));
    assert(!mdg_image_read(texture, rows, SIZE_MAX) && !mdg_image_read(texture, rows, 7));
    assert(mdg_image_read(texture, rows, 12));
    for (unsigned i = 0; i < 2; ++i) {
        assert(!memcmp(rows + 12 * i, source + 8 * i, 8));
        for (unsigned pad = 8; pad < 12; ++pad) assert(rows[12 * i + pad] == 0x5a);
    }
    {
        uint8_t pixel[] = {0,0,0,255}, result[256];
        MdgImage *borrowed = mdg_image_cpu(device, 1, 1, 4, MDG_RGBA, pixel);
        assert(borrowed && pipe(channel) == 0);
        mdg_image_set_fence(borrowed, channel[0]);
        MdgPass *pass = mdg_pass_begin(device, target, (float[]){0,0,0,1}, false);
        assert(pass && mdg_pass_draw(pass, &(MdgDraw){.image = borrowed, .source = {0,0,1,1},
            .destination = {0,0,8,8}, .clip = {0,0,8,8}, .opacity = 1}));
        int pending = -1;
        assert(mdg_pass_submit(pass, &pending) == MDG_SUBMIT_DEFERRED && pending >= 0);
        assert(mdg_fence_status(pending, 0) == 0);
        pixel[1] = 211;
        assert(write(channel[1], "x", 1) == 1 && mdg_fence_status(pending, 0) == 1);
        close(pending);
        assert(mdg_pass_submit_and_wait(pass));
        assert(mdg_image_read(target, result, 32));
        expect(result, 3, 4, 32, 0,211,0,255);
        close(channel[1]);
        mdg_image_unref(borrowed);
    }
    {
        MdgPass *pass = mdg_pass_begin(device, target, (float[]){0,0,0,1}, false);
        assert(pass);
        MdgDraw draw = {.image = texture, .source = {0,0,2,2}, .destination = {0,0,8,8},
            .clip = {INT_MAX, 0, 2, 8}, .opacity = 1};
        for (int i = 0; i < 2048; ++i) {
            assert(mdg_pass_draw(pass, &draw));
            assert(mdg_pass_rect(pass, (MdgBox){0,10,8,8}, (MdgClip){0,0,8,8}, (float[]){1,0,1,1}, false));
        }
        draw.clip = (MdgClip){-10, 3, INT_MAX, 1};
        assert(mdg_pass_draw(pass, &draw));
        assert(mdg_pass_submit_and_wait(pass));
        uint8_t pixels[256];
        assert(mdg_image_read(target, pixels, 32));
        expect(pixels, 0, 3, 32, 255,0,0,255);
        expect(pixels, 7, 3, 32, 0,255,0,255);
        expect(pixels, 0, 2, 32, 0,0,0,255);
        expect(pixels, 7, 4, 32, 0,0,0,255);
    }
    for (unsigned iteration = 0; iteration < 30; ++iteration) {
        float clear[] = {0, 0, 0, 1};
        MdgPass *pass = mdg_pass_begin(device, target, clear, false);
        assert(pass);
        assert(mdg_pass_draw(pass, &(MdgDraw){.image = texture, .source = {0,0,2,2}, .destination = {0,0,8,8},
            .clip = {0,0,8,8}, .opacity = 1}));
        assert(mdg_pass_rect(pass, (MdgBox){4,4,4,4}, (MdgClip){5,5,2,2}, (float[]){0,0,0,.5f}, true));
        int wait_fd;
        assert(mdg_pass_submit(pass, &wait_fd) == MDG_SUBMIT_OK && wait_fd == -1);
        int pending = mdg_device_pending_fence(device);
        int fence = -1;
        assert(mdg_image_fence(target, &fence));
        if (fence >= 0) {
            struct pollfd event = {.fd = fence, .events = POLLIN};
            // EVENT_WAIT: fixture asserts native GPU completion before CPU inspection.
            assert(poll(&event, 1, 5000) == 1); close(fence);
        }
        uint8_t pixels[8 * 8 * 4];
        assert(mdg_image_read(target, pixels, 32));
        expect(pixels, 0, 0, 32, 255,0,0,255);
        expect(pixels, 7, 0, 32, 0,255,0,255);
        expect(pixels, 0, 7, 32, 0,0,255,255);
        expect(pixels, 7, 7, 32, 255,255,255,255);
        expect(pixels, 5, 5, 32, 128,128,128,255);
        mdg_device_collect(device);
        if (pending >= 0) {
            assert(fcntl(pending, F_GETFD) >= 0);
            struct pollfd event = {.fd = pending, .events = POLLIN};
            assert(poll(&event, 1, 0) == 1 && !(event.revents & POLLNVAL));
            close(pending);
        }
    }
    for (unsigned transform = 0; transform < 8; ++transform) {
        MdgPass *pass = mdg_pass_begin(device, target, (float[]){0,0,0,0}, false);
        assert(pass);
        assert(mdg_pass_draw(pass, &(MdgDraw){.image = texture, .source = {0,0,2,2}, .destination = {0,0,8,8},
            .clip = {0,0,8,8}, .opacity = 1, .transform = transform}));
        int wait_fd;
        assert(mdg_pass_submit(pass, &wait_fd) == MDG_SUBMIT_OK && wait_fd == -1);
        uint8_t pixels[256]; assert(mdg_image_read(target, pixels, 32));
        for (unsigned y = 0; y < 2; ++y) for (unsigned x = 0; x < 2; ++x) {
            unsigned u = (transform & 4) ? 1 - x : x, v = y;
            for (unsigned q = 0; q < (transform & 3); ++q) { unsigned p = u; u = v; v = 1 - p; }
            const uint8_t *p = source + (v * 2 + u) * 4;
            expect(pixels, x * 7, y * 7, 32, p[0], p[1], p[2], p[3]);
        }
        mdg_device_collect(device);
    }
    unsigned expected_frames = 40;
#if defined(__ANDROID__) && !defined(MDG_PORTABLE_TEST)
    for (unsigned format = 1; format <= 5; ++format) {
        if (format != 1 && format != 2 && format != 5) continue;
        AHardwareBuffer_Desc description = {.width = 8, .height = 8, .layers = 1, .format = format,
            .usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN};
        AHardwareBuffer *buffer = NULL;
        assert(AHardwareBuffer_allocate(&description, &buffer) == 0);
        uint8_t *memory = NULL;
        assert(AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, (void **)&memory) == 0);
        AHardwareBuffer_describe(buffer, &description);
        for (unsigned y = 0; y < 8; ++y) for (unsigned x = 0; x < 8; ++x) {
            uint8_t *pixel = memory + (y * description.stride + x) * 4;
            pixel[0] = format == 5 ? 0 : 255; pixel[1] = 0;
            pixel[2] = format == 5 ? 255 : 0; pixel[3] = 255;
        }
        assert(AHardwareBuffer_unlock(buffer, NULL) == 0);
        MdgImage *external = mdg_image_hardware(device, buffer);
        assert(external);
        MdgPass *pass = mdg_pass_begin(device, external, (float[]){0,0,0,0}, true);
        assert(pass);
        assert(mdg_pass_rect(pass, (MdgBox){2,2,2,2}, (MdgClip){0,0,8,8}, (float[]){0,1,0,1}, false));
        assert(mdg_pass_submit_and_wait(pass));
        ++expected_frames;
        uint8_t pixels[256];
        assert(mdg_image_read(external, pixels, 32));
        expect(pixels, 0, 0, 32, 255,0,0,255);
        expect(pixels, 7, 7, 32, 255,0,0,255);
        expect(pixels, 2, 2, 32, 0,255,0,255);
        pass = mdg_pass_begin(device, target, (float[]){0,0,0,0}, false);
        assert(mdg_pass_draw(pass, &(MdgDraw){.image = external, .source = {0,0,8,8},
            .destination = {0,0,8,8}, .clip = {0,0,8,8}, .opacity = 1}));
        assert(mdg_pass_submit_and_wait(pass));
        ++expected_frames;
        assert(mdg_image_read(target, pixels, 32));
        expect(pixels, 0, 0, 32, 255,0,0,255);
        expect(pixels, 2, 2, 32, 0,255,0,255);
        mdg_image_unref(external);
        AHardwareBuffer_release(buffer);
    }
#endif
    MdgReadback *readback = mdg_readback_create(device);
    assert(readback);
    uint8_t copied[256];
    int readback_fd;
    assert(mdg_readback_poll(readback, &readback_fd) == MDG_READBACK_FAILED);
    assert(!mdg_readback_read(readback, copied, 32));
    for (unsigned iteration = 0; iteration < 4; ++iteration) {
        assert(mdg_readback_start(readback, texture));
        await_readback(readback);
        assert(mdg_readback_read(readback, copied, 8));
        assert(!memcmp(copied, source, sizeof(source)));
        ++expected_frames;
        mdg_readback_cancel(readback);
        assert(mdg_readback_poll(readback, &readback_fd) == MDG_READBACK_FAILED);
        assert(!mdg_readback_read(readback, copied, 8));
    }
    // Replace before submission, including a target resize, then release the source.
    assert(mdg_readback_start(readback, target));
    assert(mdg_readback_start(readback, texture));
    await_readback(readback);
    assert(mdg_readback_read(readback, copied, 8));
    assert(!memcmp(copied, source, sizeof(source)));
    ++expected_frames;
    mdg_readback_destroy(readback);
    MdgPass *cancel = mdg_pass_begin(device, target, (float[]){0,0,0,0}, false);
    assert(cancel);
    assert(!mdg_pass_draw(cancel, &(MdgDraw){.image = target}));
    mdg_pass_cancel(cancel);
    mdg_image_set_fence(texture, 1000000000);
    int invalid_fence = -1;
    assert(!mdg_image_fence(texture, &invalid_fence) && invalid_fence == -1);
    mdg_image_set_fence(texture, -1);
    check_updates(device, target, require_gpu);
    expected_frames += 6;
    MdgStats stats = mdg_device_stats(device);
    printf("frames: gpu=%llu software=%llu failed=%llu\n", (unsigned long long)stats.gpu_frames,
        (unsigned long long)stats.software_frames, (unsigned long long)stats.failed_frames);
    if (require_gpu) assert(stats.gpu_frames == expected_frames && stats.software_frames == 0);
    assert(stats.failed_frames == 0);
    mdg_image_unref(texture); mdg_image_unref(target);
    mdg_device_destroy(device);
    puts("graphics passed");
    return 0;
}
