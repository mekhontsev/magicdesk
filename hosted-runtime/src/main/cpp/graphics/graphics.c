#include "graphics_internal.h"
#include "../../../../../native/magicdesk_deadline.h"
#include <fcntl.h>
#include <math.h>
#include <poll.h>
#include <stdio.h>
#include <unistd.h>
#ifdef MDG_ANDROID
#include <android/hardware_buffer.h>
#include <android/log.h>
#endif

MdgDevice *mdg_device_create(bool software_only) {
    MdgDevice *device = calloc(1, sizeof(*device));
    if (!device) return NULL;
    strcpy(device->name, "software");
    strcpy(device->description, software_only ? "backend=software, selection=explicit"
        : "backend=software, selection=automatic-fallback");
    if (!software_only) mdg_vk_create(device);
    size_t used = strlen(device->description);
    snprintf(device->description + used, sizeof(device->description) - used,
        ", linearDmaBufImport=%s", mdg_device_linear_dmabuf(device) ? "true" : "false");
    for (unsigned i = 0; i < MDG_SLOTS; ++i) {
        device->passes[i].device = device;
        device->passes[i].completion = -1;
    }
    return device;
}

bool mdg_device_gpu(const MdgDevice *device) { return device && mdg_vk_ready(device); }
bool mdg_device_linear_dmabuf(const MdgDevice *device) { return device && mdg_vk_linear_dmabuf(device); }
const char *mdg_device_name(const MdgDevice *device) { return device ? device->name : "unavailable"; }
const char *mdg_device_description(const MdgDevice *device) { return device ? device->description : "unavailable"; }
MdgStats mdg_device_stats(const MdgDevice *device) { return device ? device->stats : (MdgStats){0}; }

void mdg_pass_release(MdgPass *pass) {
    if (pass->completion >= 0) close(pass->completion);
    pass->completion = -1;
    for (unsigned i = 0; i < pass->count; ++i) {
        MdgImage *image = pass->commands[i].draw.image;
        MdgBufferLease lease = image ? image->lease : (MdgBufferLease){0};
        mdg_image_unref(image);
        if (lease.release) lease.release(lease.context);
    }
    mdg_image_unref(pass->target);
    pass->target = NULL;
    pass->count = 0;
    pass->leases = false;
    pass->recording = pass->submitted = false;
}

void mdg_device_collect(MdgDevice *device) {
    if (!device) return;
    for (unsigned i = 0; i < MDG_SLOTS; ++i) {
        MdgPass *pass = &device->passes[i];
        if (pass->submitted && mdg_vk_complete(pass)) mdg_pass_release(pass);
    }
}

void mdg_device_destroy(MdgDevice *device) {
    if (!device) return;
#ifdef MDG_ANDROID
    if (device->stats.gpu_frames || device->stats.software_frames || device->stats.failed_frames)
        __android_log_print(ANDROID_LOG_INFO, "MagicDeskGraphics", "%s: gpu=%llu software=%llu failed=%llu",
            device->name, (unsigned long long)device->stats.gpu_frames,
            (unsigned long long)device->stats.software_frames, (unsigned long long)device->stats.failed_frames);
#endif
    for (unsigned i = 0; i < MDG_SLOTS; ++i) {
        MdgPass *pass = &device->passes[i];
        mdg_vk_pass_destroy(pass);
        mdg_pass_release(pass);
    }
    mdg_vk_destroy(device);
    free(device);
}

MdgImage *mdg_image_new(MdgDevice *device, unsigned width, unsigned height) {
    if (!device || !width || !height || width > MDG_MAX_DIMENSION || height > MDG_MAX_DIMENSION) return NULL;
    MdgImage *image = calloc(1, sizeof(*image));
    if (!image) return NULL;
    image->device = device;
    image->references = 1;
    image->width = width;
    image->height = height;
    image->stride = (size_t)width * 4;
    image->fence = -1;
    image->dmabuf_fd = -1;
    return image;
}

