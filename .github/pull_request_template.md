## Summary

Describe the behavior changed and why.

## Verification

- [ ] `./gradlew verifyDevelopment` passes.
- [ ] Relevant device or UI behavior was tested, or is not affected.
- [ ] No IDE metadata, local configuration, credentials, or device reports are included.

## Compatibility

Describe any Android, firmware, or hardware assumptions. Device-specific
behavior should remain behind capability checks and platform drivers so the
project continues to ship as one MagicDesk APK from one codebase.
Preserve the Android 11 minimum for shared tools and Android 15 for managed Desktop;
state which layer was tested and any missing native/device coverage.
