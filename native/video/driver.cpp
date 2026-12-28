#include "protocol.h"
#include <va/va.h>
#include <va/va_backend.h>
#include <va/va_drmcommon.h>
#include "avc.h"
#include "hevc.h"
#include "av1.h"
#include <drm_fourcc.h>
#include <linux/dma-buf.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cstring>
#include <iterator>
#include <memory>
#include <mutex>
#include <new>
#include <type_traits>

namespace {
using Display = VADriverContextP;
constexpr struct { VAProfile va; unsigned avc; } profiles[] = {
    { VAProfileVP9Profile0, 0 },
    { VAProfileH264ConstrainedBaseline, 66 },
    { VAProfileH264Main, 77 },
    { VAProfileH264High, 100 },
    { VAProfileHEVCMain, 0 },
    { VAProfileAV1Profile0, 0 }
};
static_assert(std::size(profiles) == MD_PROFILES);
constexpr VAEntrypoint entry = VAEntrypointVLD;
constexpr VAImageFormat nv12 = { VA_FOURCC_NV12, VA_LSB_FIRST, 12, 0, 0, 0, 0, 0, {} };

struct Surface {
    unsigned width = 0, height = 0;
    VAContextID owner = VA_INVALID_ID;
    int fd = -1;
    enum State { ready, rendering, deferred, queued, failed } state = ready;
    bool allocate(int render) {
        if (fd < 0) fd = md_video_allocate(render, width, height);
        return fd >= 0;
    }

    void release() {
        if (fd >= 0) close(fd);
        fd = -1;
        owner = VA_INVALID_ID;
        state = ready;
    }
    ~Surface() { release(); }
};

struct Buffer {
    VABufferType type{};
    VAContextID owner = VA_INVALID_ID;
    unsigned bytes = 0;
    std::unique_ptr<uint8_t[]> data;
    VAImage image{};
};

struct Context {
    unsigned width = 0, height = 0;
    md_video *video = nullptr;
    Surface *submitted = nullptr;
    VASurfaceID target = VA_INVALID_ID;
    unsigned type = 0;
    video::Packet packet{};
    video::Avc avc;
    video::Hevc hevc;
    video::Av1 av1;
    struct {
        VASurfaceID target = VA_INVALID_ID;
        unsigned bytes = 0;
        bool attach = false;
    } pending;
    VABufferID params = VA_INVALID_ID;
    VAStatus error = VA_STATUS_SUCCESS;
    bool picture = false;
    unsigned slice = 0;

    ~Context() { md_video_close(video); }

    VAStatus fail_decode() {
        pending = {};
        md_video_close(video);
        video = nullptr;
        return VA_STATUS_ERROR_DECODING_ERROR;
    }

    VAStatus enqueue(Surface &s, VASurfaceID slot, unsigned bytes, bool attach) {
        if (md_video_submit(video, slot, bytes, attach ? s.fd : -1)) {
            s.state = Surface::failed;
            return fail_decode();
        }
        submitted = &s;
        s.state = Surface::queued;
        return VA_STATUS_SUCCESS;
    }