MdgImage *mdg_image_create(MdgDevice *device, unsigned width, unsigned height) {
    MdgImage *image = mdg_image_new(device, width, height);
    if (!image) return NULL;
#ifdef MDG_ANDROID
    AHardwareBuffer_Desc desc = {.width = width, .height = height, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        .usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
            AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN};
    if (AHardwareBuffer_allocate(&desc, &image->hardware) != 0) image->hardware = NULL;
    if (image->hardware && device->gpu) mdg_vk_image(image);
#endif
    if (!image->hardware) {
        image->owned_pixels = calloc(height, image->stride);
        image->pixels = image->owned_pixels;
        if (!image->pixels) { mdg_image_unref(image); return NULL; }
    }
    image->allocation = ++device->last_allocation;
    return image;
}

static bool valid_stride(unsigned width, unsigned height, size_t stride) {
    return width && width <= MDG_MAX_DIMENSION && height && height <= MDG_MAX_DIMENSION &&
        stride >= (size_t)width * 4 && stride <= SIZE_MAX / height;
}

MdgImage *mdg_image_cpu(MdgDevice *device, unsigned width, unsigned height,
        size_t stride, MdgFormat format, const void *pixels) {
    if (!pixels || (unsigned)format > MDG_BGRX || !valid_stride(width, height, stride)) return NULL;
    MdgImage *image = mdg_image_new(device, width, height);
    if (!image) return NULL;
    image->stride = stride;
    image->format = format;
    image->pixels = pixels;
    if (device->gpu) mdg_vk_image(image);
    return image;
}

void mdg_copy_rows(void *dst, size_t row, const void *src, size_t stride, size_t bytes, unsigned height) {
    if (bytes == row && row == stride) {
        memcpy(dst, src, bytes * height);
        return;
    }
    for (unsigned y = 0; y < height; ++y)
        memcpy((uint8_t *)dst + y * row, (const uint8_t *)src + y * stride, bytes);
}

MdgImage *mdg_image_snapshot(MdgDevice *device, unsigned width, unsigned height,
        size_t stride, MdgFormat format, const void *pixels) {
    if (!device || !pixels || (unsigned)format > MDG_BGRX || !valid_stride(width, height, stride)) return NULL;
    size_t row = (size_t)width * 4;
    MdgSnapshot *snapshot = malloc(sizeof(*snapshot) + row * height);
    if (!snapshot) return NULL;
    mdg_copy_rows(snapshot->pixels, row, pixels, stride, row, height);
    snapshot->regions[0] = (MdgClip){0, 0, width, height};
    snapshot->count = 1;
    MdgImage *image = mdg_image_cpu(device, width, height, row, format, snapshot->pixels);
    if (image) image->snapshot = snapshot;
    else free(snapshot);
    return image;
}

static MdgClip enclosing(MdgClip a, MdgClip b) {
    int x = a.x < b.x ? a.x : b.x, y = a.y < b.y ? a.y : b.y;
    int right = a.x + a.width, bottom = a.y + a.height;
    if (right < b.x + b.width) right = b.x + b.width;
    if (bottom < b.y + b.height) bottom = b.y + b.height;
    return (MdgClip){x, y, right - x, bottom - y};
}

/* Preserve sparse updates across commits. Keep transfer regions disjoint,
 * falling back to one enclosing upload for fragmented damage. */
static void damage(MdgSnapshot *snapshot, MdgClip box) {
    for (unsigned i = 0; i < snapshot->count;) {
        MdgClip other = snapshot->regions[i];
        if (box.x >= other.x + other.width || other.x >= box.x + box.width ||
            box.y >= other.y + other.height || other.y >= box.y + box.height) {
            ++i;
            continue;
        }
        box = enclosing(box, other);
        snapshot->regions[i] = snapshot->regions[--snapshot->count];
        i = 0;
    }
    if (snapshot->count == MDG_UPLOAD_REGIONS)
        while (snapshot->count) box = enclosing(box, snapshot->regions[--snapshot->count]);
    snapshot->regions[snapshot->count++] = box;
}

