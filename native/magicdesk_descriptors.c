#define _GNU_SOURCE
#include <jni.h>
#include "magicdesk_fd_message.h"

JNIEXPORT jint JNICALL
Java_io_github_mekhontsev_magicdesk_UsbAttachment_rewindDevice(
        JNIEnv *env, jclass type, jint file) {
    (void)env;
    (void)type;
    return lseek(file, 0, SEEK_SET) < 0 ? errno : 0;
}

JNIEXPORT jint JNICALL
Java_io_github_mekhontsev_magicdesk_documents_GuestFileChannel_00024Receiver_receive(
        JNIEnv *env, jclass type, jint socket) {
    (void)type;
    int file = -1;
    int result = md_receive_file(socket, &file);
    if (result < 0) {
        int error = errno;
        jclass exception = (*env)->FindClass(env, "java/io/IOException");
        if (exception) (*env)->ThrowNew(env, exception, strerror(error));
        return -1;
    }
    return result ? -result : file;
}

JNIEXPORT void JNICALL
Java_io_github_mekhontsev_magicdesk_DeviceProvider_sendFrame(
        JNIEnv *env, jclass type, jint socket, jint op, jint value, jint file) {
    (void)type;
    unsigned char frame[5] = {(unsigned char)op};
    memcpy(frame + 1, &value, sizeof(value));
    if (md_send_fd_message(socket, file, frame, sizeof(frame)) < 0) {
        int failure = errno;
        jclass exception = (*env)->FindClass(env, "java/io/IOException");
        if (exception) (*env)->ThrowNew(env, exception, strerror(failure));
    }
}