    // One shared packet per context. Its next writer and the surface reader
    // observe the same completion, whichever needs it first.
    VAStatus finish(bool wait = true) {
        if (!submitted) return VA_STATUS_SUCCESS;
        int result = md_video_result(video, wait);
        if (result > 0) return VA_STATUS_SUCCESS;
        submitted->state = result ? Surface::failed : Surface::ready;
        submitted = nullptr;
        return result ? fail_decode() : VA_STATUS_SUCCESS;
    }
};

const md_video_catalog &catalog(Display);

bool supported(Display d, VAConfigID id) {
    return id && id <= MD_PROFILES && catalog(d).profiles[id - 1].max_width;
}

VAConfigID config_id(Display d, VAProfile p) {
    for (unsigned i = 0; i < MD_PROFILES; i++)
        if (profiles[i].va == p && supported(d, i + 1)) return i + 1;
    return VA_INVALID_ID;
}

VAStatus check(Display d, VAProfile p, VAEntrypoint e) {
    if (config_id(d, p) == VA_INVALID_ID) return VA_STATUS_ERROR_UNSUPPORTED_PROFILE;
    return e == entry ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_UNSUPPORTED_ENTRYPOINT;
}

VAStatus query(Display d, VAProfile p, VAEntrypoint e, VAConfigAttrib *list, int count) {
    if (auto error = check(d, p, e)) return error;
    const auto &range = catalog(d).profiles[config_id(d, p) - 1];
    for (int i = 0; i < count; i++) {
        switch (list[i].type) {
            case VAConfigAttribRTFormat: list[i].value = VA_RT_FORMAT_YUV420; break;
            case VAConfigAttribMaxPictureWidth: list[i].value = range.max_width; break;
            case VAConfigAttribMaxPictureHeight: list[i].value = range.max_height; break;
            default: list[i].value = VA_ATTRIB_NOT_SUPPORTED;
        }
    }
    return VA_STATUS_SUCCESS;
}

VAStatus surface_attributes(Display d, VAConfigID id, VASurfaceAttrib *out, unsigned *count) {
    if (!supported(d, id)) return VA_STATUS_ERROR_INVALID_CONFIG;
    constexpr unsigned get = VA_SURFACE_ATTRIB_GETTABLE;
    constexpr unsigned both = get | VA_SURFACE_ATTRIB_SETTABLE;
    const auto &range = catalog(d).profiles[id - 1];
    const struct { VASurfaceAttribType type; unsigned flags; int value; } attrs[] = {
        {VASurfaceAttribPixelFormat, both, VA_FOURCC_NV12},
        {VASurfaceAttribMinWidth, get, int(range.min_width)}, {VASurfaceAttribMinHeight, get, int(range.min_height)},
        {VASurfaceAttribMaxWidth, get, int(range.max_width)}, {VASurfaceAttribMaxHeight, get, int(range.max_height)},
        {VASurfaceAttribMemoryType, both, VA_SURFACE_ATTRIB_MEM_TYPE_VA | VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME}
    };
    unsigned capacity = *count;
    *count = std::size(attrs);
    if (!out) return VA_STATUS_SUCCESS;
    if (capacity < *count) return VA_STATUS_ERROR_MAX_NUM_EXCEEDED;
    for (unsigned i = 0; i < *count; i++) {
        out[i].type = attrs[i].type;
        out[i].flags = attrs[i].flags;
        out[i].value.type = VAGenericValueTypeInteger;
        out[i].value.value.i = attrs[i].value;
    }
    return VA_STATUS_SUCCESS;
}

struct Driver {
    int render_fd;
    md_video_catalog caps;
    std::mutex lock;
    Surface surfaces[MD_SURFACES];
    Context contexts[2];
    Buffer buffers[64];

    ~Driver() {
        for (unsigned i = 0; i < std::size(contexts); ++i)
            if (context(i)) destroy_context(i);
    }

    Surface *surface(VASurfaceID id) {
        return id < std::size(surfaces) && surfaces[id].width ? &surfaces[id] : nullptr;
    }
    Context *context(VAContextID id) {
        return id < std::size(contexts) && contexts[id].width ? &contexts[id] : nullptr;
    }
    Buffer *buffer(VABufferID id) {
        return id < std::size(buffers) && buffers[id].data ? &buffers[id] : nullptr;
    }

    VAStatus create_surfaces(unsigned format, unsigned w, unsigned h, VASurfaceID *ids,
                             unsigned count, VASurfaceAttrib *attrs, unsigned n) {
        if (format != VA_RT_FORMAT_YUV420) return VA_STATUS_ERROR_UNSUPPORTED_RT_FORMAT;
        if (!md_video_size(w, h)) return VA_STATUS_ERROR_RESOLUTION_NOT_SUPPORTED;
        int memory = VA_SURFACE_ATTRIB_MEM_TYPE_VA;
        const VASurfaceAttribExternalBuffers *external = nullptr;
        for (unsigned i = 0; i < n; i++) {
            if (!(attrs[i].flags & VA_SURFACE_ATTRIB_SETTABLE)) continue;
            if (attrs[i].type == VASurfaceAttribExternalBufferDescriptor) {
                if (external || attrs[i].value.type != VAGenericValueTypePointer ||
                    !attrs[i].value.value.p) return VA_STATUS_ERROR_INVALID_PARAMETER;
                external = static_cast<const VASurfaceAttribExternalBuffers *>(attrs[i].value.value.p);
                continue;
            }
            if (attrs[i].value.type != VAGenericValueTypeInteger) return VA_STATUS_ERROR_INVALID_PARAMETER;
            int v = attrs[i].value.value.i;
            if (attrs[i].type == VASurfaceAttribPixelFormat && v == VA_FOURCC_NV12) continue;
            if (attrs[i].type == VASurfaceAttribMemoryType) {
                memory = v;
                continue;
            }
            if (attrs[i].type == VASurfaceAttribUsageHint) continue;
            return VA_STATUS_ERROR_ATTR_NOT_SUPPORTED;
        }
        // One linear DMA-BUF per NV12 surface. Never silently substitute a
        // fresh allocation for memory the caller will display through an alias.
        if (memory == VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME) {
            if (!external || external->pixel_format != VA_FOURCC_NV12 ||
                external->width != w || external->height != h ||
                external->num_planes != 2 || external->offsets[0] ||
                external->pitches[0] != md_pitch(w) || external->pitches[1] != md_pitch(w) ||
                external->offsets[1] != md_uv_offset(w, h) || external->flags ||
                external->num_buffers != count || !external->buffers ||
                external->data_size < md_bytes(w, h)) return VA_STATUS_ERROR_INVALID_PARAMETER;
        } else if (memory != VA_SURFACE_ATTRIB_MEM_TYPE_VA || external) {
            return VA_STATUS_ERROR_UNSUPPORTED_MEMORY_TYPE;
        }
        unsigned free = 0;
        for (unsigned i = 0; i < std::size(surfaces) && free < count; i++)
            if (!surface(i)) ids[free++] = i;
        if (free < count) return VA_STATUS_ERROR_MAX_NUM_EXCEEDED;
        for (unsigned i = 0; i < count; i++) {
            auto &s = surfaces[ids[i]];
            if (external) {
                auto fd = external->buffers[i];
                if (fd <= INT32_MAX) s.fd = fcntl(static_cast<int>(fd), F_DUPFD_CLOEXEC, 3);
                struct stat st;
                if (s.fd < 0 || fstat(s.fd, &st) || (st.st_mode & S_IFMT) ||
                    st.st_size < md_bytes(w, h)) {
                    s.release();
                    destroy_surfaces(ids, i);
                    return VA_STATUS_ERROR_INVALID_PARAMETER;
                }
            }
            s.width = w;
            s.height = h;
        }
        return VA_STATUS_SUCCESS;
    }