bool mdg_image_update(MdgImage *image, size_t stride, const void *pixels, MdgClip region) {
    if (!image || !image->snapshot || !pixels || !valid_stride(image->width, image->height, stride) ||
        region.x < 0 || region.y < 0 || region.width <= 0 || region.height <= 0 ||
        region.x > (int)image->width - region.width || region.y > (int)image->height - region.height) return false;
    size_t x = (size_t)region.x * 4;
    mdg_copy_rows(image->snapshot->pixels + region.y * image->stride + x, image->stride,
        (const uint8_t *)pixels + region.y * stride + x, stride, (size_t)region.width * 4, region.height);
    if (image->gpu) damage(image->snapshot, region);
    return true;
}

MdgImage *mdg_image_hardware(MdgDevice *device, AHardwareBuffer *buffer) {
#ifdef MDG_ANDROID
    if (!buffer) return NULL;
    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(buffer, &desc);
    if (desc.layers != 1 || (desc.format != 1 && desc.format != 2 && desc.format != 5)) return NULL;
    MdgImage *image = mdg_image_new(device, desc.width, desc.height);
    if (!image) return NULL;
    image->format = desc.format == 5 ? MDG_BGRA : desc.format == 2 ? MDG_RGBX : MDG_RGBA;
    image->stride = (size_t)desc.stride * 4;
    image->hardware = buffer;
    image->external = true;
    AHardwareBuffer_acquire(buffer);
    if (device->gpu) mdg_vk_image(image);
    return image;
#else
    (void)device; (void)buffer;
    return NULL;
#endif
}

MdgImage *mdg_image_linear_dmabuf(MdgDevice *device, const MdgLinearDmaBuf *buffer, MdgImportError *error) {
    MdgImportError ignored;
    if (!error) error = &ignored;
    *error = (MdgImportError){.operation = "capability"};
    if (!mdg_device_linear_dmabuf(device)) return NULL;
    error->operation = "layout";
    if (!buffer || buffer->fd < 0 || !buffer->width || !buffer->height ||
        buffer->width > MDG_MAX_DIMENSION || buffer->height > MDG_MAX_DIMENSION ||
        (unsigned)buffer->format > MDG_BGRX || buffer->offset % 4 || buffer->stride % 4 ||
        (uint64_t)buffer->stride < (uint64_t)buffer->width * 4) return NULL;
    MdgImage *image = mdg_image_new(device, buffer->width, buffer->height);
    error->operation = "image allocation";
    if (!image) return NULL;
    image->format = buffer->format;
    image->stride = buffer->stride;
    image->dmabuf_offset = buffer->offset;
    if (!mdg_vk_import_dmabuf(image, buffer, error)) { mdg_image_unref(image); return NULL; }
    *error = (MdgImportError){0};
    return image;
}

void mdg_image_ref(MdgImage *image) { if (image) ++image->references; }
void mdg_image_unref(MdgImage *image) {
    if (!image || --image->references) return;
    mdg_vk_image_destroy(image);
#ifdef MDG_ANDROID
    if (image->hardware) AHardwareBuffer_release(image->hardware);
#endif
    if (image->fence >= 0) close(image->fence);
    if (image->dmabuf_fd >= 0) close(image->dmabuf_fd);
    free(image->owned_pixels);
    free(image->snapshot);
    free(image);
}
unsigned mdg_image_width(const MdgImage *image) { return image ? image->width : 0; }
unsigned mdg_image_height(const MdgImage *image) { return image ? image->height : 0; }
AHardwareBuffer *mdg_image_buffer(MdgImage *image) { return image ? image->hardware : NULL; }
uint64_t mdg_image_allocation(const MdgImage *image) { return image ? image->allocation : 0; }
bool mdg_image_fence(MdgImage *image, int *owned_fd) {
    if (!image || !owned_fd) return false;
    if (image->dmabuf_fd >= 0) return mdg_dmabuf_acquire(image, owned_fd);
    *owned_fd = image->fence >= 0 ? fcntl(image->fence, F_DUPFD_CLOEXEC, 0) : -1;
    return image->fence < 0 || *owned_fd >= 0;
}
bool mdg_image_completion_owned(const MdgImage *image) { return image && image->lease.retain; }
void mdg_image_set_fence(MdgImage *image, int owned_fd) {
    if (!image) { if (owned_fd >= 0) close(owned_fd); return; }
    if (image->fence >= 0) close(image->fence);
    image->fence = owned_fd;
}

