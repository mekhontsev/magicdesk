function(md_android_window protocol)
    set(target android-window-${protocol})
    set(src "${CMAKE_CURRENT_FUNCTION_LIST_DIR}")
    add_executable(${target} ${src}/window.c ${src}/launch.c ${src}/${protocol}.c
            ${src}/${protocol}-drop.c ${ARGN})
    target_compile_options(${target} PRIVATE -std=c17 -O2 -Wall -Wextra -Werror -fno-pie)
    target_link_options(${target} PRIVATE -static -Wl,--gc-sections,-z,noexecstack,-z,max-page-size=16384)
    set_target_properties(${target} PROPERTIES OUTPUT_NAME libmagicdesk_window_${protocol}.so)
endfunction()
