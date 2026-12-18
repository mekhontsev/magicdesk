#pragma once

#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

// Confined to the client's event loop. Readers retain their original
// snapshot even after the compositor cancels the selection.
struct md_selection {
    const char *bytes;
    size_t length;
    unsigned refs;
};

static inline struct md_selection *md_selection_retain(struct md_selection *text) {
    text->refs++;
    return text;
}

static inline void md_selection_release(struct md_selection *text) {
    if (--text->refs) return;
    munmap((void *)text->bytes, text->length);
    free(text);
}

// Consumes the descriptor. Duplicate Android notifications must not replace
// a live source: the compositor may still be requesting its first read.
static inline struct md_selection *md_selection_change(const struct md_selection *current, int fd) {
    struct stat st;
    int required = F_SEAL_SHRINK | F_SEAL_GROW | F_SEAL_WRITE;
    int seals = fcntl(fd, F_GET_SEALS);
    if (seals < 0 || (seals & required) != required || fstat(fd, &st)
            || st.st_size < 1 || st.st_size > 1024 * 1024) { close(fd); return NULL; }
    size_t length = st.st_size;
    char *bytes = mmap(NULL, length, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (bytes == MAP_FAILED) return NULL;
    if (current && current->length == length && !memcmp(current->bytes, bytes, length)) {
        munmap(bytes, length);
        return NULL;
    }
    struct md_selection *text = malloc(sizeof(*text));
    if (!text) { munmap(bytes, length); return NULL; }
    *text = (struct md_selection){bytes, length, 1};
    return text;
}