int mdg_fence_status(int fd, int timeout_ms) {
    if (fd < 0) return 1;
    struct pollfd event = {.fd = fd, .events = POLLIN};
    // EVENT_WAIT: producer completion within one monotonic deadline. A readiness probe never waits.
    int result = timeout_ms ? md_poll_until(&event, md_deadline_after(timeout_ms)) : poll(&event, 1, 0);
    if (!timeout_ms && result < 0 && errno == EINTR) return 0;
    if (result <= 0) return result;
    return (event.revents & POLLIN) && !(event.revents & (POLLHUP | POLLERR | POLLNVAL)) ? 1 : -1;
}

bool mdg_wait_fence(int fd) { return mdg_fence_status(fd, 5000) > 0; }

MdgSubmitResult mdg_image_ready(MdgImage *image, int *wait_fd) {
    *wait_fd = -1;
    if (image->dmabuf_fd >= 0) return mdg_dmabuf_ready(image, wait_fd);
    int result = mdg_fence_status(image->fence, 0);
    if (result < 0) return MDG_SUBMIT_FAILED;
    if (result > 0) return MDG_SUBMIT_OK;
    return mdg_image_fence(image, wait_fd) ? MDG_SUBMIT_DEFERRED : MDG_SUBMIT_FAILED;
}

bool mdg_map(MdgImage *image, bool write, void **pixels, size_t *stride) {
    if (!image || !mdg_wait_fence(image->fence)) return false;
    if (image->hardware) {
#ifdef MDG_ANDROID
        uint64_t usage = write ? AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN | AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN
            : AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN;
        if (AHardwareBuffer_lock(image->hardware, usage, -1, NULL, pixels) != 0) return false;
        AHardwareBuffer_Desc desc;
        AHardwareBuffer_describe(image->hardware, &desc);
        *stride = (size_t)desc.stride * 4;
        return true;
#else
        return false;
#endif
    }
    if (write && !image->owned_pixels) return false;
    *pixels = (void *)image->pixels;
    *stride = image->stride;
    return *pixels != NULL;
}

void mdg_unmap(MdgImage *image) {
#ifdef MDG_ANDROID
    if (image->hardware) {
        int fence = -1;
        if (AHardwareBuffer_unlock(image->hardware, &fence) == 0) mdg_image_set_fence(image, fence);
    }
#else
    (void)image;
#endif
}

bool mdg_image_read(MdgImage *image, void *rgba, size_t stride) {
    if (!image || !rgba || !valid_stride(image->width, image->height, stride)) return false;
    void *pixels; size_t source_stride;
    if (!mdg_map(image, false, &pixels, &source_stride)) return false;
    for (unsigned y = 0; y < image->height; ++y) {
        const uint8_t *source = (uint8_t *)pixels + y * source_stride;
        uint8_t *target = (uint8_t *)rgba + y * stride;
        if (image->format == MDG_RGBA) {
            memmove(target, source, (size_t)image->width * 4);
            continue;
        }
        for (unsigned x = 0; x < image->width; ++x, source += 4, target += 4) {
            bool bgra = image->format == MDG_BGRA || image->format == MDG_BGRX;
            target[0] = source[bgra ? 2 : 0]; target[1] = source[1]; target[2] = source[bgra ? 0 : 2];
            target[3] = image->format == MDG_RGBX || image->format == MDG_BGRX ? 255 : source[3];
        }
    }
    mdg_unmap(image);
    return true;
}

int mdg_device_pending_fence(MdgDevice *device) {
    if (!device) return -1;
    for (unsigned i = 0; i < MDG_SLOTS; ++i)
        if (device->passes[i].submitted && device->passes[i].completion >= 0)
            return fcntl(device->passes[i].completion, F_DUPFD_CLOEXEC, 0);
    return -1;
}

