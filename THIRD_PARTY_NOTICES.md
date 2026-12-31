# Third-Party Notices

## Java library desugaring

The Android build uses Google's [desugar_jdk_libs](https://github.com/google/desugar_jdk_libs)
(`desugar_jdk_libs_nio` 2.1.5) to provide Java library APIs on earlier Android
versions. MagicDesk and both Linux and Native Capsules include the corresponding
[GPL v2 with Classpath Exception](LICENSES/desugar_jdk_libs.txt).

## Shroot system Vulkan

MagicDesk builds the optional Venus session from [Mesa 26.3.1 and Venus
protocol 1.1.3](native/venus/guest.cmake) for Linux and [virglrenderer 1.3.0
and libepoxy 1.5.10](native/venus/android.cmake) for Android. The vtest
listener uses a MagicDesk-owned session socket.

The [Mesa vtest patch](native/venus/mesa-vtest.patch) and [Android renderer
patch](native/venus/virgl-android.patch) adapt work by
[DroidDeck contributors](https://gitlab.com/droiddeck/DroidDeck/-/tree/88711b4ff9ae3de098facaf33d9f7babd0c38ab8/tools/venus)
and BattleTempest (DroidDeck-Pixel, device mutex lifetime), under the
[GPL v3](LICENSE). No binaries or downloads from that project are used.
The [license notices](LICENSES/venus) are included in the APK.

## AndroidSVG

MagicDesk uses [AndroidSVG](https://github.com/BigBadaboom/androidsvg)
to render Linux SVG artwork. License: Apache License 2.0.

## RE2/J

Terminal auto-replies use [RE2/J](https://github.com/google/re2j)
under the [Go license](LICENSES/RE2J.txt).

## Lucide icons

MagicDesk controls use Lucide's `sliders-horizontal`, `settings`, `volume-2`,
`volume-x`, `plus`, `minus`, `cast`, `log-out`, `list`, `wifi`, `wifi-off`,
`signal`, and `ethernet-port` icons, converted
to Android VectorDrawables.
The applicable ISC and Feather MIT notices are included in the APK:
[`lucide.txt`](app/src/main/assets/licenses/lucide.txt).

- Upstream: https://github.com/lucide-icons/lucide

## Termux terminal-emulator

MagicDesk uses the `terminal-emulator` module from Termux app version
`v0.118.3` to parse terminal byte streams and maintain terminal screen state.
MagicDesk owns the PTY process lifecycle, Binder transport, input integration,
selection, and rendering; it does not package Termux's native `libtermux.so`.

- Upstream: https://github.com/termux/termux-app/tree/v0.118.3/terminal-emulator
- Copyright: The Termux Authors
- License: Apache License 2.0; see
  [`third_party/termux-terminal-emulator/LICENSE`](third_party/termux-terminal-emulator/LICENSE)

## Android Shell

MagicDesk builds mksh R59c from a hash-verified upstream archive and applies
its [persistent history patch](native/android-shell/history.patch) to a
private build copy. The executable is packaged
in the APK; it does not replace Android's system shell or Termux/guest shells.
Copyright and license notices, including embedded Unicode notices, are collected
from the source files into `assets/licenses/mksh/NOTICE.txt`.

- Upstream: https://github.com/mirabilos/mksh-cvs2git
- Original release archive mirror: https://deb.debian.org/debian/pool/main/m/mksh/mksh_59c.orig.tar.gz
- Build adapter: [`native/android-shell`](native/android-shell).

## SSH Client

MagicDesk and Native Capsules include the Dropbear 2026.95 client
(`dbclient`, exposed as `ssh`) and `dropbearkey`, not the SSH server.
The [Android build](native/android-ssh/CMakeLists.txt) pins the source archive
and applies the terminal and forwarding patches. The APK includes the
Dropbear, LibTomCrypt and LibTomMath notices under `assets/licenses/dropbear/`.

## D-Bus Client Library

The shared Linux settings/automation helper statically links libdbus 1.16.2
for appearance, AT-SPI2 and D-Bus operations, from hash-verified upstream sources.
A build-only patch omits test fixtures in the client-only
configuration; the library sources are unchanged. The APK includes neither
`dbus-daemon` nor the D-Bus command-line tools. Copyright and license texts are packaged under
`assets/licenses/dbus`.

- Source: https://dbus.freedesktop.org/releases/dbus/dbus-1.16.2.tar.xz
- License: AFL-2.1 OR GPL-2.0-or-later; MagicDesk uses the GPL option.
- Build and adapter: [`native/linux-settings`](native/linux-settings).

## Embedded Termux:X11

MagicDesk embeds the native X server and protocol/graphics adapters from its
[MagicDesk X11 fork](https://github.com/mekhontsev/magicdesk-x11), pinned by
the `vendor/magicdesk-x11` submodule. It does not require the standalone
Termux:X11 Android application. Java, Binder and JNI integration is owned by
MagicDesk's local `x11-runtime` module. X11 and Wayland use MagicDesk's shared
`hosted-runtime` graphics backend and Android frame presenter.

- Upstream: https://github.com/termux/termux-x11
- License: GNU GPL version 3; see
  [`vendor/magicdesk-x11/LICENSE`](https://github.com/mekhontsev/magicdesk-x11/blob/682ad0cb643d1494a34baa321a1a0e4eab2389e1/LICENSE).
- X server and graphics dependencies retain their individual copyright and
  license notices. The library packages their `COPYING` and `LICENSE` files
  under `assets/licenses/magicdesk-x11` in the APK.
- Corresponding source archives include the fork, recursively pinned native
  dependencies, modifications and build scripts; see [licensing](docs/licensing.md).

## Android windows in Linux

The X11 client builds libxcb and xcb-proto 1.17.0 from
[pinned sources](native/android-window/xcb.cmake), with libXau from the
embedded X11 tree. The APK includes their notices in
`assets/licenses/android-window` and `assets/licenses/magicdesk-x11/libxau`.
The Wayland client shares the dependencies and notices of Embedded Wayland.

## Guest Runtime SQLite

MagicDesk's packaged Shroot filesystem service statically links unmodified
SQLite 3.51.3. The amalgamation archive and SHA-256 are pinned in Shroot's
[SQLite provider definition](https://github.com/mekhontsev/shroot/blob/develop/cmake/SQLite.cmake).
SQLite is public domain; its dedication is packaged under
`assets/licenses/guest-images/sqlite.txt`. It is not linked into the bootstrap
or syscall handler. Debian fixture packages are development inputs and are not
included in the APK.

## Guest Packet Stack

Shroot statically links lwIP 2.2.1 under its BSD-style license. The source
archive at commit `77dcd25a72509eb83f72b033d219b1d40cd8eb95` and its SHA-256
are pinned in [`native/shroot/lwip/CMakeLists.txt`](https://github.com/mekhontsev/shroot/blob/develop/lwip/CMakeLists.txt).
The adjacent `context.patch` moves mutable protocol state into independent
namespace contexts. Upstream's copyright and license text is packaged at
`assets/licenses/guest-images/lwip.txt`. This native packet stack is not loaded
into ART or the freestanding syscall bootstrap.

## Guest Image Import

The native guest image utility links libarchive 3.8.9 (BSD-style licenses),
zlib 1.3.2 (zlib license), Zstandard 1.5.7 (BSD license) and liblzma 5.8.4
(0BSD, XZ decoding only). HTTPS installation uses libcurl 8.23.0 with Mbed
TLS 3.6.7 (Apache-2.0). The image utility, supervisor and filesystem service
also use a [SHA-256/HMAC subset](https://github.com/mekhontsev/shroot/blob/develop/digest-dependencies.cmake)
from the same Mbed TLS sources. User and Shell consoles and Native Capsules
include the curl HTTP(S) command.
See Shroot's [archive dependencies](https://github.com/mekhontsev/shroot/blob/develop/image-dependencies.cmake)
and [HTTP/TLS dependencies](https://github.com/mekhontsev/shroot/blob/develop/cmake/ImageHttp.cmake)
for the pinned sources. Their notices are packaged under `assets/licenses/guest-images`,
including `curl.txt` and `mbedtls.txt`. The guest syscall adapter does not link
the archive codecs or HTTP/TLS stack.

## Embedded Wayland

The `wayland-runtime` module builds pinned upstream wlroots, Wayland,
wayland-protocols, Pixman, libdrm, libxkbcommon and libffi. Source archive URLs
and SHA-256 hashes are recorded in
[`native-deps/CMakeLists.txt`](wayland-runtime/native-deps/CMakeLists.txt).
The build preserves their license notices under `assets/licenses/wayland` in
the APK, including libdrm's per-file notices. The local Android shared-memory
adapter is applied as a checked source patch; wlroots is not a fork.

## PipeWire Audio

`audio-runtime` builds PipeWire 1.4.9 from a hash-verified upstream archive.
Bionic compatibility and executor-owned FD admission are local source patches.
The APK contains the native and Pulse protocol modules, audio adapters and SPA
support/converters, not PulseAudio, WirePlumber, ALSA drivers or a D-Bus daemon.
PipeWire's MIT license notices are packaged under `assets/licenses/pipewire`.
Source URL, checksum and patches are in
[`audio-runtime/native-deps`](audio-runtime/native-deps).

## JetBrains Mono Nerd Font Mono

Console bundles the unmodified regular, bold, italic and bold-italic faces of
JetBrains Mono NL Nerd Font Mono, from Nerd Fonts `v3.5.1` (JetBrains Mono `2.304`).
The font is included in the APK; it does not require downloading fonts or installing Termux.

- Upstream: https://github.com/ryanoasis/nerd-fonts/releases/tag/v3.5.1
- Font license: SIL Open Font License 1.1. The [upstream notices and icon-set attribution](third_party/jetbrains-mono-nerd-font)
  are packaged under `assets/jetbrains-mono-nerd-font/`.

## Unicode Character Data

The terminal's box-drawing topology follows the character names in Unicode 17.0
`UnicodeData.txt`. The applicable Unicode License v3 is included in the APK:
[`third_party/unicode/LICENSE.txt`](third_party/unicode/LICENSE.txt).

## Keyboard Layout Data

MagicDesk includes the installed data from [xkeyboard-config](https://gitlab.freedesktop.org/xkeyboard-config/xkeyboard-config)
2.48 (Termux package 2.48-1). Its copyright and license notices are included
as `COPYING` in `app/src/main/assets/xkeyboard-config-2.48.zip`. This is data,
not a runtime dependency on Termux. To reproduce the asset from that package:

```sh
python scripts/package-keyboard-data.py "$PREFIX/share/X11/xkb" \
    "$PREFIX/share/doc/xkeyboard-config/copyright" app/src/main/assets/xkeyboard-config-2.48.zip
```
