#define _GNU_SOURCE
#include "wire.h"
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

/* The authenticated app supplies its profile's path, never a descriptor.
 * The calling executor still has to be able to access it itself. */
static int phone_storage(char path[PATH_MAX], int writable) {
    int fd = md_command_connect(getenv("MAGICDESK_COMMAND_ENDPOINT"), getenv("MAGICDESK_COMMAND_BUILD"),
                                MD_COMMAND_PHONE_STORAGE);
    if (fd < 0) return fd;
    int r = md_command_number(fd, getuid());
    if (!r) r = md_command_read_text(fd, path, PATH_MAX);
    close(fd);
    if (r) return r;
    if (path[0] != '/') return -EACCES;
    return access(path, R_OK | X_OK | (writable ? W_OK : 0)) ? -errno : 0;
}

/* Keep idle helpers out until the CLI exits. No extra process, and no
 * knowledge of the app channel or its lifetime in the storage engine. */
int md_command_store(int argc, char **argv) {
    if (argc < 3 || argv[0][0] != '/' || argv[1][0] != '/') return 2;
    int fd = md_command_connect(getenv("MAGICDESK_COMMAND_ENDPOINT"), getenv("MAGICDESK_COMMAND_BUILD"),
                                MD_COMMAND_STORE_ACCESS);
    int r = fd < 0 ? fd : md_command_number(fd, getuid());
    char error[256];
    if (!r) r = md_command_text(fd, argv[0]);
    if (!r) r = md_command_read_text(fd, error, sizeof(error));
    if (!r && !error[0]) {
        if (!fcntl(fd, F_SETFD, 0)) execv(argv[1], argv + 1);
        r = -errno;
    }
    if (fd >= 0) close(fd);
    fprintf(stderr, "shroot: %s\n", r ? strerror(-r) : error);
    return 125;
}

/* Application adapter only. Shroot receives ordinary attachments, environment
 * and an opaque owner FD; registration never enters its syscall engine. */