void mdg_device_set_completion_notify(MdgDevice *device, bool (*pending)(void *), void *context) {
    device->completion_pending = pending;
    device->completion_context = context;
}

bool mdg_device_pending_lease_fence(MdgDevice *device, int *owned_fd) {
    *owned_fd = -1;
    if (!device) return false;
    for (unsigned i = 0; i < MDG_SLOTS; ++i) {
        MdgPass *pass = &device->passes[i];
        if (!pass->submitted || !pass->leases) continue;
        if (pass->completion < 0) return false;
        *owned_fd = fcntl(pass->completion, F_DUPFD_CLOEXEC, 0);
        return *owned_fd >= 0;
    }
    return true;
}

bool mdg_device_available(MdgDevice *device) {
    if (!device) return false;
    mdg_device_collect(device);
    for (unsigned i = 0; i < MDG_SLOTS; ++i)
        if (!device->passes[i].submitted && !device->passes[i].recording) return true;
    return false;
}

MdgPass *mdg_pass_begin(MdgDevice *device, MdgImage *target, const float clear[4], bool preserve) {
    if (!device || !target || target->device != device || !clear) return NULL;
    for (unsigned i = 0; i < 4; ++i) if (!isfinite(clear[i])) return NULL;
    mdg_device_collect(device);
    for (unsigned i = 0; i < MDG_SLOTS; ++i) {
        MdgPass *pass = &device->passes[i];
        if (pass->recording || pass->submitted) continue;
        pass->target = target;
        mdg_image_ref(target);
        memcpy(pass->clear, clear, sizeof(pass->clear));
        pass->preserve = preserve;
        pass->recording = true;
        return pass;
    }
    return NULL;
}

static bool valid_box(MdgBox b) {
    return isfinite(b.x) && isfinite(b.y) && isfinite(b.width) && isfinite(b.height) &&
        b.width > 0 && b.height > 0 && fabsf(b.x) + b.width <= 1073741824.f &&
        fabsf(b.y) + b.height <= 1073741824.f;
}

/* Record only work that can touch the target, before taking any source lease. */
static bool visible_clip(const MdgImage *target, MdgBox box, MdgClip *clip) {
    int left = clip->x > 0 ? clip->x : 0, top = clip->y > 0 ? clip->y : 0;
    int64_t right = (int64_t)clip->x + clip->width, bottom = (int64_t)clip->y + clip->height;
    if (right > target->width) right = target->width;
    if (bottom > target->height) bottom = target->height;
    if (right <= left || bottom <= top || box.x >= right || box.y >= bottom ||
        (double)box.x + box.width <= left || (double)box.y + box.height <= top) return false;
    *clip = (MdgClip){left, top, (int)right - left, (int)bottom - top};
    return true;
}

bool mdg_pass_draw(MdgPass *pass, const MdgDraw *draw) {
    if (!pass || !pass->recording || !draw || !draw->image || draw->image == pass->target ||
        draw->image->device != pass->device ||
        !valid_box(draw->source) || !valid_box(draw->destination) || draw->transform > 7 ||
        !isfinite(draw->opacity) || draw->opacity < 0 || draw->opacity > 1 ||
        draw->clip.width < 0 || draw->clip.height < 0) return false;
    MdgClip clip = draw->clip;
    if (!visible_clip(pass->target, draw->destination, &clip)) return true;
    if (pass->count == MDG_MAX_DRAWS) return false;
    MdgCommand *command = &pass->commands[pass->count++];
    *command = (MdgCommand){.draw = *draw};
    command->draw.clip = clip;
    command->color[0] = command->color[1] = command->color[2] = 1;
    command->color[3] = draw->opacity;
    mdg_image_ref(draw->image);
    if (draw->image->lease.retain) {
        draw->image->lease.retain(draw->image->lease.context);
        pass->leases = true;
    }
    return true;
}

