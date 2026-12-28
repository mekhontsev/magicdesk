#define _GNU_SOURCE
#include <assert.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <stdint.h>
#include <stdio.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <va/va.h>
#include <va/va_drm.h>
#include <va/va_drmcommon.h>
#include "../samples.h"

static VAStatus import(VADisplay dpy, VASurfaceAttribExternalBuffers *buf, VASurfaceID *out) {
    VASurfaceAttrib attrs[] = {
        { .type = VASurfaceAttribMemoryType, .flags = VA_SURFACE_ATTRIB_SETTABLE,
          .value = { .type = VAGenericValueTypeInteger, .value.i = VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME } },
        { .type = VASurfaceAttribExternalBufferDescriptor, .flags = VA_SURFACE_ATTRIB_SETTABLE,
          .value = { .type = VAGenericValueTypePointer, .value.p = buf } }
    };
    return vaCreateSurfaces(dpy, VA_RT_FORMAT_YUV420, buf->width, buf->height, out, 1, attrs, 2);
}

static void roundtrip(VADisplay dpy) {
    const unsigned w = 642, h = 358;
    VASurfaceID source, alias;
    assert(!vaCreateSurfaces(dpy, VA_RT_FORMAT_YUV420, w, h, &source, 1, NULL, 0));
    assert(!vaSyncSurface(dpy, source));
    VADRMPRIMESurfaceDescriptor desc;
    assert(vaExportSurfaceHandle(dpy, source, VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME_2,
                                 VA_EXPORT_SURFACE_COMPOSED_LAYERS | VA_EXPORT_SURFACE_SEPARATE_LAYERS,
                                 &desc) == VA_STATUS_ERROR_INVALID_PARAMETER);
    assert(!vaExportSurfaceHandle(dpy, source, VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME_2,
                                 VA_EXPORT_SURFACE_READ_WRITE | VA_EXPORT_SURFACE_SEPARATE_LAYERS, &desc));
    assert(desc.fourcc == VA_FOURCC_NV12 && desc.num_objects == 1 && desc.num_layers == 2);
    int fd = desc.objects[0].fd;
    assert(fd >= 0 && (fcntl(fd, F_GETFD) & FD_CLOEXEC));
    uintptr_t handle = fd;
    VASurfaceAttribExternalBuffers buf = {
        .width = w, .height = h, .num_planes = 2, .pixel_format = desc.fourcc,
        .num_buffers = 1, .buffers = &handle, .data_size = desc.objects[0].size,
        .pitches = { desc.layers[0].pitch[0], desc.layers[1].pitch[0] },
        .offsets = { desc.layers[0].offset[0], desc.layers[1].offset[0] }
    };
    assert(buf.pitches[0] > w && buf.offsets[1] >= buf.pitches[0] * h);
    buf.offsets[1]--;
    assert(import(dpy, &buf, &alias) == VA_STATUS_ERROR_INVALID_PARAMETER);
    buf.offsets[1]++;
    assert(!import(dpy, &buf, &alias));
    assert(!vaDestroySurfaces(dpy, &source, 1));
    uint8_t *data = mmap(NULL, buf.data_size, PROT_WRITE | PROT_READ, MAP_SHARED, fd, 0);
    assert(data != MAP_FAILED);
    struct dma_buf_sync sync = { .flags = DMA_BUF_SYNC_WRITE | DMA_BUF_SYNC_START };
    assert(!ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync));
    data[(h - 1) * buf.pitches[0] + w - 1] = 123;
    data[buf.offsets[1] + 1] = 87;
    sync.flags = DMA_BUF_SYNC_WRITE | DMA_BUF_SYNC_END;
    assert(!ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync));
    assert(!munmap(data, buf.data_size) && !close(fd));

    VAImage image;
    VAImageFormat format = { .fourcc = VA_FOURCC_NV12 };
    assert(!vaCreateImage(dpy, &format, w, h, &image));
    assert(!vaGetImage(dpy, alias, 0, 0, w, h, image.image_id));
    assert(!vaDestroySurfaces(dpy, &alias, 1));
    void *pixels;
    assert(!vaMapBuffer(dpy, image.buf, &pixels));
    assert(((uint8_t *)pixels)[(h - 1) * image.pitches[0] + w - 1] == 123);
    assert(((uint8_t *)pixels)[image.offsets[1] + 1] == 87);
    assert(!vaUnmapBuffer(dpy, image.buf));
    assert(!vaDestroyImage(dpy, image.image_id));
}

