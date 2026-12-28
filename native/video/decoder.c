#define _GNU_SOURCE
#include "protocol.h"
#include "planes.h"
#include "samples.h"
#include "../magicdesk_fd_message.h"
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <linux/futex.h>
#include <sys/syscall.h>
#include <android/log.h>
#include <jni.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkImageReader.h>
#include <semaphore.h>
#include <stddef.h>
#include <stdio.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>

enum { YUV420_FLEXIBLE = 0x7f420888, CODEC_TIMEOUT_US = 2000000, PROBE_TIMEOUT_US = 250000 };
struct slot { int fd; uint8_t *map; };
#ifdef MD_VIDEO_TIMING
static uint64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}
#endif
struct decoder {
    JNIEnv *env;
    jclass provider;
    jobjectArray names, order_keys;
    struct md_video_catalog catalog;
    unsigned type, width, height;
    AImageReader *reader;
    sem_t available;
    AMediaCodec *codec;
    uint64_t inputs, frames, references;
#ifdef MD_VIDEO_TIMING
    uint64_t enqueue_ns, output_ns, copy_ns, release_ns, gap_ns, end_ns;
#endif
    struct slot slots[MD_SURFACES];
};

struct sample { const char *mime; const uint8_t *packet; unsigned size; };
#define SAMPLE(mime, bytes) {mime, bytes, sizeof(bytes) - 1}
static const struct sample samples[] = {
    [MD_VP9] = SAMPLE("video/x-vnd.on2.vp9", sample_vp9),
    [MD_AVC_BASELINE] = SAMPLE("video/avc", sample_baseline),
    [MD_AVC_MAIN] = SAMPLE("video/avc", sample_main),
    [MD_AVC_HIGH] = SAMPLE("video/avc", sample_high),
    [MD_HEVC_MAIN] = SAMPLE("video/hevc", sample_hevc),
    [MD_AV1] = SAMPLE("video/av01", sample_av1)
};
_Static_assert(sizeof(samples) / sizeof(samples[0]) == MD_PROFILES, "missing profile probe");

static void release_slot(struct decoder *d, struct slot *s) {
    if (!s->map) return;
    munmap(s->map, md_bytes(d->width, d->height));
    close(s->fd);
    s->map = NULL;
}

static void image_available(void *context, AImageReader *reader) {
    (void)reader;
    sem_post(context);
}

static void shutdown_decoder(struct decoder *d) {
    if (d->codec) AMediaCodec_delete(d->codec);
    if (d->reader) {
        AImageReader_delete(d->reader);
        sem_destroy(&d->available);
    }
}

static int configure(struct decoder *d, jstring selected, jstring order_key) {
    JNIEnv *env = d->env;
    if (!selected) return -1;
    const char *name = (*env)->GetStringUTFChars(env, selected, NULL);
    if (!name) return -1;
    d->codec = AMediaCodec_createCodecByName(name);
    (*env)->ReleaseStringUTFChars(env, selected, name);
    if (!d->codec) return -1;
    if (sem_init(&d->available, 0, 0)) return -1;
    if (AImageReader_new(d->width, d->height, AIMAGE_FORMAT_YUV_420_888, 1, &d->reader)) {
        sem_destroy(&d->available);
        return -1;
    }
    ANativeWindow *output;
    AImageReader_ImageListener listener = { &d->available, image_available };
    if (AImageReader_setImageListener(d->reader, &listener) ||
        AImageReader_getWindow(d->reader, &output)) return -1;
    AMediaFormat *fmt = AMediaFormat_new();
    if (!fmt) return -1;
    AMediaFormat_setString(fmt, "mime", samples[d->type].mime);
    AMediaFormat_setInt32(fmt, "width", d->width);
    AMediaFormat_setInt32(fmt, "height", d->height);
    AMediaFormat_setInt32(fmt, "color-format", YUV420_FLEXIBLE);
    AMediaFormat_setInt32(fmt, "low-latency", 1);
    if (order_key) {
        const char *key = (*env)->GetStringUTFChars(env, order_key, NULL);
        if (!key) {
            AMediaFormat_delete(fmt);
            return -1;
        }
        AMediaFormat_setInt32(fmt, key, 1);
        (*env)->ReleaseStringUTFChars(env, order_key, key);
    }
    int status = AMediaCodec_configure(d->codec, fmt, output, NULL, 0);
    AMediaFormat_delete(fmt);
    if (status || AMediaCodec_start(d->codec)) return -1;
    return 0;
}

