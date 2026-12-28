#define _GNU_SOURCE
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <libdrm/drm_fourcc.h>
#include <linux/dma-buf.h>
#include <linux/dma-heap.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

#define CHECK(test) do { if (!(test)) { \
    fprintf(stderr, "%d: %s (EGL %#x GL %#x)\n", __LINE__, #test, eglGetError(), glGetError()); \
    exit(1); } } while (0)

enum { WIDTH = 1920, HEIGHT = 1080, PITCH = 2048, UV = PITCH * 1088,
       SIZE = UV + PITCH * 544 };

static void verify(EGLDisplay display, int fd, int chroma) {
    int shift = chroma ? 1 : 0;
    EGLint attrs[] = {
        EGL_WIDTH, WIDTH >> shift, EGL_HEIGHT, HEIGHT >> shift,
        EGL_LINUX_DRM_FOURCC_EXT, chroma ? DRM_FORMAT_GR88 : DRM_FORMAT_R8,
        EGL_DMA_BUF_PLANE0_FD_EXT, fd, EGL_DMA_BUF_PLANE0_PITCH_EXT, PITCH,
        EGL_DMA_BUF_PLANE0_OFFSET_EXT, chroma ? UV : 0,
        EGL_DMA_BUF_PLANE0_MODIFIER_LO_EXT, 0, EGL_DMA_BUF_PLANE0_MODIFIER_HI_EXT, 0,
        EGL_NONE
    };
    PFNEGLCREATEIMAGEKHRPROC create = (void *)eglGetProcAddress("eglCreateImageKHR");
    PFNEGLDESTROYIMAGEKHRPROC destroy = (void *)eglGetProcAddress("eglDestroyImageKHR");
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC target =
        (void *)eglGetProcAddress("glEGLImageTargetTexture2DOES");
    CHECK(create && destroy && target);
    EGLImage image = create(display, EGL_NO_CONTEXT, EGL_LINUX_DMA_BUF_EXT, NULL, attrs);
    CHECK(image != EGL_NO_IMAGE);
    GLuint tex, fbo;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    target(GL_TEXTURE_2D, image);
    CHECK(glGetError() == GL_NO_ERROR);
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    CHECK(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE);
    for (int y = 0; y < HEIGHT >> shift; y += 7) {
        int x = (y * 31) % (WIDTH >> shift);
        uint8_t pixel[4];
        glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        CHECK(glGetError() == GL_NO_ERROR);
        CHECK(pixel[0] == (uint8_t)(chroma ? y + x + 128 : y - x));
        if (chroma) CHECK(pixel[1] == (uint8_t)(x - y + 49));
    }
    printf("%s: pixels OK\n", chroma ? "GR88" : "R8");
    glDeleteFramebuffers(1, &fbo);
    glDeleteTextures(1, &tex);
    CHECK(destroy(display, image));
}

int main(void) {
    EGLDisplay dpy = eglGetPlatformDisplay(EGL_PLATFORM_SURFACELESS_MESA, NULL, NULL);
    CHECK(eglInitialize(dpy, NULL, NULL));
    EGLint attrs[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    EGLContext ctx = eglCreateContext(dpy, EGL_NO_CONFIG_KHR, EGL_NO_CONTEXT, attrs);
    CHECK(ctx != EGL_NO_CONTEXT);
    CHECK(eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, ctx));
    printf("%s\n", glGetString(GL_RENDERER));
    int heap = open("/dev/dma_heap/system", O_RDONLY | O_CLOEXEC);
    CHECK(heap >= 0);
    struct dma_heap_allocation_data alloc = { .len = SIZE, .fd_flags = O_RDWR | O_CLOEXEC };
    CHECK(!ioctl(heap, DMA_HEAP_IOCTL_ALLOC, &alloc));
    close(heap);
    int fd = alloc.fd;
    uint8_t *data = mmap(NULL, SIZE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    CHECK(data != MAP_FAILED);
    struct dma_buf_sync sync = { .flags = DMA_BUF_SYNC_WRITE | DMA_BUF_SYNC_START };
    CHECK(!ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync));
    for (int y = 0; y < HEIGHT; y++)
        for (int x = 0; x < WIDTH; x++) data[y * PITCH + x] = y - x;
    for (int y = 0; y < HEIGHT / 2; y++)
        for (int x = 0; x < WIDTH / 2; x++) {
            data[UV + y * PITCH + 2 * x] = y + x + 128;
            data[UV + y * PITCH + 2 * x + 1] = x - y + 49;
        }
    sync.flags = DMA_BUF_SYNC_WRITE | DMA_BUF_SYNC_END;
    CHECK(!ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync));
    CHECK(!munmap(data, SIZE));
    verify(dpy, fd, 0);
    verify(dpy, fd, 1);
    close(fd);
    eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(dpy, ctx);
    eglTerminate(dpy);
    return 0;
}
