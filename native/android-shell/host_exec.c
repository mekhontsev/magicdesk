#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define EXEC_ROOT "MAGICDESK_EXEC_ROOT="
#define LIBRARIES "MAGICDESK_GUEST_LIBRARIES="
#define TOOLS "MAGICDESK_TOOLS="
#define HOST "MAGICDESK_HOST="
#define INTERPRETERS "MAGICDESK_INTERPRETERS="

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

static int exec_native(const char *libraries, const char *profile, const char *loaders,
        const char *file, char *const argv[],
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
    char *mode = "--host";
    if (profile && !strcmp(profile, "full")) mode = "--host=full";
    else if (profile && strcmp(profile, "native")) { errno = EINVAL; return -1; }
    size_t lines = 0;
    if (loaders && *loaders) {
        lines = 1;
        for (const char *p = loaders; *p; ++p) if (*p == '\n') ++lines;
        if (lines % 2) { errno = EINVAL; return -1; }
    }
    char *program[] = {"--argv0", argv[0], "--", (char *)file};
    size_t argc = 1;
    while (argv[argc]) ++argc;
    size_t first = 3 + 3 * (lines / 2) + sizeof(program) / sizeof(*program);
    size_t count = first + argc;
    size_t bytes = lines ? strlen(loaders) + 1 : 0;
    char **args = malloc((count + envc + 1) * sizeof(*args) + bytes);
    if (!args) return -1;
    args[0] = cli;
    args[1] = "exec";
    args[2] = mode;
    char **next = args + 3;
    if (lines) {
        char *cursor = memcpy(args + count + envc + 1, loaders, bytes);
        for (size_t i = 0; i < lines; i += 2) {
            *next++ = "--interpreter";
            *next++ = strsep(&cursor, "\n");
            *next++ = strsep(&cursor, "\n");
        }
    }
    memcpy(next, program, sizeof(program));
    memcpy(args + first, argv + 1, argc * sizeof(*args));
    /* Hand off once, even if this tree starts the bundled mksh again. */
    char **env = args + count;
    size_t used = 0;
    for (size_t i = 0; envp[i]; ++i)
        if (strncmp(envp[i], EXEC_ROOT, sizeof(EXEC_ROOT) - 1)) env[used++] = envp[i];
    env[used] = NULL;
    __real_execve(cli, args, env);
    error = errno;
    free(args);
    errno = error;
    return -1;
}

int __wrap_execve(const char *file, char *const argv[], char *const envp[]) {
    const char *root = NULL, *libraries = NULL, *profile = NULL, *loaders = NULL, *tools = NULL;
    size_t envc = 0;
    for (; envp[envc]; ++envc) {
        const char *entry = envp[envc];
        if (*entry != 'M') continue;
        if (!strncmp(entry, EXEC_ROOT, sizeof(EXEC_ROOT) - 1)) root = entry + sizeof(EXEC_ROOT) - 1;
        else if (!strncmp(entry, LIBRARIES, sizeof(LIBRARIES) - 1)) libraries = entry + sizeof(LIBRARIES) - 1;
        else if (!strncmp(entry, TOOLS, sizeof(TOOLS) - 1)) tools = entry + sizeof(TOOLS) - 1;
        else if (!strncmp(entry, HOST, sizeof(HOST) - 1)) profile = entry + sizeof(HOST) - 1;
        else if (!strncmp(entry, INTERPRETERS, sizeof(INTERPRETERS) - 1)) loaders = entry + sizeof(INTERPRETERS) - 1;
    }
    /* Only the APK's own tools directory is reserved. A user's program with
     * the same basename elsewhere is an ordinary private executable. */
    if (root && tools && tools[0] == '/' && file[0] == '/') {
        size_t n = strlen(tools);
        if (!strncmp(file, tools, n) && file[n] == '/' && !strchr(file + n + 1, '/'))
            return __real_execve(file, argv, envp);
    }
    if (root && libraries && libraries[0] == '/' && argv[0] &&
            (!profile || strcmp(profile, "direct")) && private_program(file, root))
        return exec_native(libraries, profile, loaders, file, argv, envp, envc);
    return __real_execve(file, argv, envp);
}
