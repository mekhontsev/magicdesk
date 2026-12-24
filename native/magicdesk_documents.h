/* Document protocol for magicdesk_guest_files. This worker gets a dedicated
 * guest namespace without the caller's Android mounts, clipboard or PTY. */
#include <endian.h>
#include <sys/syscall.h>

enum document_op {
    DOC_STAT = 7, DOC_LIST, DOC_READ, DOC_WRITE, DOC_APPEND, DOC_RDWR, DOC_REPLACE,
    DOC_CREATE, DOC_MKDIR, DOC_DELETE, DOC_RENAME, DOC_MOVE
};

static int document_name(const char *s) {
    return *s && strcmp(s, ".") && strcmp(s, "..") && !strchr(s, '/') && strlen(s) <= NAME_MAX;
}

static int document_root(const char *path, struct stat *info) {
    char full[PATH_MAX];
    const char *home = "";
    if (*path == '~' && (!path[1] || path[1] == '/')) {
        home = getenv("HOME");
        if (!home || home[0] != '/') { errno = ENOENT; return -1; }
        ++path;
    }
    if (snprintf(full, sizeof(full), "%s%s", home, path) >= (int)sizeof(full)
            || full[0] != '/' || !full[1]) { errno = EINVAL; return -1; }
    // Keep mount infrastructure out of the publication, without denying
    // unrelated, ordinary directories under /mnt or /tmp.
    if (!strcmp(full, "/mnt") || !strcmp(full, "/tmp") || !strcmp(full, "/mnt/android")
            || !strncmp(full, "/mnt/android/", sizeof("/mnt/android/") - 1)
            || !strcmp(full, "/tmp/magicdesk-helpers")
            || !strncmp(full, "/tmp/magicdesk-helpers/", sizeof("/tmp/magicdesk-helpers/") - 1)) {
        errno = EACCES; return -1;
    }
    int fd = open("/", O_DIRECTORY | O_PATH | O_CLOEXEC);
    char *rest = full + 1, *name;
    while (fd >= 0 && (name = strsep(&rest, "/"))) {
        if (!document_name(name) || (name == full + 1 && (!strcmp(name, "dev") || !strcmp(name, "proc")
                || !strcmp(name, "sys") || !strcmp(name, "run")))) {
            close(fd); errno = EINVAL; return -1;
        }
        int next = openat(fd, name, O_NOFOLLOW | O_DIRECTORY | O_CLOEXEC | (rest ? O_PATH : O_RDONLY));
        int error = errno;
        close(fd);
        if (next < 0) { errno = error; return -1; }
        fd = next;
    }
    if (fd >= 0 && fstat(fd, info)) { int error = errno; close(fd); errno = error; return -1; }
    return fd;
}

/* Each segment carries the identity seen in the listing. Replacing a directory
 * must not redirect outstanding grants to its new contents. Never follow links. */
struct document {
    int parent;
    const char *name;
    struct stat info;
};

static int document_check(const struct stat *st, dev_t device, uint64_t inode) {
    if ((!S_ISREG(st->st_mode) && !S_ISDIR(st->st_mode)) || st->st_dev != device) return EACCES;
    return st->st_ino == inode ? 0 : ESTALE;
}