    VAStatus legacy_surfaces(int w, int h, int format, int n, VASurfaceID *ids) {
        return create_surfaces(format, w, h, ids, n, nullptr, 0);
    }
    VAStatus destroy_surfaces(VASurfaceID *ids, int count) {
        uint32_t seen = 0;
        for (int i = 0; i < count; i++) {
            auto *s = surface(ids[i]);
            if (!s || (seen & (1u << ids[i]))) return VA_STATUS_ERROR_INVALID_SURFACE;
            if (s->state == Surface::rendering) return VA_STATUS_ERROR_SURFACE_BUSY;
            seen |= 1u << ids[i];
        }
        for (int i = 0; i < count; i++) {
            auto &s = surfaces[ids[i]];
            retire(ids[i], s);
            s.release();
            s.width = 0;
        }
        return VA_STATUS_SUCCESS;
    }

    VAStatus create_context(VAConfigID cfg, int w, int h, int, VASurfaceID *, int, VAContextID *out) {
        if (!cfg || cfg > MD_PROFILES || !caps.profiles[cfg - 1].max_width)
            return VA_STATUS_ERROR_INVALID_CONFIG;
        if (!md_video_profile_size(&caps.profiles[cfg - 1], w, h))
            return VA_STATUS_ERROR_RESOLUTION_NOT_SUPPORTED;
        for (unsigned i = 0; i < std::size(contexts); i++) {
            auto &c = contexts[i];
            if (c.width) continue;
            c.type = cfg - 1;
            c.video = md_video_open(render_fd, c.type, w, h);
            if (!c.video) return VA_STATUS_ERROR_OPERATION_FAILED;
            c.width = w;
            c.height = h;
            *out = i;
            return VA_STATUS_SUCCESS;
        }
        return VA_STATUS_ERROR_MAX_NUM_EXCEEDED;
    }

    VAStatus destroy_context(VAContextID id) {
        auto *c = context(id);
        if (!c) return VA_STATUS_ERROR_INVALID_CONTEXT;
        if (auto *s = surface(c->target)) s->state = Surface::failed;
        VAStatus result = complete(*c, nullptr);
        // Exported frames outlive the decoder. A new decoder must allocate
        // its own slot even if the numeric context ID has been reused.
        for (auto &s : surfaces) if (s.owner == id) s.owner = VA_INVALID_ID;
        for (auto &b : buffers) if (b.owner == id) b.data.reset();
        md_video_close(c->video);
        *c = {};
        return result;
    }

