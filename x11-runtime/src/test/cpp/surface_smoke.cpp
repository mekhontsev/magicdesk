#include <android/looper.h>
#include <media/NdkImageReader.h>
#include <stdio.h>
#include <string.h>
#include <sys/eventfd.h>
#include <unistd.h>
#include "x11_graphics.h"

// Headless Android integration: the server draws its RGB calibration pattern
// and the production host adapter presents it into a real BufferQueue.
static void check(bool result, const char* operation) {
    if (result) return;
    fprintf(stderr, "FAIL: %s\n", operation);
    _exit(1);
}

static void signalReady(void* context) {
    check(eventfd_write(*(int*)context, 1) == 0, "signal looper");
}

static void waitReady(int fd) {
    // EVENT_WAIT: server startup or image delivery; no progress is a test failure.
    for (;;) {
        int event = ALooper_pollOnce(10000, nullptr, nullptr, nullptr);
        if (event == 1) break;
        check(event == ALOOPER_POLL_CALLBACK || event == ALOOPER_POLL_WAKE, "looper timeout or failure");
    }
    eventfd_t value;
    check(eventfd_read(fd, &value) == 0, "consume signal");
}

static bool hasPattern(AImage* image) {
    uint8_t* pixels;
    int bytes, width, height, stride, step;
    check(!AImage_getWidth(image, &width) && !AImage_getHeight(image, &height) &&
          !AImage_getPlaneData(image, 0, &pixels, &bytes) &&
          !AImage_getPlaneRowStride(image, 0, &stride) &&
          !AImage_getPlanePixelStride(image, 0, &step) && step >= 3 &&
          bytes >= (height - 1) * stride + (width - 1) * step + 3, "read RGB image");
    int counts[3]{}, first[] = {width, width, width};
    for (int y = 0; y < height; ++y)
        for (int x = 0; x < width; ++x) {
            const uint8_t* p = pixels + y * stride + x * step;
            for (int i = 0; i < 3; ++i)
                if (p[i] > 230 && p[(i+1)%3] < 25 && p[(i+2)%3] < 25) {
                    if (first[i] > x) first[i] = x;
                    ++counts[i];
                }
        }
    return counts[0] > 50 && counts[1] > 50 && counts[2] > 50 &&
           first[0] < first[1] && first[1] < first[2];
}

int main(int argc, char** argv) {
    bool software = argc == 2 && !strcmp(argv[1], "software");
    ALooper* looper = ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS);
    int fd = eventfd(0, EFD_CLOEXEC);
    check(fd >= 0 && ALooper_addFd(looper, fd, 1, ALOOPER_EVENT_INPUT, nullptr, nullptr) == 1, "looper");
    LorieServerCallbacks server = {
        .ready = [](void* context, const char*) { signalReady(context); },
        .windowSize = [](const LorieWindowConstraints*, int*, int*) {}
    };
    const char* args[] = {"-noreset", "-check-drawing", "-displayfd", "1"};
    check(lorieServerStart(4, args, &server, &fd), "start server");
    waitReady(fd);
    LorieCallbacks callbacks = {
        .frame = [](void*, uint32_t, uint32_t, int, int, bool) {},
        .disconnected = [](void*) { check(false, "unexpected disconnect"); },
        .window = [](void*, uint32_t, const LorieWindowInfo*) {},
        .windowsCommitted = [](void*) {},
        .data = [](void*, int, int, uint32_t, uint32_t, uint32_t, uint32_t, int, int, const char*, int file) {
            if (file >= 0) close(file);
        },
        .inspectionNode = [](void*, uint32_t, const LorieInspectionNode*) {},
        .inspectionDone = [](void*, uint32_t, const LorieInspectionResult*) {}
    };
    auto* connection = lorieConnectionCreate(&callbacks, nullptr, magicDeskX11Graphics(software));
    check(connection, "create renderer");
    fprintf(stderr, "%s\n", lorieConnectionGraphicsDescription(connection));
    for (int i = 0; i < 2; ++i) {
        check(lorieConnectionConnect(connection, lorieServerConnect()), "connect");
        AImageReader* reader;
        ANativeWindow* surface;
        check(!AImageReader_new(480 + i * 160, 320, AIMAGE_FORMAT_RGBA_8888, 3, &reader) &&
              !AImageReader_getWindow(reader, &surface), "create reader");
        AImageReader_ImageListener listener = {&fd, [](void* context, AImageReader*) { signalReady(context); }};
        check(!AImageReader_setImageListener(reader, &listener), "register listener");
        lorieOutputBind(connection, 1, 0);
        check(lorieConnectionSurface(connection, 1, surface, false), "attach");
        lorieOutputResize(connection, 1, 0, 480 + i * 160, 320);
        bool seen = false;
        while (!seen) {
            waitReady(fd);
            AImage* image = nullptr;
            if (AImageReader_acquireLatestImage(reader, &image) != AMEDIA_OK) continue;
            seen = hasPattern(image);
            AImage_delete(image);
        }
        fprintf(stderr, "PASS RGB output %d\n", i + 1);
        check(lorieConnectionSurface(connection, 1, nullptr, true), "release");
        lorieOutputRelease(connection, 1, 0);
        AImageReader_delete(reader);
    }
    lorieConnectionDestroy(connection);
    lorieServerStop();
    for (;;) ALooper_pollOnce(-1, nullptr, nullptr, nullptr);
}
