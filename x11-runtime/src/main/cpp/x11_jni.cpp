#include <jni.h>
#include <android/native_window_jni.h>
#include <cstdlib>
#include <cstring>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include "embedded.h"
#include "x11_graphics.h"
#include "android_keycodes.h"
#include "hosted_window_size.h"
#include "hosted_resize_rules.h"
#include "hosted_jni_methods.h"

#define JNI(name) Java_io_github_mekhontsev_magicdesk_x11_##name

namespace {
struct Connection {
    JNIEnv* env;
    JavaVM* vm;
    jobject owner;
    jmethodID frame, disconnected, window, windowRemoved, windows, data, cursor;
    jmethodID shell, shellState, presented, family, windowGesture;
    jclass managementClass;
    jmethodID managementConstructor;
    jclass inspectionNodeClass;
    jmethodID inspectionNodeConstructor, inspectionNode, inspectionDone;
    LorieConnection* native;
};

void throwState(JNIEnv* env, const char* message) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) { env->ThrowNew(cls, message); env->DeleteLocalRef(cls); }
}

const LorieCallbacks callbacks = {
    .frame = [](void* ptr, uint32_t output, uint32_t window, int width, int height, bool available) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) return;
        c->env->CallVoidMethod(c->owner, c->frame, (jint)output, (jint)window, width, height, available ? 1 : 0);
    },
    .disconnected = [](void* ptr) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) return;
        c->env->CallVoidMethod(c->owner, c->disconnected);
    },
    .window = [](void* ptr, uint32_t id, const LorieWindowInfo* info) {
        auto* c = (Connection*)ptr;
        JNIEnv* env = c->env;
        if (env->ExceptionCheck()) return;
        if (!info) {
            env->CallVoidMethod(c->owner, c->windowRemoved, (jint)id);
            return;
        }
        jintArray icon = nullptr;
        if (info->icon) {
            icon = env->NewIntArray(64 * 64);
            if (!icon) return;
            env->SetIntArrayRegion(icon, 0, 64 * 64, (const jint*)info->icon);
        }
        auto bytes = [env](const char* value) -> jbyteArray {
            if (env->ExceptionCheck()) return nullptr;
            jsize size = (jsize)strlen(value);
            jbyteArray result = env->NewByteArray(size);
            if (result) env->SetByteArrayRegion(result, 0, size, (const jbyte*)value);
            return result;
        };
        jbyteArray title = bytes(info->title);
        jbyteArray instance = bytes(info->instance);
        jbyteArray className = bytes(info->className);
        if (title && instance && className && !env->ExceptionCheck()) {
            const auto& state = info->management;
            jobject management = env->NewObject(c->managementClass, c->managementConstructor,
                    (jboolean)state.managed, (jint)state.request.serial,
                    (jboolean)state.request.fullscreen, (jboolean)state.actual.fullscreen,
                    (jint)state.maximized.serial, (jint)state.maximized.requested, (jint)state.maximized.actual,
                    (jint)state.interaction.serial, (jint)state.interaction.action, (jboolean)state.interaction.attention);
            if (management) {
                const auto& s = info->constraints;
                const auto& r = s.resize;
                jint values[] = {s.minWidth, s.minHeight,
                    s.maxWidth == LORIE_WINDOW_SIZE_LIMIT ? 0 : s.maxWidth,
                    s.maxHeight == LORIE_WINDOW_SIZE_LIMIT ? 0 : s.maxHeight,
                    r.baseWidth, r.baseHeight, r.widthIncrement > 0 ? r.widthIncrement : 1,
                    r.heightIncrement > 0 ? r.heightIncrement : 1,
                    r.minAspectX, r.minAspectY, r.maxAspectX, r.maxAspectY, r.aspectBaseWidth, r.aspectBaseHeight};
                jintArray limits = env->NewIntArray(14);
                if (limits) {
                    env->SetIntArrayRegion(limits, 0, 14, values);
                    if (!env->ExceptionCheck()) env->CallVoidMethod(c->owner, c->window, (jint)id, title, icon, (jboolean)info->mapped, (jint)info->role,
                        management, instance, className, (jint)info->parent, (jint)info->width, (jint)info->height,
                        limits);
                    env->DeleteLocalRef(limits);
                }
            }
            if (management) {
                env->DeleteLocalRef(management);
            }
        }
        if (title) env->DeleteLocalRef(title);
        if (icon) env->DeleteLocalRef(icon);
        if (instance) env->DeleteLocalRef(instance);
        if (className) env->DeleteLocalRef(className);
    },
    .windowsCommitted = [](void* ptr) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) return;
        c->env->CallVoidMethod(c->owner, c->windows);
    },
    .data = [](void* ptr, int operation, int channel, uint32_t serial, uint32_t offer,
            uint32_t output, uint32_t window, int x, int y, const char* type, int descriptor) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) { if (descriptor >= 0) close(descriptor); return; }
        jstring mime = c->env->NewStringUTF(type);
        if (!mime) { if (descriptor >= 0) close(descriptor); return; }
        c->env->CallVoidMethod(c->owner, c->data, operation, channel, (jint)serial, (jint)offer,
                (jint)output, (jint)window, x, y, mime, descriptor);
        c->env->DeleteLocalRef(mime);
    },
    .inspectionNode = [](void* ptr, uint32_t serial, const LorieInspectionNode* node) {
        auto* c = (Connection*)ptr;
        JNIEnv* env = c->env;
        if (env->ExceptionCheck()) return;
        jsize length = (jsize)strnlen(node->title, sizeof(node->title));
        jbyteArray title = env->NewByteArray(length);
        if (!title) return;
        env->SetByteArrayRegion(title, 0, length, (const jbyte*)node->title);
        if (env->ExceptionCheck()) { env->DeleteLocalRef(title); return; }
        jobject value = env->NewObject(c->inspectionNodeClass, c->inspectionNodeConstructor,
                (jint)node->id, (jint)node->parent, (jint)node->transientFor, (jint)node->leader,
                title, node->x, node->y, node->width, node->height, (jint)node->flags, (jint)node->type);
        if (value) {
            env->CallVoidMethod(c->owner, c->inspectionNode, (jint)serial, value);
            env->DeleteLocalRef(value);
        }
        env->DeleteLocalRef(title);
    },
    .inspectionDone = [](void* ptr, uint32_t serial, const LorieInspectionResult* result) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) return;
        c->env->CallVoidMethod(c->owner, c->inspectionDone, (jint)serial, (jint)result->window,
                (jint)result->focus, (jint)result->focusKind, result->screenWidth, result->screenHeight,
                (jint)result->count, (jboolean)result->found, (jboolean)result->truncated);
    },
    .cursor = [](void* ptr, uint32_t output, uint32_t window, const LorieCursorInfo* info, const uint32_t* pixels) {
        auto* c = (Connection*)ptr;
        JNIEnv* env = c->env;
        if (env->ExceptionCheck()) return;
        jintArray image = nullptr;
        jsize count = (jsize)lorieCursorPixelCount(info);
        if (count) {
            image = env->NewIntArray(count);
            if (!image) return;
            env->SetIntArrayRegion(image, 0, count, (const jint*)pixels);
        }
        if (!env->ExceptionCheck()) env->CallVoidMethod(c->owner, c->cursor, (jint)output, (jint)window,
                (jint)info->kind, (jint)info->width, (jint)info->height,
                (jint)info->hotspotX, (jint)info->hotspotY, image);
        if (image) env->DeleteLocalRef(image);
    },
    .shell = [](void* ptr, uint32_t owner, uint32_t window, const LorieShellInfo* info) {
        auto* c = (Connection*)ptr;
        JNIEnv* env = c->env;
        if (env->ExceptionCheck()) return;
        jintArray values = nullptr;
        if (info) {
            jint fields[23 + LORIE_SHELL_INPUT_LIMIT * 4] = {(jint)info->role, (jint)info->mapped,
                (jint)info->inputComplete, info->x, info->y, info->width, info->height,
                info->paint.left, info->paint.top, info->paint.right, info->paint.bottom};
            for (unsigned i = 0; i < 12; i++) fields[11+i] = (jint)info->strut[i];
            for (unsigned i = 0; i < info->inputCount; i++) {
                fields[23+4*i] = info->input[i].left; fields[24+4*i] = info->input[i].top;
                fields[25+4*i] = info->input[i].right; fields[26+4*i] = info->input[i].bottom;
            }
            int count = 23 + 4 * info->inputCount;
            values = env->NewIntArray(count);
            if (!values) return;
            env->SetIntArrayRegion(values, 0, count, fields);
        }
        if (!env->ExceptionCheck()) env->CallVoidMethod(c->owner, c->shell, (jint)owner, (jint)window, values);
        if (values) env->DeleteLocalRef(values);
    },
    .shellState = [](void* ptr, uint32_t owner, bool available) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) return;
        c->env->CallVoidMethod(c->owner, c->shellState, (jint)owner, (jboolean)available);
    },
    .family = [](void* ptr, uint32_t output, const LorieFamilyGeometry* info) {
        auto* c = (Connection*)ptr;
        JNIEnv* env = c->env;
        if (env->ExceptionCheck()) return;
        jint fields[7 + LORIE_SHELL_INPUT_LIMIT * 4] = {info->width, info->height,
            (jint)info->inputComplete, info->paint.left, info->paint.top, info->paint.right, info->paint.bottom};
        for (unsigned i = 0; i < info->inputCount; i++) {
            fields[7+4*i] = info->input[i].left; fields[8+4*i] = info->input[i].top;
            fields[9+4*i] = info->input[i].right; fields[10+4*i] = info->input[i].bottom;
        }
        int count = 7 + 4 * info->inputCount;
        jintArray values = env->NewIntArray(count);
        if (!values) return;
        env->SetIntArrayRegion(values, 0, count, fields);
        if (!env->ExceptionCheck()) env->CallVoidMethod(c->owner, c->family, (jint)output, values);
        env->DeleteLocalRef(values);
    },
    .presented = [](void* ptr, uint32_t output, uint32_t serial, bool success) {
        auto* c = (Connection*)ptr;
        JNIEnv* env = nullptr;
        bool attach = c->vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK;
        if (attach && c->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        if (!attach && env->ExceptionCheck()) return;
        env->CallVoidMethod(c->owner, c->presented, (jint)output, (jint)serial, (jboolean)success);
        if (env->ExceptionCheck()) { env->ExceptionDescribe(); env->ExceptionClear(); }
        if (attach) c->vm->DetachCurrentThread();
    },
    .windowGesture = [](void* ptr, uint32_t window, unsigned direction) {
        auto* c = (Connection*)ptr;
        if (c->env->ExceptionCheck()) return;
        c->env->CallVoidMethod(c->owner, c->windowGesture, (jint)window, (jint)direction);
    }
};

