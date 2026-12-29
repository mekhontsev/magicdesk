# Build the Linux ICD with the host's Clang, never the Android toolchain.
find_program(guest_cc clang NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(guest_cxx clang++ NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(guest_ar llvm-ar NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(guest_strip llvm-strip NO_CMAKE_FIND_ROOT_PATH REQUIRED)
set(guest_root "${CMAKE_CURRENT_BINARY_DIR}/guest-sysroot")
configure_file(guest.ini.in guest.ini @ONLY)

# Chromium's Debian Bullseye ARM64 development sysroot. Omit hard-linked DRI
# modules and udev discovery: hosted guests do not own physical monitors.
set(sysroot_hash 278c36fe3a785d7f89fbe3f46956899a3bd49fe665f68dc667d6f626a951fcd6)
ExternalProject_Add(guest_headers
    URL https://commondatastorage.googleapis.com/chrome-linux-sysroot/${sysroot_hash}
    URL_HASH SHA256=${sysroot_hash}
    DOWNLOAD_NO_EXTRACT TRUE DOWNLOAD_NAME sysroot.tar.xz
    CONFIGURE_COMMAND ""
    BUILD_COMMAND ${CMAKE_COMMAND} -E rm -rf "${guest_root}"
        COMMAND ${CMAKE_COMMAND} -E make_directory "${guest_root}"
        COMMAND tar --exclude=./usr/lib/aarch64-linux-gnu/dri --exclude=./usr/lib/pkgconfig/libudev.pc
            -xJf <DOWNLOADED_FILE> -C "${guest_root}"
    INSTALL_COMMAND "")

# The guest build needs newer development headers than the baseline sysroot.
# None of these libraries ship in the APK.
include("${CMAKE_CURRENT_LIST_DIR}/../../wayland-runtime/native-deps/wayland-sources.cmake")
# Unlike the Android compositor, the ICD links to the distribution's client.
# A newer ABI (e.g. wl_fixes_interface) would prevent even X11-only launches.
set(wayland_url https://deb.debian.org/debian/pool/main/w/wayland/wayland_1.21.0.orig.tar.gz)
set(wayland_hash 181b8885f152adef3afb361bb5f23cf466d455de86db123492fb507754b9ef36)
set(host "${CMAKE_CURRENT_BINARY_DIR}/host")
wayland_scanner("${host}" ${wayland_url} ${wayland_hash} ${venv})
list(APPEND venv "PKG_CONFIG_PATH_FOR_BUILD=${host}/lib/pkgconfig")
set(install_guest ${MESON} install -C <BINARY_DIR> --no-rebuild --destdir "${guest_root}")
venus_meson(guest_wayland guest
    URL ${wayland_url} SHA256 ${wayland_hash}
    DEPENDS guest_headers scanner
    OPTIONS --prefix=/usr -Dscanner=false -Dtests=false -Ddocumentation=false -Ddtd_validation=false
    INSTALL ${install_guest})
venus_meson(guest_protocols guest
    URL ${protocols_url} SHA256 ${protocols_hash}
    DEPENDS guest_headers scanner
    OPTIONS --prefix=/usr -Dtests=false
    INSTALL ${install_guest})
venus_meson(guest_drm guest
    URL https://dri.freedesktop.org/libdrm/libdrm-2.4.134.tar.xz
        https://deb.debian.org/debian/pool/main/libd/libdrm/libdrm_2.4.134.orig.tar.xz
    SHA256 ac5e74d157830eb8bee44c6a6bf3ad49774ef0dd2a72bdad74a8f20308b52a95
    DEPENDS guest_headers
    OPTIONS --prefix=/usr -Dauto_features=disabled -Dtests=false
    INSTALL ${install_guest})

FetchContent_Declare(venus_protocol
    URL https://gitlab.freedesktop.org/virgl/venus-protocol/-/archive/v1.1.3/venus-protocol-v1.1.3.tar.gz
    URL_HASH SHA256=c5a362ca28e0a35042db1baeadaf9183500b216841e49d72714b80bae50b4445
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE SOURCE_SUBDIR no-cmake)
FetchContent_MakeAvailable(venus_protocol)
venus_meson(icd guest
    URL https://archive.mesa3d.org/mesa-26.3.1.tar.xz
    SHA256 4e4e438eac7b840a9383988cbb7c08dad8041da544b9319fc26d319fa7348961
    DEPENDS guest_drm guest_wayland guest_protocols
    PATCH mesa-vtest.patch
    OPTIONS --prefix=/usr -Dvulkan-drivers=virtio -Dgallium-drivers= -Dplatforms=x11,wayland
        -Dllvm=disabled -Dglx=disabled -Degl=disabled -Dgbm=disabled -Dopengl=false
        -Dgles1=disabled -Dgles2=disabled -Dvideo-codecs= -Dvulkan-layers=
        -Dtools= -Dbuild-tests=false -Dvalgrind=disabled -Dlibunwind=disabled
        -Dzstd=disabled -Dshared-glapi=disabled
    TARGETS src/virtio/vulkan/libvulkan_virtio.so
    INSTALL ${guest_strip} --strip-unneeded -o "${jni}/libmagicdesk_venus_icd.so"
        <BINARY_DIR>/src/virtio/vulkan/libvulkan_virtio.so
    OUTPUTS "${jni}/libmagicdesk_venus_icd.so")
# Satisfy Mesa's exact wrap version without allowing Meson to fetch Git HEAD.
ExternalProject_Add_Step(icd protocol
    COMMAND ${CMAKE_COMMAND} -E copy_directory "${venus_protocol_SOURCE_DIR}"
        <SOURCE_DIR>/subprojects/venus-protocol-1.1.3
    DEPENDEES patch DEPENDERS configure)