static int start_decoder(struct decoder *d, const struct md_video_config *cfg) {
    if (cfg->type >= MD_PROFILES ||
        !md_video_profile_size(&d->catalog.profiles[cfg->type], cfg->width, cfg->height)) return -1;
    d->type = cfg->type;
    d->width = cfg->width;
    d->height = cfg->height;
    JNIEnv *env = d->env;
    jstring name = (*env)->GetObjectArrayElement(env, d->names, d->type);
    if (!name) return -1;
    jstring key = (*env)->GetObjectArrayElement(env, d->order_keys, d->type);
    if ((*env)->ExceptionCheck(env)) return -1;
    if (configure(d, name, key)) return -1;
    jmethodID method = (*env)->GetStaticMethodID(env, d->provider, "operatingRate", "(III)F");
    if (!method) return -1;
    jfloat rate = (*env)->CallStaticFloatMethod(env, d->provider, method,
                                               (jint)d->type, (jint)d->width, (jint)d->height);
    if ((*env)->ExceptionCheck(env)) return -1;
    // Apply the optional scheduling hint to a running codec. Its acceptance
    // is neither a requirement for decoding nor evidence of real throughput.
    if (rate > 0) {
        AMediaFormat *params = AMediaFormat_new();
        if (params) {
            AMediaFormat_setFloat(params, "operating-rate", rate);
            AMediaCodec_setParameters(d->codec, params);
            AMediaFormat_delete(params);
        }
    }
    return 0;
}

static int publish(struct decoder *d, struct slot *s, AImage *image, int64_t stamp) {
    int64_t timestamp;
    AImageCropRect crop;
    int32_t format;
    if (AImage_getTimestamp(image, &timestamp) || timestamp != stamp * 1000 ||
        AImage_getFormat(image, &format) || format != AIMAGE_FORMAT_YUV_420_888 ||
        AImage_getCropRect(image, &crop) || crop.left || crop.top ||
        crop.right != (int)d->width || crop.bottom != (int)d->height) return -1;
    struct md_frame frame;
    for (int i = 0; i < 3; ++i) {
        uint8_t *data;
        int len, stride, step;
        if (AImage_getPlaneData(image, i, &data, &len) || len <= 0 ||
            AImage_getPlaneRowStride(image, i, &stride) ||
            AImage_getPlanePixelStride(image, i, &step)) return -1;
        frame.planes[i] = (struct md_plane){ data, len, stride, step };
    }
    unsigned w = d->width, h = d->height;
    if (!md_frame_valid(&frame, w, h)) return -1;
    if (!s) {
        // A uniform red sample distinguishes the luma and both chroma planes.
        int y = *frame.planes[0].data, u = *frame.planes[1].data, v = *frame.planes[2].data;
        return !(y >= 70 && y <= 90 && u >= 80 && u <= 100 && v >= 230);
    }
    struct dma_buf_sync sync = { .flags = DMA_BUF_SYNC_WRITE | DMA_BUF_SYNC_START };
    if (ioctl(s->fd, DMA_BUF_IOCTL_SYNC, &sync)) return -1;
    md_copy_nv12(&frame, w, h, s->map, s->map + md_uv_offset(w, h), md_pitch(w));
    sync.flags = DMA_BUF_SYNC_WRITE | DMA_BUF_SYNC_END;
    return ioctl(s->fd, DMA_BUF_IOCTL_SYNC, &sync);
}

static int receive_image(struct decoder *d, struct slot *target, int64_t stamp, int timeout) {
    struct timespec deadline;
    if (clock_gettime(CLOCK_MONOTONIC, &deadline)) return -1;
    deadline.tv_nsec += (long)timeout * 1000;
    deadline.tv_sec += deadline.tv_nsec / 1000000000;
    deadline.tv_nsec %= 1000000000;
    // EVENT_WAIT: one rendered output is outstanding. Never publish a stale
    // slot if the reader doesn't deliver this image by the deadline.
    while (sem_clockwait(&d->available, CLOCK_MONOTONIC, &deadline))
        if (errno != EINTR) return -1;
    AImage *image;
    if (AImageReader_acquireNextImage(d->reader, &image)) return -1;
    int result = publish(d, target, image, stamp);
    AImage_delete(image);
    return result;
}