static void picture_lifetime(VADisplay dpy) {
    const unsigned w = 256, h = 144;
    VAConfigID cfg;
    VAContextID context;
    VASurfaceID s[2];
    assert(!vaCreateConfig(dpy, VAProfileVP9Profile0, VAEntrypointVLD, NULL, 0, &cfg));
    VASurfaceAttrib attrs[16];
    unsigned count = sizeof(attrs) / sizeof(*attrs);
    assert(!vaQuerySurfaceAttributes(dpy, cfg, attrs, &count));
    unsigned min_width = 0;
    for (unsigned i = 0; i < count; ++i)
        if (attrs[i].type == VASurfaceAttribMinWidth) min_width = attrs[i].value.value.i;
    assert(min_width && min_width <= w);
    if (min_width > 2)
        assert(vaCreateContext(dpy, cfg, 2, h, VA_PROGRESSIVE, NULL, 0, &context)
               == VA_STATUS_ERROR_RESOLUTION_NOT_SUPPORTED);
    assert(!vaCreateSurfaces(dpy, VA_RT_FORMAT_YUV420, w, h, s, 2, NULL, 0));
    assert(!vaCreateContext(dpy, cfg, w, h, VA_PROGRESSIVE, s, 2, &context));
    assert(!vaBeginPicture(dpy, context, s[0]));
    VADecPictureParameterBufferVP9 p = { .frame_width = w, .frame_height = h, .bit_depth = 8 };
    VASliceParameterBufferVP9 sl = { .slice_data_size = sizeof(sample_vp9) - 1 };
    VABufferID buffers[3];
    assert(!vaCreateBuffer(dpy, context, VAPictureParameterBufferType, sizeof(p), 1, &p, &buffers[0]));
    assert(!vaCreateBuffer(dpy, context, VASliceParameterBufferType, sizeof(sl), 1, &sl, &buffers[1]));
    assert(!vaCreateBuffer(dpy, context, VASliceDataBufferType, sl.slice_data_size, 1,
                           (void *)sample_vp9, &buffers[2]));
    // A malformed continuation invalidates even a decodable prefix.
    assert(!vaRenderPicture(dpy, context, buffers, 3));
    assert(vaRenderPicture(dpy, context, &buffers[2], 1) == VA_STATUS_ERROR_INVALID_BUFFER);
    assert(vaEndPicture(dpy, context) == VA_STATUS_ERROR_INVALID_BUFFER);
    assert(vaSyncSurface(dpy, s[0]) == VA_STATUS_ERROR_DECODING_ERROR);
    assert(!vaBeginPicture(dpy, context, s[0]));
    assert(!vaRenderPicture(dpy, context, buffers, 3));
    assert(!vaEndPicture(dpy, context));
    VADRMPRIMESurfaceDescriptor desc;
    assert(!vaExportSurfaceHandle(dpy, s[0], VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME_2,
                                  VA_EXPORT_SURFACE_READ_ONLY, &desc));
    VASurfaceStatus status;
    assert(!vaQuerySurfaceStatus(dpy, s[0], &status));
    assert(status == VASurfaceRendering || status == VASurfaceReady);
    assert(!vaSyncSurface(dpy, s[0]));
    assert(!vaQuerySurfaceStatus(dpy, s[0], &status) && status == VASurfaceReady);
    assert(desc.num_objects == 1 && !close(desc.objects[0].fd));
    // Reuse both the packet and the slot, then let teardown perform the
    // final synchronization. Neither operation may discard a submitted picture.
    for (int i = 0; i < 2; ++i) {
        assert(!vaBeginPicture(dpy, context, s[0]));
        assert(!vaRenderPicture(dpy, context, buffers, 3));
        assert(!vaEndPicture(dpy, context));
    }
    for (int i = 0; i < 3; i++) assert(!vaDestroyBuffer(dpy, buffers[i]));
    assert(!vaDestroyContext(dpy, context));
    assert(!vaSyncSurface(dpy, s[0]));
    assert(!vaCreateContext(dpy, cfg, w, h, VA_PROGRESSIVE, s, 2, &context));
    assert(!vaBeginPicture(dpy, context, s[1]));
    assert(!vaQuerySurfaceStatus(dpy, s[1], &status) && status == VASurfaceRendering);
    assert(vaDestroySurfaces(dpy, s, 2) == VA_STATUS_ERROR_SURFACE_BUSY);
    assert(!vaDestroyContext(dpy, context));
    assert(vaSyncSurface(dpy, s[1]) == VA_STATUS_ERROR_DECODING_ERROR);
    assert(!vaSyncSurface(dpy, s[0]));
    VAImage img;
    VAImageFormat format = { .fourcc = VA_FOURCC_NV12 };
    assert(!vaCreateImage(dpy, &format, w, h, &img));
    assert(!vaGetImage(dpy, s[0], 0, 0, w, h, img.image_id));
    uint8_t *pixels;
    assert(!vaMapBuffer(dpy, img.buf, (void **)&pixels));
    assert(pixels[0] > 70 && pixels[0] < 90 && pixels[w*h] < 100 && pixels[w*h+1] > 230);
    assert(!vaUnmapBuffer(dpy, img.buf));
    assert(!vaDestroyImage(dpy, img.image_id));
    assert(!vaDestroySurfaces(dpy, s, 2));
    assert(!vaDestroyConfig(dpy, cfg));
}

int main(int argc, char **argv) {
    assert(argc == 2);
    int fd = open(argv[1], O_RDWR | O_CLOEXEC);
    assert(fd >= 0);
    for (int i = 0; i < 2; ++i) {
        VADisplay dpy = vaGetDisplayDRM(fd);
        int major, minor;
        assert(dpy && !vaInitialize(dpy, &major, &minor));
        roundtrip(dpy);
        picture_lifetime(dpy);
        assert(!vaTerminate(dpy));
    }
    assert(!close(fd));
    puts("PASS early export, PRIME re-import, independent descriptor and surface lifetimes");
}