    VAStatus allocate(VAContextID id, VABufferType type, unsigned bytes, void *data, VABufferID *out) {
        if (!bytes || bytes > 32u * 1024 * 1024) return VA_STATUS_ERROR_INVALID_PARAMETER;
        for (unsigned i = 0; i < std::size(buffers); ++i) {
            auto &b = buffers[i];
            if (b.data) continue;
            b.data.reset(new (std::nothrow) uint8_t[bytes]);
            if (!b.data) return VA_STATUS_ERROR_ALLOCATION_FAILED;
            b.type = type;
            b.owner = id;
            b.bytes = bytes;
            if (data) memcpy(b.data.get(), data, bytes);
            else memset(b.data.get(), 0, bytes);
            *out = i;
            return VA_STATUS_SUCCESS;
        }
        return VA_STATUS_ERROR_MAX_NUM_EXCEEDED;
    }
    VAStatus create_buffer(VAContextID id, VABufferType type, unsigned size, unsigned n,
                           void *data, VABufferID *out) {
        if (!context(id)) return VA_STATUS_ERROR_INVALID_CONTEXT;
        if (!size || !n || n > MD_PACKET_MAX / size) return VA_STATUS_ERROR_INVALID_PARAMETER;
        if (type != VAPictureParameterBufferType && type != VASliceParameterBufferType &&
            type != VASliceDataBufferType && type != VAIQMatrixBufferType)
            return VA_STATUS_ERROR_UNSUPPORTED_BUFFERTYPE;
        return allocate(id, type, size * n, data, out);
    }
    VAStatus destroy_buffer(VABufferID id) {
        auto *b = buffer(id);
        if (!b) return VA_STATUS_ERROR_INVALID_BUFFER;
        if (auto *c = context(b->owner); c && c->params == id) {
            c->params = VA_INVALID_ID;
            if (!c->error) c->error = VA_STATUS_ERROR_INVALID_BUFFER;
        }
        b->data.reset();
        return VA_STATUS_SUCCESS;
    }
    VAStatus map(VABufferID id, void **out) {
        auto *b = buffer(id);
        if (!b) return VA_STATUS_ERROR_INVALID_BUFFER;
        *out = b->data.get();
        return VA_STATUS_SUCCESS;
    }
    VAStatus unmap(VABufferID id) {
        return buffer(id) ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_BUFFER;
    }

    VAStatus begin(VAContextID id, VASurfaceID target) {
        auto *c = context(id);
        auto *s = surface(target);
        if (!c || !c->video || c->target != VA_INVALID_ID) return VA_STATUS_ERROR_INVALID_CONTEXT;
        if (!s || s->width != c->width || s->height != c->height) return VA_STATUS_ERROR_INVALID_SURFACE;
        if (s->state == Surface::rendering) return VA_STATUS_ERROR_SURFACE_BUSY;
        if (auto error = c->finish()) return error;
        if (auto error = retire(target, *s)) return error;
        c->target = target;
        c->error = VA_STATUS_SUCCESS;
        c->packet = { md_video_packet(c->video), MD_PACKET_MAX, 0 };
        c->params = VA_INVALID_ID;
        c->avc.has_matrix = c->hevc.has_matrix = false;
        c->avc.slices = c->hevc.slices = 0;
        c->picture = false;
        c->slice = 0;
        s->state = Surface::rendering;
        return VA_STATUS_SUCCESS;
    }

    // VA describes the refresh of AV1 reference slots in the next picture.
    // A read before then materializes the surface without changing the DPB.
    // If a later picture needs it as a reference, update the DPB only; never
    // write again to a surface that the caller has already exported.
    VAStatus complete(Context &c, const video::Av1::Picture *next, bool wait = true) {
        if (auto error = c.finish(wait)) return error;
        auto &p = c.pending;
        if (p.target == VA_INVALID_ID) return VA_STATUS_SUCCESS;
        auto &s = surfaces[p.target];
        if (!next && s.state != Surface::deferred) return VA_STATUS_SUCCESS;
        unsigned mask = c.av1.refresh(next);
        c.av1.commit(md_video_packet(c.video), mask);
        if (s.state == Surface::deferred) {
            if (auto error = c.enqueue(s, p.target, p.bytes, p.attach)) return error;
        } else if (mask && md_video_reference(c.video, p.bytes)) return c.fail_decode();
        if (next) p = {};
        return c.finish(wait);
    }

    VAStatus retire(VASurfaceID id, Surface &s) {
        auto *c = context(s.owner);
        if (!c) return VA_STATUS_SUCCESS;
        if (c->pending.target != id)
            return c->submitted == &s ? c->finish() : VA_STATUS_SUCCESS;
        auto result = complete(*c, nullptr);
        c->pending = {};
        return result;
    }