bool mdg_pass_rect(MdgPass *pass, MdgBox box, MdgClip clip, const float color[4], bool blend) {
    if (!pass || !pass->recording || !color || !valid_box(box) ||
        clip.width < 0 || clip.height < 0) return false;
    for (unsigned i = 0; i < 4; ++i) if (!isfinite(color[i]) || color[i] < 0 || color[i] > 1) return false;
    if (!visible_clip(pass->target, box, &clip)) return true;
    if (pass->count == MDG_MAX_DRAWS) return false;
    MdgCommand *command = &pass->commands[pass->count++];
    *command = (MdgCommand){.solid = true, .draw = {.destination = box, .clip = clip, .opacity = 1, .blend = blend}};
    memcpy(command->color, color, sizeof(command->color));
    return true;
}

static MdgSubmitResult prepare_reads(MdgPass *pass, int *wait_fd) {
    for (unsigned i = 0; i < pass->count; ++i) {
        MdgImage *image = pass->commands[i].draw.image;
        if (!image) continue;
        if (image->dmabuf_fd >= 0) {
            MdgSubmitResult ready = mdg_prepare_dmabuf(image, wait_fd);
            if (ready != MDG_SUBMIT_OK) return ready;
        } else if (image->pixels && image->fence >= 0) {
            /* CPU composition and Vulkan staging both read host memory before GPU submission. */
            MdgSubmitResult ready = mdg_image_ready(image, wait_fd);
            if (ready != MDG_SUBMIT_OK) return ready;
            mdg_image_set_fence(image, -1);
        }
    }
    return MDG_SUBMIT_OK;
}

MdgSubmitResult mdg_pass_submit(MdgPass *pass, int *wait_fd) {
    if (!wait_fd) return MDG_SUBMIT_FAILED;
    *wait_fd = -1;
    if (!pass || !pass->recording) return MDG_SUBMIT_FAILED;
    MdgSubmitResult prepared = prepare_reads(pass, wait_fd);
    if (prepared == MDG_SUBMIT_DEFERRED) return prepared;
    if (prepared == MDG_SUBMIT_FAILED) {
        ++pass->device->stats.failed_frames;
        mdg_pass_release(pass);
        return prepared;
    }
    if (pass->device->gpu && mdg_vk_submit(pass)) {
        ++pass->device->stats.gpu_frames;
        pass->recording = false;
        MdgDevice *device = pass->device;
        if (pass->leases && device->completion_pending && !device->completion_pending(device->completion_context)) {
            ++device->stats.failed_frames;
            return MDG_SUBMIT_FAILED;
        }
        return MDG_SUBMIT_OK;
    }
    if (pass->submitted || (pass->device->gpu && !mdg_vk_ready(pass->device))) {
        ++pass->device->stats.failed_frames;
        if (pass->submitted) pass->recording = false;
        else mdg_pass_release(pass);
        return MDG_SUBMIT_FAILED;
    }
    bool result = mdg_software_submit(pass);
    if (result) ++pass->device->stats.software_frames;
    else ++pass->device->stats.failed_frames;
    mdg_pass_release(pass);
    return result ? MDG_SUBMIT_OK : MDG_SUBMIT_FAILED;
}

void mdg_pass_cancel(MdgPass *pass) { if (pass && pass->recording) mdg_pass_release(pass); }

bool mdg_pass_submit_when_ready(MdgPass *pass) {
    int wait_fd;
    MdgSubmitResult result;
    while ((result = mdg_pass_submit(pass, &wait_fd)) == MDG_SUBMIT_DEFERRED) {
        // EVENT_WAIT: producer write fence; expiry cancels this unsent recording.
        bool ready = mdg_wait_fence(wait_fd);
        close(wait_fd);
        if (!ready) { mdg_pass_cancel(pass); return false; }
    }
    return result == MDG_SUBMIT_OK;
}

bool mdg_pass_submit_and_wait(MdgPass *pass) {
    if (!pass || !pass->recording) return false;
    MdgImage *target = pass->target;
    MdgDevice *device = pass->device;
    mdg_image_ref(target);
    bool ok = mdg_pass_submit_when_ready(pass) && mdg_wait_fence(target->fence);
    mdg_device_collect(device);
    mdg_image_unref(target);
    return ok;
}
