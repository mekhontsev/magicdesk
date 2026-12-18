include(FetchContent)
find_package(Python3 REQUIRED COMPONENTS Interpreter)

# Generate the core, MIT-SHM and RENDER bindings from the pinned wire definitions
# with the host interpreter; neither Android nor the guest runs a generator.
FetchContent_Declare(xcb
    URL https://xorg.freedesktop.org/archive/individual/lib/libxcb-1.17.0.tar.xz
    URL_HASH SHA256=599ebf9996710fea71622e6e184f3a8ad5b43d0e5fa8c4e407123c88a59a6d55
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_Declare(xcb_proto
    URL https://xorg.freedesktop.org/archive/individual/proto/xcb-proto-1.17.0.tar.xz
    URL_HASH SHA256=2c1bacd2110f4799f74de6ebb714b94cf6f80fb112316b1219480fd22562148c
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_MakeAvailable(xcb xcb_proto)
foreach(package xcb xcb_proto)
    file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/licenses/${package}")
    configure_file("${${package}_SOURCE_DIR}/COPYING" "licenses/${package}/COPYING" COPYONLY)
endforeach()

set(xsrc "${xcb_SOURCE_DIR}/src")
set(xproto "${xcb_proto_SOURCE_DIR}/src")
set(xorg "${CMAKE_CURRENT_SOURCE_DIR}/../../vendor/magicdesk-x11/lorie/src/main/cpp")
set(gen "${CMAKE_CURRENT_BINARY_DIR}/xcb")
file(MAKE_DIRECTORY "${gen}")
foreach(header xcb xcbext xcb_windefs)
    configure_file("${xsrc}/${header}.h" "xcb/${header}.h" COPYONLY)
endforeach()
foreach(protocol xproto bigreq xc_misc shm render)
    add_custom_command(OUTPUT "${gen}/${protocol}.c" "${gen}/${protocol}.h"
        WORKING_DIRECTORY "${gen}"
        COMMAND ${Python3_EXECUTABLE} -B "${xsrc}/c_client.py" -c libxcb -l X -s 3
            -p "${xcb_proto_SOURCE_DIR}" "${xproto}/${protocol}.xml"
        DEPENDS "${xsrc}/c_client.py" "${xproto}/${protocol}.xml" "${xproto}/xproto.xml"
        VERBATIM)
    list(APPEND generated "${gen}/${protocol}.c" "${gen}/${protocol}.h")
endforeach()
add_library(window-xcb STATIC ${generated}
    ${xsrc}/xcb_conn.c ${xsrc}/xcb_out.c ${xsrc}/xcb_in.c ${xsrc}/xcb_ext.c
    ${xsrc}/xcb_xid.c ${xsrc}/xcb_list.c ${xsrc}/xcb_util.c
    ${xorg}/libxau/AuDispose.c ${xorg}/libxau/AuRead.c)
target_include_directories(window-xcb PUBLIC ${CMAKE_CURRENT_BINARY_DIR}
    ${xorg}/xorgproto/include ${xorg}/libxau/include PRIVATE ${gen})
target_compile_definitions(window-xcb PRIVATE HAVE_SENDMSG=1 USE_POLL=1 XCB_QUEUE_BUFFER_SIZE=16384)
target_compile_options(window-xcb PRIVATE -O2 -ffunction-sections -fdata-sections)