    template <typename Format>
    VAStatus picture_buffer(Context &c, Format &codec, VABufferID id, const Buffer &b) {
        using Slice = typename Format::Slice;
        switch (b.type) {
            case VAPictureParameterBufferType:
                if (c.picture || b.bytes != sizeof(codec.picture)) return VA_STATUS_ERROR_INVALID_BUFFER;
                if constexpr (std::is_same_v<Format, video::Av1>) {
                    video::Av1::Picture next;
                    memcpy(&next, b.data.get(), sizeof(next));
                    if (next.current_frame != c.target) return VA_STATUS_ERROR_INVALID_SURFACE;
                    if (auto error = complete(c, &next)) return error;
                    codec.picture = next;
                    if (!codec.header(c.packet, c.width, c.height)) return VA_STATUS_ERROR_DECODING_ERROR;
                } else {
                    memcpy(&codec.picture, b.data.get(), b.bytes);
                }
                c.picture = true;
                break;
            case VAIQMatrixBufferType:
                if constexpr (std::is_same_v<Format, video::Av1>) return VA_STATUS_ERROR_INVALID_BUFFER;
                else {
                    if (codec.slices || b.bytes != sizeof(codec.matrix)) return VA_STATUS_ERROR_INVALID_BUFFER;
                    memcpy(&codec.matrix, b.data.get(), b.bytes);
                    codec.has_matrix = true;
                }
                break;
            case VASliceParameterBufferType:
                if (c.params != VA_INVALID_ID || b.bytes % sizeof(Slice))
                    return VA_STATUS_ERROR_INVALID_BUFFER;
                c.params = id;
                break;
            case VASliceDataBufferType: {
                const Buffer *params = buffer(c.params);
                c.params = VA_INVALID_ID;
                if (!c.picture || !params || params->owner != b.owner ||
                    params->type != VASliceParameterBufferType ||
                    params->bytes % sizeof(Slice)) return VA_STATUS_ERROR_INVALID_BUFFER;
                for (unsigned offset = 0; offset < params->bytes; offset += sizeof(Slice)) {
                    Slice sl;
                    memcpy(&sl, params->data.get() + offset, sizeof(sl));
                    if (sl.slice_data_flag != VA_SLICE_DATA_FLAG_ALL ||
                        sl.slice_data_offset > b.bytes || sl.slice_data_size > b.bytes - sl.slice_data_offset)
                        return VA_STATUS_ERROR_INVALID_BUFFER;
                    auto *data = b.data.get() + sl.slice_data_offset;
                    if constexpr (std::is_same_v<Format, video::Av1>) {
                        if (!codec.tile(c.packet, sl, data)) return VA_STATUS_ERROR_DECODING_ERROR;
                    } else if (!codec.append(c.packet, profiles[c.type].avc, c.width, c.height, sl, data))
                        return VA_STATUS_ERROR_DECODING_ERROR;
                }
                break;
            }
            default: return VA_STATUS_ERROR_INVALID_BUFFER;
        }
        return VA_STATUS_SUCCESS;
    }

    VAStatus render(VAContextID id, VABufferID *ids, int n) {
        auto *c = context(id);
        if (!c || !surface(c->target)) return VA_STATUS_ERROR_INVALID_CONTEXT;
        if (!c->error) c->error = submit(c, id, ids, n);
        return c->error;
    }

    VAStatus submit(Context *c, VAContextID id, VABufferID *ids, int n) {
        if (n < 0 || (n && !ids)) return VA_STATUS_ERROR_INVALID_PARAMETER;
        for (int i = 0; i < n; i++) {
            auto *b = buffer(ids[i]);
            if (!b || b->owner != id) return VA_STATUS_ERROR_INVALID_BUFFER;
            if (profiles[c->type].avc) {
                if (auto error = picture_buffer(*c, c->avc, ids[i], *b)) return error;
                continue;
            }
            if (c->type == MD_HEVC_MAIN) {
                if (auto error = picture_buffer(*c, c->hevc, ids[i], *b)) return error;
                continue;
            }
            if (c->type == MD_AV1) {
                if (auto error = picture_buffer(*c, c->av1, ids[i], *b)) return error;
                continue;
            }
            switch (b->type) {
                case VAPictureParameterBufferType: {
                    VADecPictureParameterBufferVP9 p;
                    if (c->picture || b->bytes != sizeof(p)) return VA_STATUS_ERROR_INVALID_BUFFER;
                    memcpy(&p, b->data.get(), sizeof(p));
                    if (p.profile || p.bit_depth != 8 ||
                        p.frame_width != c->width || p.frame_height != c->height)
                        return VA_STATUS_ERROR_DECODING_ERROR;
                    c->picture = true;
                    break;
                }
                case VASliceParameterBufferType: {
                    VASliceParameterBufferVP9 p;
                    if (b->bytes != sizeof(p)) return VA_STATUS_ERROR_INVALID_BUFFER;
                    memcpy(&p, b->data.get(), sizeof(p));
                    if (p.slice_data_offset || p.slice_data_flag != VA_SLICE_DATA_FLAG_ALL ||
                        c->slice) return VA_STATUS_ERROR_INVALID_PARAMETER;
                    c->slice = p.slice_data_size;
                    break;
                }
                case VASliceDataBufferType:
                    if (c->packet.size || !c->packet.append(b->data.get(), b->bytes))
                        return VA_STATUS_ERROR_INVALID_BUFFER;
                    break;
                default: return VA_STATUS_ERROR_INVALID_BUFFER;
            }
        }
        return VA_STATUS_SUCCESS;
    }