int md_command_shroot(int argc, char **argv) {
    if (argc < 3 || argv[0][0] != '/' || argv[1][0] != '/') return 2;
    const char *directory = argv[0];
    --argc; ++argv;
    int prefix = 1;
    char *render = getenv("MAGICDESK_COMMAND_RENDER");
    while (prefix < argc && (!strcmp(argv[prefix],"--runtime") || !strcmp(argv[prefix],"--parent-pid")
            || !strcmp(argv[prefix],"--library"))) {
        if (prefix+1 >= argc) return 2;
        if (!strcmp(argv[prefix], "--runtime")) render = NULL;
        prefix += 2;
    }
    if (prefix < argc && (!strcmp(argv[prefix],"run") || !strcmp(argv[prefix],"exec")
            || !strcmp(argv[prefix],"login"))) prefix += 2;
    if (argc < prefix) return 2;
    size_t capacity = (size_t)argc + 18;
    char **command = calloc(capacity, sizeof(*command));
    if (!command) return 125;
    int count = 0, enabled = 0, at = prefix, explicit_network = 0, defaults = 0;
    char *fallback_network = NULL;
    char storage[PATH_MAX];
    int storage_access = 0;
    for (int i = 0; i < prefix; ++i) command[count++] = argv[i];
    /* Match the CLI boundary: never interpret a program argument as a grant. */
    while (at < argc && argv[at][0] == '-' && strcmp(argv[at], "--")) {
        const char *option = argv[at++];
        if (!strcmp(option, "--magicdesk")) {
            if (enabled) { free(command); return 2; }
            enabled = 1; continue;
        }
        if (!strcmp(option, "--magicdesk-phone-storage")) {
            if (storage_access || at + 2 > argc || strcmp(argv[at+1], "/sdcard")
                    || (strcmp(argv[at], "--bind-ro-create") && strcmp(argv[at], "--bind-create"))) {
                free(command); return 2;
            }
            storage_access = !strcmp(argv[at], "--bind-create") ? W_OK : R_OK;
            command[count++] = argv[at++];
            command[count++] = storage;
            command[count++] = argv[at++];
            continue;
        }
        if (!strcmp(option,"--magicdesk-fallback-network")) {
            if (at == argc || fallback_network) { free(command); return 2; }
            fallback_network=argv[at++];
            continue;
        }
        if (!strcmp(option,"--magicdesk-default-network") || !strcmp(option,"--magicdesk-default-publish")) {
            if (at == argc) { free(command); return 2; }
            /* Keep defaults at the unused end until all actual options have
             * been seen. Guest arguments and option values are never scanned. */
            command[capacity - 1 - defaults++] = argv[at++];
            command[capacity - 1 - defaults++] = !strcmp(option,"--magicdesk-default-network") ? "--network" : "-p";
            continue;
        }
        if (!strcmp(option,"--network")) explicit_network=1;
        if (!strcmp(option,"--render-provider")) render = NULL;
        int values = !strcmp(option, "--exit-with-command") || !strcmp(option, "--statistics") || !strcmp(option, "--diagnostics")
            || !strcmp(option, "--diagnostics=signals") ? 0
            : !strncmp(option, "--bind", 6) || !strncmp(option, "--socket-", 9) ? 2 : 1;
        if (at + values > argc || (!strcmp(option, "--env") && !strncmp(argv[at], "MAGICDESK_COMMAND_", 18))) {
            free(command); return 2;
        }
        command[count++] = (char *)option;
        while (values--) command[count++] = argv[at++];
    }
    if (!explicit_network && defaults) {
        memmove(command+count,command+capacity-defaults,(size_t)defaults*sizeof(*command));
        count+=defaults;
    } else if (!explicit_network && fallback_network) {
        command[count++]="--network";
        command[count++]=fallback_network;
    }
    if (storage_access) {
        int result = phone_storage(storage, storage_access == W_OK);
        if (result) {
            fprintf(stderr, "Phone storage unavailable (%s). Check access or turn off /sdcard in Shared folders.\n",
                    strerror(-result));
            free(command);
            return 125;
        }
    }
    char *authority = NULL, *endpoint = NULL, *build = NULL;
    const char *x11 = getenv("MAGICDESK_X11_AUTHORITY");
    int r = x11 && asprintf(&authority, "MAGICDESK_X11_AUTHORITY=%s", x11) < 0 ? -ENOMEM : 0;
    int owner = -1;
    char fd[32];
    if (!r && enabled) {
        owner = md_command_lease();
        if (owner < 0) r = owner;
        if (!r && (asprintf(&endpoint, "MAGICDESK_COMMAND_ENDPOINT=%s", getenv("MAGICDESK_COMMAND_ENDPOINT")) < 0
                || asprintf(&build, "MAGICDESK_COMMAND_BUILD=%s", getenv("MAGICDESK_COMMAND_BUILD")) < 0)) r = -ENOMEM;
        if (!r && fcntl(owner, F_SETFD, 0)) r = -errno;
        if (!r) {
            snprintf(fd, sizeof(fd), "%d", owner);
            command[count++] = "--owner-fd"; command[count++] = fd;
            command[count++] = "--bind-ro-create"; command[count++] = (char *)directory; command[count++] = "/run/magicdesk";
            command[count++] = "--path-prefix"; command[count++] = "/run/magicdesk";
            command[count++] = "--env"; command[count++] = endpoint;
            command[count++] = "--env"; command[count++] = build;
        }
    }
    if (render && *render) { command[count++] = "--render-provider"; command[count++] = render; }
    if (authority) { command[count++] = "--env"; command[count++] = authority; }
    while (at < argc) command[count++] = argv[at++];
    command[count]=NULL;
    if (!r) { execv(command[0], command); r = -errno; }
    if (owner >= 0) close(owner);
    free(authority); free(endpoint); free(build); free(command);
    fprintf(stderr, "magicdesk-connect: %s\n", strerror(-r)); return 125;
}
