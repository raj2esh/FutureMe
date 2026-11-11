# Release guide
Signing: copy `keystore.properties.example` to `keystore.properties` (git-ignored) with storeFile/storePassword/keyAlias/keyPassword. Without it `assembleRelease` yields an unsigned APK and `bundleRelease` an unsigned AAB. No production credentials exist or were generated.
Debug builds use `app.futureme.debug` (side by side with release). R8 + resource shrinking are on for release.
Checklist before publishing: create an upload key; run `:app:lintDebug :app:testDebugUnitTest :app:assembleRelease :app:bundleRelease`; sign; install the signed release on a device and re-run the manual checks in TEST_REPORT.md (backup/restore, biometric, pickers, PDF, widget, reboot delivery); fill the Play Data Safety form (no data collected, no network); name/trademark clearance for "Future Me"; privacy policy URL; version bump.
Not verified for release: signed build, Play pre-launch, reboot/Doze delivery, any Android version other than 15.
- Play Store drafts: docs/play_store/ (listing, data safety, privacy policy, graphics). Signed AAB built 2026-11-09; see RELEASE_GUIDE.