// Completion hands ownership back to VA. Never wait for a future input or
// silently publish another picture when a codec buffers or reorders output.
enum delivery { PROBE, PUBLISH, REFERENCE };
static int picture(struct decoder *d, enum delivery delivery, struct slot *target,
                   const uint8_t *data, unsigned bytes) {
    AMediaCodec *c = d->codec;
    int timeout = delivery == PROBE ? PROBE_TIMEOUT_US : CODEC_TIMEOUT_US;
#ifdef MD_VIDEO_TIMING
    uint64_t start = now_ns();
    if (d->end_ns) d->gap_ns += start - d->end_ns;
#endif
    ssize_t input = AMediaCodec_dequeueInputBuffer(c, timeout);
    if (input < 0) return -1;
    size_t capacity;
    uint8_t *buf = AMediaCodec_getInputBuffer(c, input, &capacity);
    if (!buf || bytes > capacity) return -1;
    memcpy(buf, data, bytes);
    int64_t stamp = ++d->inputs * 16667;
    if (AMediaCodec_queueInputBuffer(c, input, 0, bytes, stamp, 0)) return -1;
#ifdef MD_VIDEO_TIMING
    uint64_t queued = now_ns();
#endif
    for (;;) {
        AMediaCodecBufferInfo info;
        ssize_t index = AMediaCodec_dequeueOutputBuffer(c, &info, timeout);
        // Validate each acquired image; output buffers can change layout.
        if (index == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED ||
            index == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) continue;
        if (index < 0) return -1;
#ifdef MD_VIDEO_TIMING
        uint64_t ready = now_ns();
#endif
        bool valid = stamp == info.presentationTimeUs && info.size > 0;
        bool render = valid && delivery != REFERENCE;
        if (AMediaCodec_releaseOutputBuffer(c, index, render) || !valid) return -1;
#ifdef MD_VIDEO_TIMING
        uint64_t released = now_ns();
#endif
        if (render && receive_image(d, target, stamp, timeout)) return -1;
#ifdef MD_VIDEO_TIMING
        d->end_ns = now_ns();
        d->enqueue_ns += queued - start;
        d->output_ns += ready - queued;
        d->copy_ns += d->end_ns - released;
        d->release_ns += released - ready;
#endif
        if (delivery == REFERENCE) d->references++;
        else d->frames++;
        return 0;
    }
}

JNIEXPORT jboolean JNICALL Java_io_github_mekhontsev_magicdesk_VideoProvider_probe(
        JNIEnv *env, jclass cls, jint type, jstring name, jstring order_key) {
    (void)cls;
    if ((unsigned)type >= MD_PROFILES) return JNI_FALSE;
    struct decoder d = { .env = env, .type = type, .width = 256, .height = 144 };
    const struct sample *s = &samples[type];
    int ok = !configure(&d, name, order_key) && !picture(&d, PROBE, NULL, s->packet, s->size);
    shutdown_decoder(&d);
    return ok ? JNI_TRUE : JNI_FALSE;
}

static void complete(struct md_commands *cmd, unsigned state) {
    __atomic_store_n(&cmd->state, state, __ATOMIC_RELEASE);
    syscall(SYS_futex, &cmd->state, FUTEX_WAKE, 1, NULL, NULL, 0);
}

static int consume(struct decoder *d, struct md_commands *cmd) {
    unsigned state = __atomic_load_n(&cmd->state, __ATOMIC_ACQUIRE);
    int result = -1;
    if (cmd->abi != MD_VIDEO_ABI) return -1;
    if (state == MD_QUERY && !d->codec) {
        cmd->catalog = d->catalog;
        result = 0;
    } else if (state == MD_INIT && !d->codec) {
        struct md_video_config cfg = {
            __atomic_load_n(&cmd->config.type, __ATOMIC_RELAXED),
            __atomic_load_n(&cmd->config.width, __ATOMIC_RELAXED),
            __atomic_load_n(&cmd->config.height, __ATOMIC_RELAXED)
        };
        result = start_decoder(d, &cfg);
    } else if ((state == MD_DECODE || state == MD_REFERENCE) && d->codec) {
        struct md_picture pic = {
            __atomic_load_n(&cmd->picture.size, __ATOMIC_RELAXED),
            __atomic_load_n(&cmd->picture.slot, __ATOMIC_RELAXED)
        };
        if (!pic.size || pic.size > MD_PACKET_MAX) return -1;
        if (state == MD_REFERENCE && d->type == MD_AV1 && !pic.slot)
            result = picture(d, REFERENCE, NULL, cmd->data, pic.size);
        if (state == MD_DECODE && pic.slot < MD_SURFACES && d->slots[pic.slot].map)
            result = picture(d, PUBLISH, &d->slots[pic.slot], cmd->data, pic.size);
    }
    if (!result) complete(cmd, MD_OK);
    return result;
}

