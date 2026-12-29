FetchContent_Declare(vulkan_headers
    URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/refs/tags/v1.4.365
    URL_HASH SHA256=ed832b3292cce324ebba6522fd2d3004bf1b797fa49bfbcad0b302ff23d56abc
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE SOURCE_SUBDIR no-cmake)
FetchContent_MakeAvailable(vulkan_headers)

set(prefix "${CMAKE_CURRENT_BINARY_DIR}/android")
set(compiler "${CMAKE_C_COMPILER}")
if(CMAKE_C_COMPILER_TARGET)
    list(APPEND compiler "--target=${CMAKE_C_COMPILER_TARGET}")
endif()
if(CMAKE_SYSROOT)
    list(APPEND compiler "--sysroot=${CMAKE_SYSROOT}")
endif()
separate_arguments(compile_flags UNIX_COMMAND "${CMAKE_C_FLAGS}")
separate_arguments(link_flags UNIX_COMMAND "${CMAKE_EXE_LINKER_FLAGS}")
list(APPEND compile_flags -fPIC "-I${vulkan_headers_SOURCE_DIR}/include" "-I${CMAKE_CURRENT_SOURCE_DIR}")
list(APPEND link_flags -Wl,-z,max-page-size=16384 "-Wl,-rpath,$ORIGIN" -Wl,--as-needed
    -llog -lnativewindow -lvulkan)
foreach(list_name IN ITEMS compiler compile_flags link_flags)
    list(JOIN ${list_name} "', '" contents)
    set(${list_name} "['${contents}']")
endforeach()
configure_file(android.ini.in android.ini @ONLY)

set(install_android ${MESON} install -C <BINARY_DIR> --no-rebuild --strip)
venus_meson(epoxy android
    URL https://codeload.github.com/anholt/libepoxy/tar.gz/refs/tags/1.5.10
    SHA256 a7ced37f4102b745ac86d6a70a9da399cc139ff168ba6b8002b4d8d43c900c15
    OPTIONS --prefix=${prefix} -Degl=yes -Dglx=no -Dx11=false -Dtests=false
    INSTALL ${install_android}
    OUTPUTS "${prefix}/lib/libepoxy.so")
venus_meson(renderer android
    URL https://deb.debian.org/debian/pool/main/v/virglrenderer/virglrenderer_1.3.0.orig.tar.bz2
        https://snapshot.debian.org/file/168bf4f20928d601d72782c7fc9d60d18ede68da
    SHA256 088040d130eaa0458a978fe7867fbfb1fcf1fdff52bf3b27a00658828bc4189f
    DEPENDS epoxy PATCH virgl-android.patch
    OPTIONS --prefix=${prefix} -Dvenus=true -Dplatforms=egl -Drender-server-worker=thread
        -Dvulkan-dload=true -Dcheck-gl-errors=false -Dtests=false
    INSTALL ${install_android}
    OUTPUTS "${prefix}/lib/libvirglrenderer.so" "${prefix}/libexec/virgl_render_server"
        "${prefix}/bin/virgl_test_server")
# Use virglrenderer's vtest build graph, with MagicDesk owning the only entry
# point, socket admission and lifetime.
ExternalProject_Add_StepDependencies(renderer download "${CMAKE_CURRENT_SOURCE_DIR}/session.patch")
ExternalProject_Add_Step(renderer session
    COMMAND ${PATCH} --batch --fuzz=0 -p0 -i "${CMAKE_CURRENT_SOURCE_DIR}/session.patch"
    WORKING_DIRECTORY <SOURCE_DIR>/vtest
    DEPENDEES patch DEPENDERS configure)
ExternalProject_Add_Step(renderer entry
    COMMAND ${CMAKE_COMMAND} -E copy_if_different "${CMAKE_CURRENT_SOURCE_DIR}/session.c"
        <SOURCE_DIR>/vtest/vtest_main.c
    DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/session.c"
    DEPENDEES session DEPENDERS build)
ExternalProject_Add_StepDependencies(renderer build
    "${CMAKE_CURRENT_SOURCE_DIR}/session.h"
    "${CMAKE_CURRENT_SOURCE_DIR}/android-buffer.h" "${CMAKE_CURRENT_SOURCE_DIR}/../magicdesk_fd_message.h")

add_custom_target(venus_android ALL DEPENDS renderer
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${prefix}/lib/libepoxy.so" "${prefix}/lib/libvirglrenderer.so" "${jni}"
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${prefix}/libexec/virgl_render_server" "${jni}/libvirgl_render_server.so"
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${prefix}/bin/virgl_test_server" "${jni}/libmagicdesk_venus_server.so")
