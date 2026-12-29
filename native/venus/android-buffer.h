/* Host allocation for virglrenderer when Vulkan supports DMA-BUF import
 * but cannot export allocations. See THIRD_PARTY_NOTICES.md. */
#pragma once

#include <android/hardware_buffer.h>
#include <fcntl.h>
#include <linux/dma-heap.h>
#include <sys/ioctl.h>
#include "../magicdesk_fd_message.h"

static int cached_heap, uncached_heap;

static void open_dma_heaps(void) {
    cached_heap = open("/dev/dma_heap/system", O_RDONLY | O_CLOEXEC);
    uncached_heap = open("/dev/dma_heap/system-uncached", O_RDONLY | O_CLOEXEC);
}

/* The public NDK can send a BLOB handle over a local socket. Keep only the
 * backing buffer, never the allocator's other descriptors. */
static int blob_fd(size_t bytes) {
    if (bytes > UINT32_MAX) return -1;
    AHardwareBuffer_Desc desc = {
        .width = (uint32_t)bytes, .height = 1, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_BLOB,
        .usage = AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN |
                 AHARDWAREBUFFER_USAGE_GPU_DATA_BUFFER,
    };
    AHardwareBuffer *buffer;
    if (AHardwareBuffer_allocate(&desc, &buffer)) return -1;
    int pair[2], fd = -1;
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, pair) == 0) {
        if (!AHardwareBuffer_sendHandleToUnixSocket(buffer, pair[0])) {
            char payload[4096];
            int fds[MD_MAX_RIGHTS], count;
            ssize_t n;
            do {
                n = md_recv_fds(pair[1], payload, sizeof(payload), 0, fds, MD_MAX_RIGHTS, &count);
            } while (n < 0 && errno == EINTR);
            if (n > 0 && count) fd = fds[0];
            for (int i = 1; i < count; ++i) close(fds[i]);
        }
        close(pair[0]);
        close(pair[1]);
    }
    AHardwareBuffer_release(buffer);
    return fd;
}

static int android_dma_buf(VkDeviceSize bytes, bool cached) {
    static once_flag once = ONCE_FLAG_INIT;
    call_once(&once, open_dma_heaps);
    size_t mask = (size_t)getpagesize() - 1;
    if (!bytes || bytes > SIZE_MAX - mask) return -1;
    size_t size = (bytes + mask) & ~mask;
    int heap = !cached && uncached_heap >= 0 ? uncached_heap : cached_heap;
    if (heap >= 0) {
        struct dma_heap_allocation_data allocation = { .len = size, .fd_flags = O_RDWR | O_CLOEXEC };
        if (!ioctl(heap, DMA_HEAP_IOCTL_ALLOC, &allocation)) return allocation.fd;
    }
    return blob_fd(size);
}