    VAStatus end(VAContextID id) {
        auto *c = context(id);
        if (!c) return VA_STATUS_ERROR_INVALID_CONTEXT;
        unsigned target = c->target;
        c->target = VA_INVALID_ID;
        auto *s = surface(target);
        unsigned bytes = c->type == MD_VP9 ? c->slice : c->packet.size;
        if (!s) return VA_STATUS_ERROR_INVALID_SURFACE;
        s->state = Surface::failed;
        if (c->error) return c->error;
        if (!c->picture || c->params != VA_INVALID_ID ||
            !bytes || bytes > c->packet.size) return VA_STATUS_ERROR_INVALID_PARAMETER;
        if (!s->allocate(render_fd)) return VA_STATUS_ERROR_ALLOCATION_FAILED;
        if (c->type == MD_AV1) {
            if (c->av1.tiles != c->av1.count()) return VA_STATUS_ERROR_INVALID_BUFFER;
            if (!c->av1.key()) {
                c->pending = {target, bytes, s->owner != id};
                s->owner = id;
                s->state = Surface::deferred;
                return VA_STATUS_SUCCESS;
            }
            c->av1.commit(c->packet.data, 255);
        }
        if (auto error = c->enqueue(*s, target, bytes, s->owner != id)) return error;
        s->owner = id;
        return VA_STATUS_SUCCESS;
    }

    VAStatus observe(Surface &s, bool wait) {
        if (s.state == Surface::deferred) return complete(contexts[s.owner], nullptr, wait);
        if (s.state == Surface::queued) return contexts[s.owner].finish(wait);
        if (s.state == Surface::failed) return VA_STATUS_ERROR_DECODING_ERROR;
        if (wait && s.state == Surface::rendering) return VA_STATUS_ERROR_SURFACE_BUSY;
        return VA_STATUS_SUCCESS;
    }
    VAStatus sync(VASurfaceID id) {
        auto *s = surface(id);
        return s ? observe(*s, true) : VA_STATUS_ERROR_INVALID_SURFACE;
    }
    VAStatus status(VASurfaceID id, VASurfaceStatus *out) {
        auto *s = surface(id);
        if (!s) return VA_STATUS_ERROR_INVALID_SURFACE;
        if (auto error = observe(*s, false)) return error;
        *out = s->state == Surface::ready ? VASurfaceReady : VASurfaceRendering;
        return VA_STATUS_SUCCESS;
    }

    VAStatus create_image(VAImageFormat *format, int w, int h, VAImage *out) {
        if (format->fourcc != VA_FOURCC_NV12 || !md_video_size(w, h))
            return VA_STATUS_ERROR_INVALID_IMAGE_FORMAT;
        unsigned size = w * h * 3 / 2;
        VABufferID id;
        if (auto error = allocate(VA_INVALID_ID, VAImageBufferType, size, nullptr, &id))
            return error;
        VAImage &img = buffers[id].image;
        img = {};
        img.image_id = img.buf = id;
        img.format = nv12;
        img.width = w;
        img.height = h;
        img.data_size = size;
        img.num_planes = 2;
        img.pitches[0] = img.pitches[1] = w;
        img.offsets[1] = w * h;
        *out = img;
        return VA_STATUS_SUCCESS;
    }
    VAStatus destroy_image(VAImageID id) {
        if (!buffer(id) || buffers[id].type != VAImageBufferType) return VA_STATUS_ERROR_INVALID_IMAGE;
        return destroy_buffer(id);
    }
    VAStatus get_image(VASurfaceID sid, int x, int y, unsigned w, unsigned h, VAImageID id) {
        if (auto error = sync(sid)) return error;
        auto &s = surfaces[sid];
        if (!s.allocate(render_fd)) return VA_STATUS_ERROR_ALLOCATION_FAILED;
        auto *b = buffer(id);
        if (!b || b->type != VAImageBufferType) return VA_STATUS_ERROR_INVALID_IMAGE;
        if (x || y || w != s.width || h != s.height || b->image.width != w || b->image.height != h)
            return VA_STATUS_ERROR_INVALID_PARAMETER;
        unsigned size = md_bytes(w, h);
        auto *src = static_cast<uint8_t *>(mmap(nullptr, size, PROT_READ, MAP_SHARED, s.fd, 0));
        if (src == MAP_FAILED) return VA_STATUS_ERROR_OPERATION_FAILED;
        dma_buf_sync access = { DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ };
        int result = ioctl(s.fd, DMA_BUF_IOCTL_SYNC, &access);
        if (!result) {
            for (unsigned row = 0; row < h * 3 / 2; row++) {
                unsigned offset = row < h ? row * md_pitch(w) :
                    md_uv_offset(w, h) + (row - h) * md_pitch(w);
                memcpy(b->data.get() + row * w, src + offset, w);
            }
            access.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ;
            result = ioctl(s.fd, DMA_BUF_IOCTL_SYNC, &access);
        }
        munmap(src, size);
        return result ? VA_STATUS_ERROR_OPERATION_FAILED : VA_STATUS_SUCCESS;
    }

