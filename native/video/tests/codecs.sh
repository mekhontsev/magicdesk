#!/bin/sh
# Compare complete NV12 frames, in presentation order, including decoder drain.
set -eu
node=${1:?Usage: sh codecs.sh RENDER_NODE [WIDTHxHEIGHT [FRAMES]]}
size=${2:-640x360}
frames=${3:-48}
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT

ff() { ffmpeg -nostdin -v error -xerror -y "$@"; }

check() {
    label=$1
    file=$dir/$2
    shift 2
    ff -f lavfi -i "testsrc2=size=$size:rate=60" -frames:v "$frames" -pix_fmt yuv420p "$@" "$file"
    ff -hwaccel none -i "$file" -vf format=nv12 -f framecrc "$dir/software"
    # hwdownload fails instead of silently accepting a software fallback.
    ff -hwaccel vaapi -hwaccel_device "$node" -hwaccel_output_format vaapi -i "$file" \
        -vf hwdownload,format=nv12 -f framecrc "$dir/hardware"
    for method in software hardware; do
        awk '/^0,/ { print $NF }' "$dir/$method" > "$dir/$method.sum"
        test "$(wc -l < "$dir/$method.sum")" -eq "$frames"
    done
    cmp "$dir/software.sum" "$dir/hardware.sum"
    printf 'PASS %s %s %s frames\n' "$label" "$size" "$frames"
}

avc() {
    check "AVC $1$3" avc.h264 -c:v libx264 -preset veryfast -threads 3 -profile:v "$1" \
        -bf "$2" -x264-params "aud=1:keyint=24:scenecut=0$3"
}

hevc() {
    check "HEVC Main$1" hevc.hevc -c:v libx265 -preset veryfast \
        -x265-params "pools=2:frame-threads=1:log-level=error:aud=1:keyint=24:scenecut=0:bframes=3$1"
}

check VP9 vp9.ivf -c:v libvpx-vp9 -threads 3 -cpu-used 5 -crf 36 -b:v 0
avc baseline 0 ''
avc main 2 :slices=3
avc high 3 ''
avc high 3 :cqm=jvt:slices=4
hevc ''
hevc :slices=3
hevc :scaling-list=default
check AV1 av1.obu -c:v libaom-av1 -threads 3 -cpu-used 8 -crf 40 -tiles 2x2
check "AV1 realtime" live.obu -c:v libaom-av1 -threads 3 -cpu-used 8 -crf 40 -usage realtime -lag-in-frames 0
