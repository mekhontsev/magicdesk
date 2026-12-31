# MagicDesk X11 Runtime

MagicDesk's embedded X11 library requires [Android 11 / API 30 or later](../docs/runtime-api-levels.md).
It owns Java, Binder and JNI integration and builds `libXlorie.so` from the pinned native engine
in [vendor/magicdesk-x11](../vendor/magicdesk-x11).

## Scope

The module owns the X server entry point, authenticated Binder connection,
borrowed outputs, protocol input and content-transfer adapters. Shared graphics,
buffer transport and Android frame presentation belong to `hosted-runtime`.
The application owns command execution, session retention, Android placement, clipboard focus
and URI grants. Neither Desktop nor HOME is a module prerequisite.

The server runs under the selected Termux UID or MagicDesk's app UID; client
commands can use a separate authorized executor. Rendering always uses the
host app UID. The native [embedding contract](https://github.com/mekhontsev/magicdesk-x11/blob/682ad0cb643d1494a34baa321a1a0e4eab2389e1/docs/embedding.md)
is independent of Java classes and Android application policy.

See [Embedded X11](../docs/x11.md) for lifecycle, startup protocol, host boundaries,
limits and verification. The [example](example) is a test-only Gradle application
for output and server lifecycle checks; it is not part of the MagicDesk APK.

## Verification

From the repository root:

```sh
./gradlew :x11-runtime:testDebugUnitTest :x11-runtime:lintDebug :app:assembleDebug
./gradlew -p x11-runtime/example :app:assembleDebug :app:lintDebug
sh scripts/verify-native.sh
```

For an on-device check outside the APK, enable `LORIE_BUILD_SMOKE` in the
module's native CMake build and build the `x11-surface-smoke` target. Run it
with writable `TMPDIR` and `XKB_CONFIG_ROOT` pointing to an XKB data tree.
Run again with the `software` argument. The fixture checks actual pixels on
Android image-reader surfaces across output and connection replacement.

Embedded X11 still needs device testing on Android 11-14.
See the [verification procedure](../docs/x11.md#verification).

## Licensing

The module is part of MagicDesk. The native engine and its dependencies retain
their own notices, collected into the APK by this module's build. See
[Third-party notices](../THIRD_PARTY_NOTICES.md) and
[Licensing and source availability](../docs/licensing.md).
