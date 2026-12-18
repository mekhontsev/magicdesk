#define _GNU_SOURCE
#include <jni.h>
#include "magicdesk_fd_message.h"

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
