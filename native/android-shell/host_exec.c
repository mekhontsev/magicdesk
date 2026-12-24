#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define EXEC_ROOT "MAGICDESK_EXEC_ROOT="
#define LIBRARIES "MAGICDESK_GUEST_LIBRARIES="

int __real_execve(const char *, char *const [], char *const []);

/* mksh has already resolved the command and checked execute permission.
 * Tools in the user's PATH can be symlinks to packaged executables. Only
 * resolve the full path for files owned by this application. */
static int private_program(const char *file, const char *root) {
    struct stat st;
    if (stat(file, &st) || !S_ISREG(st.st_mode) || st.st_uid != geteuid()
            || !(st.st_mode & S_IXUSR)) return 0;
    char target[PATH_MAX];
    size_t n = strlen(root);
    return n > 1 && root[0] == '/' && realpath(file, target)
        && !strncmp(target, root, n) && target[n] == '/';
}

static int exec_native(const char *libraries, const char *file, char *const argv[],
        char *const envp[], size_t envc) {
    /* Return ordinary text to mksh's ENOEXEC handler before replacing this
     * process. The loader owns ELF and interpreter validation. */
    char magic[4];
    int fd = TEMP_FAILURE_RETRY(open(file, O_RDONLY | O_CLOEXEC | O_NONBLOCK | O_NOCTTY));
    if (fd < 0) return -1;
    ssize_t n = TEMP_FAILURE_RETRY(read(fd, magic, sizeof(magic)));
    int error = errno;
    close(fd);
    if (n < 0) { errno = error; return -1; }
    if (!(n >= 2 && !memcmp(magic, "#!", 2)) && !(n == 4 && !memcmp(magic, "\177ELF", 4))) {
        errno = ENOEXEC;
        return -1;
    }

    static const char suffix[] = "/libshroot_cli.so";
    char cli[PATH_MAX];
    size_t size = strlen(libraries);
    if (size > sizeof(cli) - sizeof(suffix)) { errno = ENAMETOOLONG; return -1; }
    memcpy(cli, libraries, size);
    memcpy(cli + size, suffix, sizeof(suffix));

    /* No command string or second shell. Preserve argv[0] separately from
     * the PATH result, including exec -a and multi-call binaries. */
    char *prefix[] = {cli, "exec", "--host", "--argv0", argv[0], "--", (char *)file};
    size_t argc = 1;
    while (argv[argc]) ++argc;
    size_t first = sizeof(prefix) / sizeof(*prefix);
    size_t count = first + argc;
    char **args = malloc((count + envc + 1) * sizeof(*args));
    if (!args) return -1;
    memcpy(args, prefix, sizeof(prefix));
    memcpy(args + first, argv + 1, argc * sizeof(*args));
    /* Descendants are already supervised, including another bundled mksh. */
    char **env = args + count;
    size_t used = 0;
    for (size_t i = 0; i < envc; ++i)
        if (strncmp(envp[i], EXEC_ROOT, sizeof(EXEC_ROOT) - 1)) env[used++] = envp[i];
    env[used] = NULL;
    __real_execve(cli, args, env);
    error = errno;
    free(args);
    errno = error;
    return -1;
}

int __wrap_execve(const char *file, char *const argv[], char *const envp[]) {
    const char *root = NULL, *libraries = NULL;
    size_t envc = 0;
    for (; envp[envc]; ++envc) {
        const char *entry = envp[envc];
        if (*entry != 'M') continue;
        if (!strncmp(entry, EXEC_ROOT, sizeof(EXEC_ROOT) - 1)) root = entry + sizeof(EXEC_ROOT) - 1;
        if (!strncmp(entry, LIBRARIES, sizeof(LIBRARIES) - 1)) libraries = entry + sizeof(LIBRARIES) - 1;
    }
    if (root && libraries && libraries[0] == '/' && argv[0] && private_program(file, root))
        return exec_native(libraries, file, argv, envp, envc);
    return __real_execve(file, argv, envp);
}