    VAStatus export_frame(VASurfaceID id, uint32_t type, uint32_t flags, void *out) {
        if (type != VA_SURFACE_ATTRIB_MEM_TYPE_DRM_PRIME_2)
            return VA_STATUS_ERROR_UNSUPPORTED_MEMORY_TYPE;
        constexpr uint32_t layers = VA_EXPORT_SURFACE_SEPARATE_LAYERS | VA_EXPORT_SURFACE_COMPOSED_LAYERS;
        if (!out || (flags & layers) == layers || (flags & ~(layers | VA_EXPORT_SURFACE_READ_WRITE)))
            return VA_STATUS_ERROR_INVALID_PARAMETER;
        // Export transfers a handle, not readiness. VA clients synchronize
        // before external reads, including handles exported before decode.
        if (!surface(id)) return VA_STATUS_ERROR_INVALID_SURFACE;
        auto &s = surfaces[id];
        if (!s.allocate(render_fd)) return VA_STATUS_ERROR_ALLOCATION_FAILED;
        auto &d = *static_cast<VADRMPRIMESurfaceDescriptor *>(out);
        d = {};
        d.fourcc = VA_FOURCC_NV12;
        d.width = s.width;
        d.height = s.height;
        d.num_objects = 1;
        auto &obj = d.objects[0];
        obj.fd = fcntl(s.fd, F_DUPFD_CLOEXEC, 3);
        if (obj.fd < 0) return VA_STATUS_ERROR_OPERATION_FAILED;
        obj.size = md_bytes(s.width, s.height);
        obj.drm_format_modifier = DRM_FORMAT_MOD_LINEAR;
        unsigned pitch = md_pitch(s.width), offset = md_uv_offset(s.width, s.height);
        d.layers[0].pitch[0] = pitch;
        if (flags & VA_EXPORT_SURFACE_COMPOSED_LAYERS) {
            d.num_layers = 1;
            d.layers[0].drm_format = DRM_FORMAT_NV12;
            d.layers[0].num_planes = 2;
            d.layers[0].pitch[1] = pitch;
            d.layers[0].offset[1] = offset;
        } else {
            d.num_layers = 2;
            d.layers[0].drm_format = DRM_FORMAT_R8;
            d.layers[1].drm_format = DRM_FORMAT_GR88;
            d.layers[0].num_planes = d.layers[1].num_planes = 1;
            d.layers[1].pitch[0] = pitch;
            d.layers[1].offset[0] = offset;
        }
        return VA_STATUS_SUCCESS;
    }
};

const md_video_catalog &catalog(Display d) {
    return static_cast<Driver *>(d->pDriverData)->caps;
}

template <typename... Args>
VAStatus unsupported(Args...) { return VA_STATUS_ERROR_UNIMPLEMENTED; }

// Serialize object table access within a display, never across independent clients.
template <auto method, typename... Args>
void install(VAStatus (*&slot)(Display, Args...)) {
    slot = [](Display display, Args... args) -> VAStatus {
        auto *driver = static_cast<Driver *>(display->pDriverData);
        std::lock_guard guard(driver->lock);
        return (driver->*method)(args...);
    };
}
} // namespace