JavaVM* serverVm;
jobject server;
jmethodID readyMethod;
void serverReady(void*, const char* display) {
    JNIEnv* env = nullptr;
    if (serverVm->AttachCurrentThread(&env, nullptr) != JNI_OK) _exit(1);
    jstring value = env->NewStringUTF(display);
    if (value) {
        env->CallVoidMethod(server, readyMethod, value);
        env->DeleteLocalRef(value);
    }
    if (env->ExceptionCheck()) { env->ExceptionDescribe(); _exit(1); }
    serverVm->DetachCurrentThread();
}
void serverWindowSize(const LorieWindowConstraints* s, int* width, int* height) {
    hosted_window_size(s->minWidth, s->minHeight, s->maxWidth, s->maxHeight, width, height);
    const auto& r = s->resize;
    const HostedResizeRules rules = {r.baseWidth, r.baseHeight, r.widthIncrement, r.heightIncrement,
        r.minAspectX, r.minAspectY, r.maxAspectX, r.maxAspectY, r.aspectBaseWidth, r.aspectBaseHeight};
    hosted_resize_rules(&rules, s->minWidth, s->minHeight, s->maxWidth, s->maxHeight, width, height);
}
}

extern "C" JNIEXPORT jlong JNICALL JNI(X11Session_nativeCreate)(JNIEnv* env, jobject owner, jboolean softwareOnly) {
    auto* c = (Connection*)calloc(1, sizeof(Connection));
    if (!c) return 0;
    c->env = env;
    c->owner = env->NewGlobalRef(owner);
    const HostedJniMethod methods[] = {
        {"onNativeFrame", "(IIIII)V", &c->frame},
        {"onNativeShell", "(II[I)V", &c->shell},
        {"onNativeShellState", "(IZ)V", &c->shellState},
        {"onNativeFamily", "(I[I)V", &c->family},
        {"onNativePresented", "(IIZ)V", &c->presented},
        {"onNativeDisconnected", "()V", &c->disconnected},
        {"onNativeWindow", "(I[B[IZILio/github/mekhontsev/magicdesk/x11/X11WindowManagement;[B[BIII[I)V", &c->window},
        {"onNativeWindowRemoved", "(I)V", &c->windowRemoved},
        {"onNativeWindowsCommitted", "()V", &c->windows},
        {"onNativeWindowGesture", "(II)V", &c->windowGesture},
        {"onNativeData", "(IIIIIIIILjava/lang/String;I)V", &c->data},
        {"onNativeInspectionNode", "(ILio/github/mekhontsev/magicdesk/x11/X11WindowInspection$Node;)V", &c->inspectionNode},
        {"onNativeInspectionDone", "(IIIIIIIZZ)V", &c->inspectionDone},
        {"onNativeCursor", "(IIIIIII[I)V", &c->cursor},
    };
    auto constructor = [env](const char* name, const char* signature, jclass& global, jmethodID& init) {
        jclass local = env->FindClass(name);
        if (!local) return false;
        global = (jclass)env->NewGlobalRef(local);
        if (global) init = env->GetMethodID(local, "<init>", signature);
        env->DeleteLocalRef(local);
        return init != nullptr;
    };
    if (c->owner && env->GetJavaVM(&c->vm) == JNI_OK
            && hosted_jni_bind(env, owner, methods, sizeof(methods) / sizeof(methods[0]))
            && constructor("io/github/mekhontsev/magicdesk/x11/X11WindowManagement", "(ZIZZIIIIIZ)V",
                    c->managementClass, c->managementConstructor)
            && constructor("io/github/mekhontsev/magicdesk/x11/X11WindowInspection$Node", "(IIII[BIIIIII)V",
                    c->inspectionNodeClass, c->inspectionNodeConstructor)) {
        c->native = lorieConnectionCreate(&callbacks, c, magicDeskX11Graphics(softwareOnly));
    }
    if (c->native) return (jlong)c;
    if (c->owner) env->DeleteGlobalRef(c->owner);
    if (c->managementClass) env->DeleteGlobalRef(c->managementClass);
    if (c->inspectionNodeClass) env->DeleteGlobalRef(c->inspectionNodeClass);
    free(c);
    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL JNI(X11Session_nativeConnect)(JNIEnv*, jclass, jlong ptr, jint fd) {
    return lorieConnectionConnect(((Connection*)ptr)->native, fd);
}

extern "C" JNIEXPORT jstring JNICALL JNI(X11Session_nativeRendererDescription)(JNIEnv* env, jclass, jlong ptr) {
    return env->NewStringUTF(lorieConnectionGraphicsDescription(((Connection*)ptr)->native));
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeSurface)(JNIEnv* env, jclass, jlong ptr,
        jint output, jobject surface, jboolean release) {
    ANativeWindow* window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    if (surface && !window) { throwState(env, "Invalid X11 Surface"); return; }
    bool ok = lorieConnectionSurface(((Connection*)ptr)->native, output, window, release);
    if (window) ANativeWindow_release(window);
    if (!ok) throwState(env, "Cannot configure X11 output surface");
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeBind)(JNIEnv*, jclass, jlong ptr, jint output, jint window) {
    lorieOutputBind(((Connection*)ptr)->native, output, window);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeBindShell)(JNIEnv*, jclass, jlong ptr, jint output, jint window) {
    lorieOutputBindShell(((Connection*)ptr)->native, output, window);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeBindDependents)(JNIEnv*, jclass, jlong ptr, jint output, jint window, jint parent) {
    lorieOutputBindDependents(((Connection*)ptr)->native, output, window, parent);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeShell)(JNIEnv*, jclass, jlong ptr, jint owner, jint width, jint height) {
    lorieConfigureShell(((Connection*)ptr)->native, owner, width, height);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativePresent)(JNIEnv*, jclass, jlong ptr, jint output, jint window,
        jint serial, jint left, jint top, jint right, jint bottom) {
    loriePresentShell(((Connection*)ptr)->native, output, window, serial, {left, top, right, bottom});
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeResize)(JNIEnv*, jclass, jlong ptr,
        jint output, jint window, jint width, jint height) {
    lorieOutputResize(((Connection*)ptr)->native, output, window, width, height);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativePointer)(JNIEnv*, jclass, jlong ptr,
        jint output, jint window, jfloat x, jfloat y, jint button, jboolean down) {
    lorieOutputPointer(((Connection*)ptr)->native, output, window, x, y, button, down);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeScroll)(JNIEnv*, jclass, jlong ptr,
        jint output, jint window, jfloat x, jfloat y, jfloat horizontal, jfloat vertical) {
    lorieOutputScroll(((Connection*)ptr)->native, output, window, x, y, horizontal, vertical);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeKey)(JNIEnv*, jclass, jlong ptr,
        jint output, jint window, jint androidKey, jint scanCode, jboolean down) {
    int evdev = hosted_evdev_keycode(androidKey, scanCode);
    if (scanCode > 0 && !lorieSupportsKeyCode(evdev + 8))
        evdev = hosted_evdev_keycode(androidKey, 0);
    if (evdev) lorieOutputKey(((Connection*)ptr)->native, output, window, evdev + 8, down);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeTouch)(JNIEnv*, jclass, jlong ptr,
        jint output, jint window, jint contact, jint phase, jfloat x, jfloat y, jfloat pressure) {
    lorieOutputTouch(((Connection*)ptr)->native, output, window, contact, (LorieTouchPhase)phase, x, y, pressure);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeTablet)(JNIEnv*, jclass, jlong ptr,
        jint output, jint window, jboolean eraser, jboolean proximity, jfloat x, jfloat y,
        jfloat pressure, jfloat tiltX, jfloat tiltY, jint buttons) {
    lorieOutputTablet(((Connection*)ptr)->native, output, window, eraser, proximity, x, y, pressure, tiltX, tiltY, buttons);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeCancelContacts)(JNIEnv*, jclass, jlong ptr, jint output, jint window) {
    lorieOutputCancelContacts(((Connection*)ptr)->native, output, window);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeFocus)(JNIEnv*, jclass, jlong ptr, jint output, jint window) {
    lorieOutputFocus(((Connection*)ptr)->native, output, window);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeBlur)(JNIEnv*, jclass, jlong ptr, jint output, jint window) {
    lorieOutputBlur(((Connection*)ptr)->native, output, window);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeRelease)(JNIEnv*, jclass, jlong ptr, jint output, jint window) {
    lorieOutputRelease(((Connection*)ptr)->native, output, window);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeObserveWindows)(JNIEnv*, jclass, jlong ptr) {
    lorieObserveWindows(((Connection*)ptr)->native);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeInspectWindow)(JNIEnv*, jclass, jlong ptr,
        jint serial, jint window, jint limit) {
    lorieInspectWindow(((Connection*)ptr)->native, serial, window, (uint16_t)limit);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeCloseWindow)(JNIEnv*, jclass, jlong ptr, jint window, jboolean force) {
    lorieCloseWindow(((Connection*)ptr)->native, window, force);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeDpi)(JNIEnv*, jclass, jlong ptr, jint dpi) {
    lorieSetScreenDpi(((Connection*)ptr)->native, dpi);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeRefreshRate)(JNIEnv*, jclass, jlong ptr, jint hz, jboolean primarySync) {
    lorieSetScreenRefresh(((Connection*)ptr)->native, hz, primarySync);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeColorScheme)(JNIEnv*, jclass, jlong ptr, jint value) {
    lorieSetScreenColorScheme(((Connection*)ptr)->native, value);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeConfirmWindowState)(JNIEnv*, jclass, jlong ptr,
        jint window, jint requestSerial, jboolean fullscreen) {
    lorieConfirmWindowState(((Connection*)ptr)->native, window, requestSerial, {.fullscreen = fullscreen != 0});
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeConfirmMaximized)(JNIEnv*, jclass, jlong ptr,
        jint window, jint requestSerial, jint axes) {
    lorieConfirmMaximized(((Connection*)ptr)->native, window, requestSerial, axes);
}
extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeConfirmInteraction)(JNIEnv*, jclass, jlong ptr,
        jint window, jint requestSerial, jint flags) {
    lorieConfirmInteraction(((Connection*)ptr)->native, window, requestSerial, flags);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeText)(JNIEnv* env, jclass, jlong ptr,
        jint output, jint window, jstring text) {
    const jchar* chars = env->GetStringChars(text, nullptr);
    if (!chars) return;
    jsize length = env->GetStringLength(text);
    for (jsize i = 0; i < length; ++i) {
        uint32_t point = chars[i];
        if (point >= 0xd800 && point <= 0xdbff && i + 1 < length && chars[i + 1] >= 0xdc00 && chars[i + 1] <= 0xdfff)
            point = 0x10000 + ((point - 0xd800) << 10) + (chars[++i] - 0xdc00);
        lorieOutputText(((Connection*)ptr)->native, output, window, point);
    }
    env->ReleaseStringChars(text, chars);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeData)(JNIEnv* env, jclass, jlong ptr,
        jint operation, jint channel, jint serial, jint offer, jint output, jint window, jboolean flag, jfloat x, jfloat y,
        jstring mime, jint descriptor) {
    const char* type = mime ? env->GetStringUTFChars(mime, nullptr) : nullptr;
    if (mime && !type) return;
    lorieConnectionData(((Connection*)ptr)->native, operation, channel, serial, offer, output, window, flag, x, y, type, descriptor);
    if (type) env->ReleaseStringUTFChars(mime, type);
}

