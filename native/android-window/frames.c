#define _GNU_SOURCE
#include "window.h"
#include "pixels.h"
#include "../../hosted-runtime/src/main/cpp/android_keycodes.h"
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

#define METHOD(name) Java_io_github_mekhontsev_magicdesk_AndroidWindowFrames_##name

static void failure(JNIEnv *env, const char *why) {
    jclass exception = (*env)->FindClass(env, "java/io/IOException");
    if (exception) (*env)->ThrowNew(env, exception, why);
}

static bool publish(JNIEnv *env, int socket, struct md_packet *message, int fd) {
    struct iovec vec = {message, sizeof(*message)};
    struct msghdr msg = {.msg_iov = &vec, .msg_iovlen = 1};
    union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } control = {0};
    if (fd >= 0) {
        msg.msg_control = control.bytes;
        msg.msg_controllen = sizeof(control.bytes);
        struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(fd));
        memcpy(CMSG_DATA(c), &fd, sizeof(fd));
    }
    ssize_t n;
    do { n = sendmsg(socket, &msg, MSG_DONTWAIT | MSG_NOSIGNAL); } while (n < 0 && errno == EINTR);
    if (n == sizeof(*message)) return true;
    failure(env, n < 0 ? strerror(errno) : "Incomplete Android window message");
    return false;
}

JNIEXPORT void JNICALL METHOD(exportDrag)(JNIEnv *env, jclass type, jint socket, jint id, jboolean offer,
        jboolean text, jint fd) {
    (void)type;
    struct md_packet p = {offer ? MD_EXPORT_OFFER : MD_EXPORT_RESULT, id, text, 0};
    publish(env, socket, &p, fd);
}

JNIEXPORT void JNICALL METHOD(content)(JNIEnv *env, jclass type, jint socket, jint fd, jboolean clipboard) {
    (void)type;
    struct md_packet p = {.type = clipboard ? MD_CLIPBOARD : MD_DROP_FD};
    publish(env, socket, &p, fd);
}

JNIEXPORT jobject JNICALL METHOD(allocate)(JNIEnv *env, jclass type, jint socket,
        jint generation, jint width, jint height) {
    (void)type;
    if (width < 320 || height < 320 || width > MD_MAX_SIDE || height > MD_MAX_SIDE || width * height > MD_MAX_PIXELS) {
        failure(env, "Invalid Android window extent");
        return NULL;
    }
    size_t size = (size_t)width * height * 4 * MD_SLOTS;
    int fd = memfd_create("MagicDesk window", MFD_ALLOW_SEALING | MFD_CLOEXEC);
    if (fd < 0 || ftruncate(fd, size) || fcntl(fd, F_ADD_SEALS, F_SEAL_SHRINK | F_SEAL_GROW | F_SEAL_SEAL)) {
        failure(env, strerror(errno));
        if (fd >= 0) close(fd);
        return NULL;
    }
    void *base = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    jobject buffer = NULL;
    if (base == MAP_FAILED) failure(env, strerror(errno));
    else {
        buffer = (*env)->NewDirectByteBuffer(env, base, size);
        struct md_packet p = {MD_POOL, generation, width, height};
        if (!buffer || !publish(env, socket, &p, fd)) {
            munmap(base, size);
            buffer = NULL;
        }
    }
    close(fd);
    return buffer;
}

JNIEXPORT void JNICALL METHOD(discard)(JNIEnv *env, jclass type, jobject pool) {
    (void)type;
    munmap((*env)->GetDirectBufferAddress(env, pool), (*env)->GetDirectBufferCapacity(env, pool));
}

JNIEXPORT void JNICALL METHOD(present)(JNIEnv *env, jclass type, jint socket, jobject pool,
        jint generation, jint slot, jobject pixels, jint width, jint height, jint stride) {
    (void)type;
    uint32_t *dst = (*env)->GetDirectBufferAddress(env, pool);
    const uint32_t *src = (*env)->GetDirectBufferAddress(env, pixels);
    if (!dst || !src || width < 1 || height < 1 || width > MD_MAX_SIDE || height > MD_MAX_SIDE || slot < 0
            || slot >= MD_SLOTS || stride < width * 4 || stride % 4
            || (*env)->GetDirectBufferCapacity(env, pixels) < (jlong)stride * (height - 1) + width * 4
            || (*env)->GetDirectBufferCapacity(env, pool) != (jlong)MD_SLOTS * width * height * 4) {
        failure(env, "Invalid Android window pixels");
        return;
    }
    md_window_pixels(dst + slot * width * height, src, width, height, stride / 4);
    struct md_packet p = {MD_FRAME, generation, slot, 0};
    publish(env, socket, &p, -1);
}

JNIEXPORT jint JNICALL METHOD(androidKey)(JNIEnv *env, jclass type, jint scan) {
    (void)env; (void)type;
    if (scan > 0) {
        for (size_t i = 0; i < sizeof(android_to_linux_keycode) / sizeof(*android_to_linux_keycode); ++i)
            if (android_to_linux_keycode[i] == scan) return i;
    }
    return 0;
}
