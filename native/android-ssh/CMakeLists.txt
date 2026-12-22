cmake_minimum_required(VERSION 3.24)
project(MagicDeskAndroidSsh LANGUAGES C)
include(FetchContent)
FetchContent_Declare(dropbear
    URL https://matt.ucc.asn.au/dropbear/releases/dropbear-2026.95.tar.bz2
    URL_HASH SHA256=931b8ed5e8f5493951af656bf0e52164e7cc49a073f8942fabb580472680ad36
    SOURCE_SUBDIR magicdesk-no-cmake
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_MakeAvailable(dropbear)

# Bionic lacks getpass. Use the portable terminal reader (including signal
# handling) rather than accepting a password from a non-interactive pipe.
function(passphrase_file ext hash)
    set(name "readpassphrase.${ext}")
    file(DOWNLOAD
        "https://raw.githubusercontent.com/openssh/openssh-portable/V_10_2_P1/openbsd-compat/${name}"
        "${CMAKE_BINARY_DIR}/${name}" EXPECTED_HASH "SHA256=${hash}" TLS_VERIFY ON)
    file(READ "${CMAKE_BINARY_DIR}/${name}" notice)
    string(FIND "${notice}" "#include" end)
    string(SUBSTRING "${notice}" 0 ${end} notice)
    file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/licenses")
    file(WRITE "${CMAKE_BINARY_DIR}/licenses/${name}.txt" "${notice}")
endfunction()
passphrase_file(c d81b39fbd13bcc58dd2df4a8e2e922784e58b430a43f0184193c07f1dfb38214)
passphrase_file(h 00404943c96d6c40b84a982178b695a2bafedc32305ffbd3347e1a8ee15af226)

find_program(MAKE NAMES gmake make REQUIRED)
find_program(SH sh REQUIRED)
find_program(PATCH patch REQUIRED)
set(target_flags "${CMAKE_C_FLAGS}")
if(CMAKE_C_COMPILER_TARGET)
    string(APPEND target_flags " --target=${CMAKE_C_COMPILER_TARGET}")
endif()
if(CMAKE_C_COMPILER_TARGET AND CMAKE_SYSROOT)
    string(APPEND target_flags " --sysroot=\"${CMAKE_SYSROOT}\"")
endif()
# Use the same Android compiler and platform libraries for configure probes and
# recursive make, including when the build host itself is running Android.
configure_file(compiler.in android-cc @ONLY FILE_PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE)
set(src "${CMAKE_BINARY_DIR}/client")
set(output "${CMAKE_BINARY_DIR}/libmagicdesk_ssh.so")
set(env "${CMAKE_COMMAND}" -E env "PATH=${CMAKE_BINARY_DIR}:$ENV{PATH}" "CC=android-cc"
    "AR=${CMAKE_AR}" "RANLIB=${CMAKE_RANLIB}" "SHELL=${SH}" "CONFIG_SHELL=${SH}"
    "CFLAGS=-Os -fPIE -ffunction-sections -fdata-sections" "CPPFLAGS=" "LTM_CFLAGS=-Os"
    "LDFLAGS=-pie -Wl,--gc-sections,-z,max-page-size=16384,-z,noexecstack" "LIBS=")
add_custom_command(OUTPUT "${output}"
    COMMAND "${CMAKE_COMMAND}" -E rm -rf "${src}"
    COMMAND "${CMAKE_COMMAND}" -E copy_directory "${dropbear_SOURCE_DIR}" "${src}"
    COMMAND "${CMAKE_COMMAND}" -E copy "${CMAKE_CURRENT_SOURCE_DIR}/localoptions.h" "${src}"
    COMMAND "${CMAKE_COMMAND}" -E copy readpassphrase.c readpassphrase.h "${src}/src"
    COMMAND "${PATCH}" --batch --fuzz=0 -p1 -d "${src}" -i "${CMAKE_CURRENT_SOURCE_DIR}/terminal.patch"
    COMMAND "${PATCH}" --batch --fuzz=0 -p1 -d "${src}" -i "${CMAKE_CURRENT_SOURCE_DIR}/forward.patch"
    COMMAND "${CMAKE_COMMAND}" -E chdir "${src}" ${env} "${SH}" ./configure --quiet
        --host=aarch64-linux-android --disable-syslog --disable-utmp --disable-utmpx
        --disable-wtmp --disable-wtmpx --enable-bundled-libtom ac_cv_lib_crypt_crypt=no
        ac_cv_func_htole64=yes ac_cv_func_setresgid=no
    COMMAND ${env} "${MAKE}" -C "${src}" -s -j2 "SHELL=${SH}" MULTI=1
        "PROGRAMS=dbclient dropbearkey" dropbearmulti
    COMMAND "${CMAKE_COMMAND}" -E copy "${src}/dropbearmulti" "${output}"
    DEPENDS CMakeLists.txt localoptions.h forward.patch terminal.patch "${CMAKE_BINARY_DIR}/android-cc" "${dropbear_SOURCE_DIR}/configure"
    VERBATIM)
add_custom_target(android_ssh ALL DEPENDS "${output}")
foreach(notice LICENSE libtomcrypt/LICENSE libtommath/LICENSE)
    configure_file("${dropbear_SOURCE_DIR}/${notice}" "licenses/${notice}" COPYONLY)
endforeach()