extern "C" JNIEXPORT void JNICALL JNI(X11Session_nativeDestroy)(JNIEnv* env, jclass, jlong ptr) {
    auto* c = (Connection*)ptr;
    lorieConnectionDestroy(c->native);
    env->DeleteGlobalRef(c->owner);
    env->DeleteGlobalRef(c->managementClass);
    env->DeleteGlobalRef(c->inspectionNodeClass);
    free(c);
}

extern "C" JNIEXPORT jboolean JNICALL JNI(X11Server_nativeStart)(JNIEnv* env, jobject owner, jobjectArray args) {
    if (server) return false;
    int count = env->GetArrayLength(args);
    auto** arguments = (char**)calloc(count + 1, sizeof(char*));
    if (!arguments) return false;
    bool ok = true;
    for (int i = 0; i < count && ok; ++i) {
        auto value = (jstring)env->GetObjectArrayElement(args, i);
        const char* text = value ? env->GetStringUTFChars(value, nullptr) : nullptr;
        arguments[i] = text ? strdup(text) : nullptr;
        if (text) env->ReleaseStringUTFChars(value, text);
        if (value) env->DeleteLocalRef(value);
        ok = arguments[i] != nullptr;
    }
    if (ok) {
        server = env->NewGlobalRef(owner);
        const HostedJniMethod ready = {"onNativeReady", "(Ljava/lang/String;)V", &readyMethod};
        const LorieServerCallbacks host = {.ready = serverReady, .windowSize = serverWindowSize};
        ok = server && env->GetJavaVM(&serverVm) == JNI_OK && hosted_jni_bind(env, owner, &ready, 1)
                && lorieServerStart(count, arguments, &host, nullptr);
        if (!ok && server) { env->DeleteGlobalRef(server); server = nullptr; }
    }
    for (int i = 0; i < count; ++i) free(arguments[i]);
    free(arguments);
    return ok;
}

extern "C" JNIEXPORT jint JNICALL JNI(X11Server_nativeConnect)(JNIEnv*, jclass) { return lorieServerConnect(); }
extern "C" JNIEXPORT void JNICALL JNI(X11Server_nativeAcceptClient)(JNIEnv*, jclass, jint fd) { lorieServerAcceptClient(fd); }
extern "C" JNIEXPORT void JNICALL JNI(X11Server_nativeStop)(JNIEnv*, jclass) { lorieServerStop(); }