#define VA_ENTRY_IMPL(major, minor) __vaDriverInit_##major##_##minor
#define VA_ENTRY(major, minor) VA_ENTRY_IMPL(major, minor)
extern "C" VAStatus VA_ENTRY(VA_MAJOR_VERSION, VA_MINOR_VERSION)(Display d) {
    if (!d->drm_state) return VA_STATUS_ERROR_UNIMPLEMENTED;
    int fd = static_cast<drm_state *>(d->drm_state)->fd;
    md_video_catalog caps;
    if (!md_video_device(fd) || md_video_query(fd, &caps))
        return VA_STATUS_ERROR_UNIMPLEMENTED;
    int available = 0;
    for (unsigned i = 0; i < MD_PROFILES; ++i) available += caps.profiles[i].max_width != 0;
    if (!available) return VA_STATUS_ERROR_UNIMPLEMENTED;
    d->pDriverData = new (std::nothrow) Driver;
    if (!d->pDriverData) return VA_STATUS_ERROR_ALLOCATION_FAILED;
    auto *driver = static_cast<Driver *>(d->pDriverData);
    driver->render_fd = fd;
    driver->caps = caps;
    d->version_major = VA_MAJOR_VERSION;
    d->version_minor = VA_MINOR_VERSION;
    d->str_vendor = "MagicDesk MediaCodec";
    d->max_profiles = available;
    d->max_entrypoints = d->max_image_formats = d->max_subpic_formats = 1;
    d->max_attributes = 3;
    auto &v = *d->vtable;
    v.vaTerminate = [](Display ctx) -> VAStatus {
        delete static_cast<Driver *>(ctx->pDriverData);
        ctx->pDriverData = nullptr;
        return VA_STATUS_SUCCESS;
    };
    v.vaQueryConfigProfiles = [](Display ctx, VAProfile *out, int *count) -> VAStatus {
        *count = 0;
        for (unsigned i = 0; i < MD_PROFILES; ++i)
            if (supported(ctx, i + 1)) out[(*count)++] = profiles[i].va;
        return VA_STATUS_SUCCESS;
    };
    v.vaQueryConfigEntrypoints = [](Display ctx, VAProfile p, VAEntrypoint *out, int *count) -> VAStatus {
        *count = config_id(ctx, p) != VA_INVALID_ID;
        if (*count) *out = entry;
        return check(ctx, p, entry);
    };
    v.vaGetConfigAttributes = query;
    v.vaCreateConfig = [](Display ctx, VAProfile p, VAEntrypoint e, VAConfigAttrib *attrs,
                          int count, VAConfigID *out) -> VAStatus {
        if (auto error = check(ctx, p, e)) return error;
        for (int i = 0; i < count; ++i)
            if (attrs[i].type != VAConfigAttribRTFormat || attrs[i].value != VA_RT_FORMAT_YUV420)
                return VA_STATUS_ERROR_ATTR_NOT_SUPPORTED;
        *out = config_id(ctx, p);
        return VA_STATUS_SUCCESS;
    };
    v.vaDestroyConfig = [](Display ctx, VAConfigID id) -> VAStatus {
        return supported(ctx, id) ? VA_STATUS_SUCCESS : VA_STATUS_ERROR_INVALID_CONFIG;
    };
    v.vaQueryConfigAttributes = [](Display ctx, VAConfigID id, VAProfile *p, VAEntrypoint *e,
                                   VAConfigAttrib *attrs, int *count) -> VAStatus {
        if (!supported(ctx, id)) return VA_STATUS_ERROR_INVALID_CONFIG;
        *p = profiles[id - 1].va;
        *e = entry;
        *count = 1;
        *attrs = {VAConfigAttribRTFormat, VA_RT_FORMAT_YUV420};
        return VA_STATUS_SUCCESS;
    };
    v.vaQuerySurfaceAttributes = surface_attributes;
    install<&Driver::legacy_surfaces>(v.vaCreateSurfaces);
    install<&Driver::create_surfaces>(v.vaCreateSurfaces2);
    install<&Driver::destroy_surfaces>(v.vaDestroySurfaces);
    install<&Driver::create_context>(v.vaCreateContext);
    install<&Driver::destroy_context>(v.vaDestroyContext);
    install<&Driver::create_buffer>(v.vaCreateBuffer);
    v.vaBufferSetNumElements = unsupported;
    install<&Driver::map>(v.vaMapBuffer);
    install<&Driver::unmap>(v.vaUnmapBuffer);
    install<&Driver::destroy_buffer>(v.vaDestroyBuffer);
    install<&Driver::begin>(v.vaBeginPicture);
    install<&Driver::render>(v.vaRenderPicture);
    install<&Driver::end>(v.vaEndPicture);
    install<&Driver::sync>(v.vaSyncSurface);
    install<&Driver::status>(v.vaQuerySurfaceStatus);
    install<&Driver::export_frame>(v.vaExportSurfaceHandle);
    v.vaQueryImageFormats = [](Display, VAImageFormat *formats, int *count) -> VAStatus {
        *formats = nv12;
        *count = 1;
        return VA_STATUS_SUCCESS;
    };
    install<&Driver::create_image>(v.vaCreateImage);
    install<&Driver::get_image>(v.vaGetImage);
    install<&Driver::destroy_image>(v.vaDestroyImage);
    v.vaDeriveImage = unsupported;
    v.vaPutImage = unsupported;
    v.vaPutSurface = unsupported;
    v.vaSetImagePalette = unsupported;
    v.vaQuerySubpictureFormats = [](Display, VAImageFormat *, unsigned *, unsigned *n) -> VAStatus {
        *n = 0;
        return VA_STATUS_SUCCESS;
    };
    v.vaCreateSubpicture = unsupported;
    v.vaDestroySubpicture = unsupported;
    v.vaSetSubpictureImage = unsupported;
    v.vaSetSubpictureChromakey = unsupported;
    v.vaSetSubpictureGlobalAlpha = unsupported;
    v.vaAssociateSubpicture = unsupported;
    v.vaDeassociateSubpicture = unsupported;
    v.vaQueryDisplayAttributes = unsupported;
    v.vaGetDisplayAttributes = unsupported;
    v.vaSetDisplayAttributes = unsupported;
    return VA_STATUS_SUCCESS;
}