static int attach(struct decoder *d, struct md_commands **commands,
                  struct shroot_render_request req, int fd) {
    struct stat st;
    if (req.kind == SHROOT_RENDER_COMMANDS && !*commands && !req.slot &&
        req.bytes == sizeof(**commands)) {
        int seals = fcntl(fd, F_GET_SEALS);
        if (seals < 0 || !(seals & F_SEAL_SHRINK) ||
            fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size != req.bytes) return -1;
        void *map = mmap(NULL, req.bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (map == MAP_FAILED) return -1;
        *commands = map;
        return 0;
    }
    if (req.kind != SHROOT_RENDER_SURFACE || !d->codec || req.slot >= MD_SURFACES ||
        req.bytes != md_bytes(d->width, d->height) || fstat(fd, &st) ||
        (st.st_mode & S_IFMT) || st.st_size < req.bytes) return -1;
    struct slot *s = d->slots + req.slot;
    void *map = mmap(NULL, req.bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) return -1;
    release_slot(d, s);
    s->fd = fd;
    s->map = map;
    return 1;
}

JNIEXPORT void JNICALL Java_io_github_mekhontsev_magicdesk_VideoProvider_serve(
        JNIEnv *env, jclass type, jint fd, jobjectArray names, jobjectArray keys, jintArray limits) {
    if ((*env)->GetArrayLength(env, names) != MD_PROFILES ||
        (*env)->GetArrayLength(env, keys) != MD_PROFILES ||
        (*env)->GetArrayLength(env, limits) != MD_PROFILES * 4) return;
    struct decoder d = { .env = env, .provider = type, .names = names, .order_keys = keys };
    jint ranges[MD_PROFILES][4];
    (*env)->GetIntArrayRegion(env, limits, 0, MD_PROFILES * 4, &ranges[0][0]);
    if ((*env)->ExceptionCheck(env)) return;
    for (unsigned i = 0; i < MD_PROFILES; ++i) {
        const jint *r = ranges[i];
        d.catalog.profiles[i] = (struct md_video_limits){
            r[0], r[1], r[2] > 4096 ? 4096 : r[2], r[3] > 4096 ? 4096 : r[3]
        };
    }
    struct md_commands *commands = NULL;
    for (;;) {
        int count, resource = -1;
        struct shroot_render_request req;
        ssize_t n = md_recv_fds(fd, &req, sizeof(req), 0, &resource, 1, &count);
        if (n < 0 && errno == EINTR) continue;
        if (n != sizeof(req) || req.reserved) {
            if (count) close(resource);
            break;
        }
        if (count) {
            int taken = attach(&d, &commands, req, resource);
            if (taken <= 0) close(resource);
            if (taken < 0) break;
        } else if (req.kind != SHROOT_RENDER_SUBMIT || req.slot || req.bytes ||
                   !commands || consume(&d, commands)) break;
    }
#ifdef MD_VIDEO_TIMING
    if (d.inputs) {
        double scale = 0.001 / d.inputs;
        __android_log_print(ANDROID_LOG_INFO, "MagicDeskVideo",
            "us/picture input=%.1f output=%.1f publish=%.1f release=%.1f gap=%.1f",
            d.enqueue_ns * scale, d.output_ns * scale, d.copy_ns * scale,
            d.release_ns * scale, d.gap_ns * scale);
    }
#endif
    if (d.inputs) __android_log_print(ANDROID_LOG_INFO, "MagicDeskVideo",
            "profile=%u %ux%u: %llu/%llu pictures, %llu reference replays",
            d.type, d.width, d.height, (unsigned long long)d.frames,
            (unsigned long long)(d.inputs - d.references), (unsigned long long)d.references);
    if (commands) {
        complete(commands, MD_FAILED);
        munmap(commands, sizeof(*commands));
    }
    shutdown_decoder(&d);
    for (unsigned i = 0; i < MD_SURFACES; ++i) release_slot(&d, &d.slots[i]);
}
