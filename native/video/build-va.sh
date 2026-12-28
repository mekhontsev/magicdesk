#!/bin/sh
# Build in the guest, without installing headers or touching the system loader.
set -eu
if [ "$#" != 3 ] && { [ "$#" != 4 ] || [ "$4" != --probes ]; }; then
    echo "Usage: sh build-va.sh LIBVA_SOURCE.tar.gz NEW_OUTPUT_DIRECTORY JOBS [--probes]" >&2
    exit 2
fi
video=$(cd "$(dirname "$0")" && pwd)
out=$2
jobs=$3
probes=${4:-}
mkdir "$out"
work=$(mktemp -d "$out/build.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
src=$work/source
mkdir "$src"
tar --no-same-owner --strip-components=1 -xzf "$1" -C "$src"
patch -d "$src" -p1 --batch --fuzz=0 < "$video/libva-loader.patch"
meson setup "$work/build" "$src" --prefix=/usr --buildtype=release --wrap-mode=nodownload \
    -Ddriverdir=@loader:/usr/lib/dri -Dwith_x11=no -Dwith_glx=no -Dwith_wayland=no
ninja -C "$work/build" -j "$jobs"

mkdir "$out/lib"
for lib in libva libva-drm; do
    cp -L "$work/build/va/$lib.so.2" "$out/lib/$lib.so.2"
done
set -- -O2 -Wall -Wextra -I"$work/build" -I"$src" -I"$video/../shroot/include"
if [ -n "$probes" ]; then set -- "$@" -Werror; fi
cc "$@" -fPIC $(pkg-config --cflags libdrm) -c "$video/client.c" -o "$work/client.o"
c++ "$@" -std=c++17 -fPIC -shared -Wl,-z,defs "$video/driver.cpp" "$work/client.o" \
    $(pkg-config --cflags --libs libdrm) -o "$out/lib/shroot_drv_video.so"
[ -n "$probes" ] || exit 0
tests=$video/tests
set -- "$@" -L"$work/build/va" -lva-drm -lva
cc "$tests/prime.c" "$@" -o "$out/prime"
cc "$tests/reopen.c" "$@" -lseccomp -o "$out/reopen"