static int document_directory(struct document *item) {
    if (!S_ISDIR(item->info.st_mode)) { errno = ENOTDIR; return -1; }
    int fd = openat(item->parent, item->name, O_DIRECTORY | O_NOFOLLOW | O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    struct stat st;
    int error = fstat(fd, &st) ? errno : document_check(&st, item->info.st_dev, item->info.st_ino);
    if (!error) return fd;
    close(fd); errno = error; return -1;
}

static int document_lookup(int root, dev_t device, char *path, struct document *item) {
    int fd = fcntl(root, F_DUPFD_CLOEXEC, 0);
    if (fd < 0) return errno;
    int error = 0;
    if (!strcmp(path, ".")) {
        item->name = ".";
        item->parent = fd;
        if (!fstat(fd, &item->info)) return 0;
        error = errno;
    } else {
        for (;;) {
            char *segment = strsep(&path, "/");
            char *end;
            errno = 0;
            uint64_t ino = strtoull(segment, &end, 16);
            if (errno || end == segment || *end != ':' || !document_name(end + 1)) { error = EINVAL; break; }
            item->parent = fd;
            item->name = end + 1;
            if (fstatat(fd, item->name, &item->info, AT_SYMLINK_NOFOLLOW)) { error = errno; break; }
            error = document_check(&item->info, device, ino);
            if (error) break;
            if (!path) return 0;
            int child = document_directory(item);
            if (child < 0) { error = errno; break; }
            close(fd);
            fd = child;
        }
    }
    close(fd);
    return error;
}

struct document_info {
    uint64_t inode, size, modified;
    unsigned char directory;
} __attribute__((packed));

static struct document_info document_info(const struct stat *st) {
    uint64_t ms = st->st_mtim.tv_sec < 0 ? 0 :
            (uint64_t)st->st_mtim.tv_sec * 1000 + st->st_mtim.tv_nsec / 1000000;
    return (struct document_info){ htobe64(st->st_ino), htobe64(st->st_size),
            htobe64(ms), S_ISDIR(st->st_mode) ? 1 : 0 };
}

/* One request per listing. Buffer complete records, never materialize the tree. */
static int document_list(int socket, struct document *item) {
    DIR *dir = take_directory(document_directory(item));
    if (!dir) return file_status(socket, errno);
    unsigned char buffer[16384] = {0};
    size_t used = 1;
    int error = 0;
    for (;;) {
        errno = 0;
        struct dirent *entry = readdir(dir);
        if (!entry) { error = errno; break; }
        if (!document_name(entry->d_name)) continue;
        struct stat st;
        if (fstatat(dirfd(dir), entry->d_name, &st, AT_SYMLINK_NOFOLLOW)) {
            if (errno == ENOENT) continue;
            error = errno; break;
        }
        if (document_check(&st, item->info.st_dev, st.st_ino)) continue;
        size_t length = strlen(entry->d_name);
        struct document_info info = document_info(&st);
        if (used + length + sizeof(info) + 3 > sizeof(buffer)) {
            if (transfer(socket, buffer, used, 1)) { closedir(dir); return -1; }
            used = 0;
        }
        buffer[used++] = (unsigned char)length;
        memcpy(buffer + used, entry->d_name, length); used += length;
        memcpy(buffer + used, &info, sizeof(info)); used += sizeof(info);
    }
    closedir(dir);
    buffer[used++] = 0;
    buffer[used++] = (unsigned char)error;
    return transfer(socket, buffer, used, 1);
}

static int document_open(int socket, struct document *item, int operation) {
    if (!S_ISREG(item->info.st_mode)) return file_status(socket, EISDIR);
    int flags = operation == DOC_READ ? O_RDONLY : operation == DOC_APPEND ? O_WRONLY | O_APPEND :
            operation == DOC_WRITE ? O_WRONLY : O_RDWR;
    int fd = openat(item->parent, item->name, flags | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return file_status(socket, errno);
    struct stat st;
    int error = fstat(fd, &st) ? errno : document_check(&st, item->info.st_dev, item->info.st_ino);
    if (!error && (operation == DOC_WRITE || operation == DOC_REPLACE) && ftruncate(fd, 0)) error = errno;
    int result = md_send_file(socket, error ? -1 : fd, error);
    close(fd);
    return result;
}

static int document_edit(int root, struct document *item, int op, char *arg) {
    if (op == DOC_CREATE || op == DOC_MKDIR) {
        if (!document_name(arg)) return EINVAL;
        int dir = document_directory(item);
        if (dir < 0) return errno;
        int error = 0;
        if (op == DOC_MKDIR) {
            if (mkdirat(dir, arg, 0755)) error = errno;
        } else {
            int fd = openat(dir, arg, O_CREAT | O_EXCL | O_WRONLY | O_NOFOLLOW | O_CLOEXEC, 0644);
            if (fd < 0) error = errno;
            else close(fd);
        }
        if (!error && fstatat(dir, arg, &item->info, AT_SYMLINK_NOFOLLOW)) error = errno;
        close(dir);
        return error;
    }
    if (!strcmp(item->name, ".")) return EACCES;
    if (op == DOC_DELETE)
        return unlinkat(item->parent, item->name, S_ISDIR(item->info.st_mode) ? AT_REMOVEDIR : 0) ? errno : 0;
    int target = item->parent;
    if (op == DOC_MOVE) {
        struct document parent;
        int error = document_lookup(root, item->info.st_dev, arg, &parent);
        if (error) return error;
        target = document_directory(&parent);
        error = errno;
        close(parent.parent);
        if (target < 0) return error;
    } else if (op != DOC_RENAME || !document_name(arg)) return EINVAL;
    int error = syscall(SYS_renameat2, item->parent, item->name, target,
            op == DOC_MOVE ? item->name : arg, RENAME_NOREPLACE) ? errno : 0;
    if (op == DOC_MOVE) close(target);
    return error;
}

static int serve_documents(int socket, const char *directory, int writable) {
    struct stat base;
    int root = document_root(directory, &base);
    if (root < 0) { file_status(socket, errno); return 1; }
    struct document_info initial = document_info(&base);
    int result = file_status(socket, 0) || transfer(socket, &initial, sizeof(initial), 1);
    while (!result) {
        unsigned char op;
        if (transfer(socket, &op, 1, 0)) break;
        char path[PATH_MAX + 1], arg[PATH_MAX + 1] = {0};
        if (op < DOC_STAT || op > DOC_MOVE || read_path_field(socket, path, sizeof(path))
                || ((op == DOC_CREATE || op == DOC_MKDIR || op == DOC_RENAME || op == DOC_MOVE)
                    && read_path_field(socket, arg, sizeof(arg)))) { result = 1; break; }
        struct document item;
        int error = !writable && op > DOC_READ ? EROFS : document_lookup(root, base.st_dev, path, &item);
        if (error) { result = file_status(socket, error); continue; }
        if (op == DOC_LIST) result = document_list(socket, &item);
        else if (op >= DOC_READ && op <= DOC_REPLACE) result = document_open(socket, &item, op);
        else {
            if (op != DOC_STAT) error = document_edit(root, &item, op, arg);
            result = file_status(socket, error);
            if (!result && !error && op != DOC_DELETE) {
                struct document_info info = document_info(&item.info);
                result = transfer(socket, &info, sizeof(info), 1);
            }
        }
        close(item.parent);
    }
    close(root);
    return result != 0;
}
