# Shared by the Android compositor and the glibc Vulkan driver. Each cross
# build needs a build-machine scanner matching its target Wayland headers.
set(protocols_url https://gitlab.freedesktop.org/wayland/wayland-protocols/-/releases/1.49/downloads/wayland-protocols-1.49.tar.xz)
set(protocols_hash ec4c8f74942d6dff7ace8b4ce4764f0ef9ff618a935d974ea77edee2ad240b14)

function(wayland_scanner prefix url hash)
    ExternalProject_Add(scanner
        URL ${url} URL_HASH SHA256=${hash} DOWNLOAD_EXTRACT_TIMESTAMP TRUE
        CONFIGURE_COMMAND ${ARGN} ${MESON} setup --wipe <BINARY_DIR> <SOURCE_DIR>
            --prefix=${prefix} --libdir=lib --buildtype=release --wrap-mode=nofallback
            -Dlibraries=false -Dscanner=true -Dtests=false -Ddocumentation=false -Ddtd_validation=false
        BUILD_COMMAND ${MESON} compile -C <BINARY_DIR> -j 4
        INSTALL_COMMAND ${MESON} install -C <BINARY_DIR> --no-rebuild)
endfunction()
