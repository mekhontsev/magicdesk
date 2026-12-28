# Guest VA-API probes

## Queue and Android ownership

Build `ivf.c` and `queue.c` separately with `../client.c`, Shroot's public
include directory and the libdrm include flags. A statically linked ARM64
build needs no guest packages. Put `ivf.c`'s executable at `/md-ivf-test`,
the queue executable at `/md-queue-test` and a 240-frame 1080p VP9 Profile 0
IVF clip with motion at `/md-video-1080.ivf` in a temporary rootfs containing
the marker under `rootfs/`. That marker requires kernel sync-file support.
Use the Shroot render node, not a physical GPU that already occupies a minor.

In both User and Shell, import the archive into a fresh library and run:

```sh
shroot --library "$library" exec test -- /md-ivf-test "$node" /md-video-1080.ivf
shroot --library "$library" exec test -- /md-queue-test "$node" live
```

Require the same frame count and luma checksum for both identities. For
negative controls, run the queue probe with `none` after unsetting
`MAGICDESK_COMMAND_RENDER` in a subshell, `missing` with an explicit
`--render-provider` naming an absent endpoint, and `foreign` with the other
executor's endpoint. The latter must be denied, not merely absent.

To test the [video switch](../../../docs/graphics.md#video-decoding), keep
both host consoles open and switch decoding off. In fresh User and Shell
consoles the same probe must report `PASS none` without any environment
overrides. Repeat the IVF check from the original consoles. Turn decoding
back on and verify `live` in new consoles and `none` in the disabled pair.
Remove the temporary libraries and archives after the checks.

For an independent UID, build the [source capsule fixture](../../../tests/shroot/recipe-workflows.md#shared-folders-between-capsules)
using that archive. On a fresh debug installation, run:

```sh
am instrument -w -e video "$node" io.github.mekhontsev.magicdesk.guesttemplate.test/io.github.mekhontsev.magicdesk.documents.FolderInstrumentation
```

Require `PASS video`, a distinct UID, 240 frames, 239 changes, and the
same checksum. The fixture also checks that closing admission wakes an
idle connected client. Remove both test APKs after the run.

## VA-API

Build inside the ARM64 guest, with the video tree and the matching
`native/shroot/include/shroot_render.h` in their checkout layout:

```sh
sh native/video/build-va.sh libva-2.24.1.tar.gz /tmp/va-test 3 --probes
```

Use the libva release archive pinned by ShrootKit, with a single source root. The build
needs a C/C++17 toolchain, Linux headers, Meson, Ninja, pkg-config, patch,
libdrm development files and libseccomp development files (test only).
It does not install anything. The Android provider is supplied by the APK.

Use a disposable launch. Prepend the output `lib` directory to
`LD_LIBRARY_PATH` for the probes only. If the client clears that environment
on musl, bind a prepared `/etc/ld-musl-aarch64.path` for that launch,
preserving its other entries. Keep the system libva files intact.

The private libva build searches by module name (`@loader`) before the
usual DRI directory. This lets musl reuse a resident module without
reopening its path. The DRM backend can identify a live render descriptor
without depending on access to sysfs and device paths.

Run `prime` and `reopen` from the output directory, each with the guest
render node as its sole argument. The latter restricts file access after
the first display is destroyed. For a negative control, set
`LIBVA_DRIVERS_PATH=/tmp/va-test/lib` to force absolute-path loading on musl.

Compare complete NV12 frames with a separate software decoder, including
chroma, presentation order and frame count:

```sh
ffmpeg -hwaccel vaapi -hwaccel_device "$node" -hwaccel_output_format vaapi \
    -i "$clip" -an -vf hwdownload,format=nv12 -f framecrc hw.crc
ffmpeg -hwaccel none -i "$clip" -an -vf format=nv12 -f framecrc sw.crc
cmp hw.crc sw.crc
```

For the profile matrix, run `sh native/video/tests/codecs.sh "$node"`
with FFmpeg built with libvpx, x264, x265 and libaom. Optional second
and third arguments select dimensions and frame count. This exercises
multi-slice streams, scaling lists, reordered pictures, AV1 tiles, hidden
references and immediate readback. A missing encoder or decoder is not a
passing row. The Android log reports decoded pictures (including hidden
ones) and additional AV1 reference updates separately.

The single-picture admission samples in `../samples.h` come from
`ffmpeg -f lavfi -i color=red:size=256x144 -frames:v 1 -pix_fmt yuv420p`
with the following encoder and output options:

* H.264: `-c:v libx264 -profile:v PROFILE -x264-params threads=1:scenecut=0 -bf B -bsf:v filter_units=remove_types=6 -f h264`,
  with baseline/0, main/3 and high/3 respectively.
* HEVC: `-c:v libx265 -x265-params pools=none:frame-threads=1:bframes=3:info=0 -f hevc`.
* VP9: `-c:v libvpx-vp9 -threads 1 -f ivf`, excluding the 32-byte file
  and 12-byte record headers.
* AV1: `-c:v libaom-av1 -cpu-used 8 -threads 1 -f obu`.

For a paced decode-only comparison, run a four-second, 60 fps clip at
each resolution three times per process. Repeat the pair in reverse order:

```sh
ffmpeg -nostdin -benchmark -nostats -readrate 1 -readrate_initial_burst 0.001 \
    -stream_loop 2 -hwaccel vaapi -hwaccel_device "$node" \
    -hwaccel_output_format vaapi -i "$clip" -an -f null -
ffmpeg -nostdin -benchmark -nostats -readrate 1 -readrate_initial_burst 0.001 \
    -stream_loop 2 -hwaccel none -i "$clip" -an -f null -
```

Check the output format, 720 frames, elapsed time and Android component.
Time the whole Shroot command from the host shell. Add the changes in user
and system CPU time for the provider app and the hardware codec service over
that interval, checking process identities and converting ticks with
`getconf CLK_TCK`. These process totals can include unrelated work. FFmpeg's
own benchmark is a subset, not an additional cost. Do not include a frame
download or checksum in this run, or interpret throughput as display FPS.

For browser playback, omit decoder switches and `--kiosk` to launch the
distribution's browser with just the test URL and a disposable home.
Repeat in a new session with the provider disabled: the guest should keep
its platform render node without exposing a Shroot PCI adapter, and there
should be no Android decoder activity for that run. Compare `browser.py --hardware`
with `--software` to request or disable accelerated decoding with the same
graphics settings. A successful exit alone does not prove hardware use.
When the host also has a physical render node, compare the default Chromium
run with just `--chromium-arg="--hardware-video-device-path=$SHROOT_RENDER_NODE"`
in the guest. This isolates node selection from the GL and feature switches
in `--hardware`. First verify that the variable names a character device.
For one-off Chromium diagnosis, `--chromium-arg=ARG` appends a browser flag;
for example, compare the default with
`--chromium-arg=--disable-features=GpuPersistentCache`. This is test-only and
must not be added to a recipe or production launch.
Use a new provider log interval
for each run and check the decoded picture count against the input.
Use `--plays 3` to separate initial setup from subsequent loads in one
browser process. Use `--launches 2` to compare two browser processes with
the same disposable profile and cache. Use one launch per output capture:
restarting the browser destroys the observed Wayland window.
Compare elapsed playback, dropped frames and callback
counts for each load. `presentedSpan` counts submissions reported by the
browser between the first and last video callbacks, inclusive. It can
include frames with no callback and miss frames outside that interval.
Neither counter measures physical display refresh.
For diagnosis, add `--timings` outside CPU benchmarks. `cumulativeDrops`
samples the browser counter at the first callback, the first callback at
or after each quarter of the movie, and the end. A missing sample is null.
The callback intervals describe JavaScript delivery, not video frame times.
Use `--check-sandbox` outside the timed run. It requires additional
guest seccomp filters on Firefox content and RDD processes, or on
Chromium renderers and its GPU process, in the launched browser's session.
It requires `Seccomp_filters` in guest procfs. This checks filter installation,
not individual rules or other sandbox mechanisms. Missing roles fail the check.
For a full-resolution test, configure an output matching the movie, pass
`--kiosk --native-size` and check the actual output dimensions separately.
The page starts playback only when the viewport matches the stream in
device pixels. It checks again at its first video callback, on resize
and at the end. Omit `--native-size` to test scaled playback.
Verify output separately with `--pixels`. Its final canvas readback can
consume substantial CPU after playback and must not enter a CPU benchmark.
A single decoded picture followed by software playback is not a hardware
pass.

### Count pictures at the Android output

Run this separately from CPU and timing measurements. On the controller,
use FFmpeg with libvpx to mark a 240-frame, 60 fps clip. The command checks
that the encoded counter decodes in order:

```sh
python3 native/video/tests/output.py mark video.ivf marked.webm
```

Play the marked movie with `browser.py --kiosk --native-size --hardware --check-sandbox --plays 3`
in a single-window offscreen session matching the movie size. Start the
observer immediately after submitting the asynchronous `graphics.execute`
command, using its session and operation IDs. It uses the controller's
configured MagicDesk MCP connection with the content grant.

```sh
python3 native/video/tests/output.py watch "$session" "$operation" --plays 3
```

The observer waits for changes to one row of the offscreen output and
decodes its strips after playback. `distinct` is a lower bound on pictures
that reached Android, not a physical display measurement. `sequenceGaps`
counts output revisions between the first and last observed markers that
did not return a strip. These can include identical repaints or changes
missed by the observer. Check the first and last numbers, any backward
steps, and the browser and decoder counters separately. Compare
`distinctByQuarter` (four groups of 60 numbered pictures) with changes in
the browser's drop counter to separate startup from sustained losses.
