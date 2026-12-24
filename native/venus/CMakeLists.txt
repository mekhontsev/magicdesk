cmake_minimum_required(VERSION 3.24)
project(MagicDeskVenus LANGUAGES C)
set(CMAKE_C_STANDARD_LIBRARIES "")
include(FetchContent)
FetchContent_Declare(virgl
    URL https://deb.debian.org/debian/pool/main/v/virglrenderer/virglrenderer_1.3.0.orig.tar.bz2
        https://snapshot.debian.org/file/168bf4f20928d601d72782c7fc9d60d18ede68da
    URL_HASH SHA256=088040d130eaa0458a978fe7867fbfb1fcf1fdff52bf3b27a00658828bc4189f
    SOURCE_SUBDIR no-cmake DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_Declare(venus
    URL https://github.com/Droid-Deck/DroidDeck-Components/releases/download/venus-dualsrc-463ba9ef/venus.tzst
    URL_HASH SHA256=ace6f4c3e62db0c7487859d8cebdcdd83656272951f84c00471fafc364ae30af
    SOURCE_SUBDIR no-cmake DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_MakeAvailable(virgl venus)
set(src "${virgl_SOURCE_DIR}/src")
set(vtest "${virgl_SOURCE_DIR}/vtest")
set(jni "${CMAKE_CURRENT_BINARY_DIR}/jni")
file(MAKE_DIRECTORY "${jni}")
foreach(lib IN ITEMS libvirglrenderer.so libvirgl_render_server.so libepoxy.so)
    configure_file("${venus_SOURCE_DIR}/jniLibs/arm64-v8a/${lib}" "${jni}/${lib}" COPYONLY)
endforeach()
configure_file("${venus_SOURCE_DIR}/assets/venus/libvulkan_virtio.so" "${jni}/libmagicdesk_venus_icd.so" COPYONLY)
set(VIRGL_MAJOR_VERSION 1)
set(VIRGL_MINOR_VERSION 3)
set(VIRGL_MICRO_VERSION 0)
configure_file("${src}/virgl-version.h.meson" virgl-version.h @ONLY)
find_program(PATCH patch REQUIRED)
configure_file("${vtest}/vtest_server.c" vtest_server.c COPYONLY)
execute_process(COMMAND "${PATCH}" --batch --fuzz=0 "${CMAKE_CURRENT_BINARY_DIR}/vtest_server.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/session.patch" COMMAND_ERROR_IS_FATAL ANY)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS session.patch)
add_executable(server session.c "${CMAKE_CURRENT_BINARY_DIR}/vtest_server.c" "${vtest}/vtest_renderer.c"
    "${vtest}/threadpool.c" "${vtest}/vtest_shm.c" "${vtest}/util.c"
    "${src}/gallium/auxiliary/util/u_hash_table.c" "${src}/mesa/util/hash_table.c" "${src}/mesa/util/ralloc.c")
set_target_properties(server PROPERTIES OUTPUT_NAME libmagicdesk_venus_server.so
    RUNTIME_OUTPUT_DIRECTORY "${jni}" SKIP_BUILD_RPATH TRUE)
target_include_directories(server PRIVATE "${CMAKE_CURRENT_BINARY_DIR}" "${vtest}" "${src}" "${src}/mesa"
    "${src}/mesa/compat" "${src}/mesa/pipe" "${src}/mesa/util" "${src}/gallium/include"
    "${src}/gallium/auxiliary" "${src}/drm/drm-uapi")
target_compile_definitions(server PRIVATE _GNU_SOURCE NDEBUG ENABLE_VENUS VIRGL_RENDERER_UNSTABLE_APIS
    HAVE_EVENTFD_H HAVE_PTHREAD HAVE_STRUCT_TIMESPEC HAVE_TIMESPEC_GET HAVE_POSIX_MEMALIGN
    UTIL_ARCH_BIG_ENDIAN=0 UTIL_ARCH_LITTLE_ENDIAN=1)
target_compile_options(server PRIVATE -O2 -ffunction-sections -fdata-sections)
target_link_options(server PRIVATE -Wl,--gc-sections -Wl,--allow-shlib-undefined -Wl,-z,max-page-size=16384)
target_link_libraries(server PRIVATE "${jni}/libvirglrenderer.so" vulkan)
add_library(guest_probe SHARED guest-probe.c)
set_target_properties(guest_probe PROPERTIES OUTPUT_NAME magicdesk_venus_probe LIBRARY_OUTPUT_DIRECTORY "${jni}")
target_compile_options(guest_probe PRIVATE -U_FORTIFY_SOURCE -fno-stack-protector)
target_link_options(guest_probe PRIVATE -nostdlib -Wl,--pack-dyn-relocs=none -Wl,-z,max-page-size=16384)
# This small DSO resolves libc symbols in the guest; it must never depend on Bionic.
set_target_properties(guest_probe PROPERTIES LINK_FLAGS "-Wl,--unresolved-symbols=ignore-all")
