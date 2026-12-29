include(ExternalProject)
find_program(meson_exe NAMES "${MESON}" meson NO_CACHE NO_CMAKE_FIND_ROOT_PATH REQUIRED)
set(MESON "${meson_exe}")
get_filename_component(meson_bin "${MESON}" DIRECTORY)
find_program(pkg_config pkg-config NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(PATCH patch REQUIRED)
set(venv ${CMAKE_COMMAND} -E env "PATH=${meson_bin}:$ENV{PATH}" --unset=CC --unset=CXX --unset=AR
    --unset=CFLAGS --unset=CXXFLAGS --unset=CPPFLAGS --unset=LDFLAGS
    --unset=PKG_CONFIG_SYSROOT_DIR --unset=PKG_CONFIG_LIBDIR --unset=PKG_CONFIG_PATH)

# The target machine file owns all compiler and library search paths. Host
# generators must not inherit Android or guest compiler flags.
function(venus_meson name machine)
    cmake_parse_arguments(DEP "" "SHA256;PATCH" "URL;DEPENDS;OPTIONS;TARGETS;INSTALL;OUTPUTS" ${ARGN})
    set(cross "${CMAKE_CURRENT_BINARY_DIR}/${machine}.ini")
    if(DEP_PATCH)
        set(patch_file "${CMAKE_CURRENT_SOURCE_DIR}/${DEP_PATCH}")
        set(patching PATCH_COMMAND ${PATCH} --batch --fuzz=0 -p1 -i "${patch_file}")
    endif()
    ExternalProject_Add(${name}
        URL ${DEP_URL} URL_HASH SHA256=${DEP_SHA256} DOWNLOAD_EXTRACT_TIMESTAMP TRUE
        ${patching}
        DEPENDS ${DEP_DEPENDS}
        CONFIGURE_COMMAND ${venv} ${MESON} setup --wipe <BINARY_DIR> <SOURCE_DIR>
            --cross-file=${cross} --libdir=lib --buildtype=release --wrap-mode=nodownload
            -Db_ndebug=true ${DEP_OPTIONS}
        BUILD_COMMAND ${venv} ninja -C <BINARY_DIR> -j 4 ${DEP_TARGETS}
            COMMAND ${venv} ${DEP_INSTALL}
        BUILD_BYPRODUCTS ${DEP_OUTPUTS}
        INSTALL_COMMAND "")
    ExternalProject_Add_StepDependencies(${name} configure "${cross}")
    if(DEP_PATCH)
        # Re-extract the verified archive before applying a changed patch.
        ExternalProject_Add_StepDependencies(${name} download "${patch_file}")
    endif()
endfunction()

include(guest.cmake)
include(android.cmake)
