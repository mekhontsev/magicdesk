#pragma once
#include <jni.h>
#include <stdbool.h>
#include <stddef.h>

typedef struct {
    const char *name, *signature;
    jmethodID *destination;
} HostedJniMethod;

/* Initialization is all-or-nothing; retain the first Java lookup exception. */
static inline bool hosted_jni_bind(JNIEnv *env, jobject owner,
        const HostedJniMethod *methods, size_t count) {
#ifdef __cplusplus
    auto *jni = env->functions;
#else
    JNIEnv jni = *env;
#endif
    jclass type = jni->GetObjectClass(env, owner);
    if (!type) return false;
    size_t i = 0;
    for (; i < count; ++i) {
        const HostedJniMethod *method = &methods[i];
        *method->destination = jni->GetMethodID(env, type, method->name, method->signature);
        if (!*method->destination) break;
    }
    jni->DeleteLocalRef(env, type);
    return i == count;
}
