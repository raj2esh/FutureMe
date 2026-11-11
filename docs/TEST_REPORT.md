# Test report (2026-11-07, updated after on-device feature checks)

## On-device feature checks (round 2)
- JVM unit tests now **142** (added recovery-key backup round trip + header-mode regression test).
- Device instrumented suite now **13 tests**: passed on 3 consecutive full runs. One earlier full run had 1 failing test that I did not identify (the run began with leftover restored test data in the app; the two reruns and a third all passed). Treat as an unexplained intermittent failure.
- DEVICE VERIFIED (automated, real hardware): photo from a content URI -> encrypted vault -> decrypts and decodes; real microphone recording -> encrypted -> decrypts and plays (duration checked); PDF export (multi-page, with photo) rendered back with PdfRenderer and contains ink; sealed capsule export refused; encrypted backup -> delete everything (keys destroyed) -> restore on the real Keystore, including attachment and reflection; widget provider registered and layout inflates; biometric capability = available on this phone.
- DEVICE VERIFIED (driven through the real UI over adb): Profile -> Backup & recovery -> system "save" dialog -> file written (577 B, starts `FMBK`, contains no plaintext) -> Delete all data (type DELETE) -> system picker -> recovery key -> "Restored 1 capsule(s)" -> letter back with title, status and mood.
- **Bug found by this check and fixed**: restore failed ("not a Future Me backup") for every backup made in recovery-key mode, the recommended default. `BackupCrypto.readHeader` called `buf.get()` inside a `firstOrNull` lambda, consuming one byte per candidate; mode 0 matched first so every earlier test (passphrase mode only) passed. Fixed, regression tests added. Backups created by the old build remain restorable (file format unchanged).
- Test-environment gotcha: on this vivo phone, an instrumentation process with no foreground activity is suspended mid-test (observed: CPU time frozen, even a watchdog thread silent). Device tests that run long must keep an activity resumed (`ActivityScenarioRule`). A real user backgrounding the app during a long export may hit the same suspension; the export would resume when the app returns.
- STILL NOT verified on device: the photo/video/document picker UIs (not driven because they show personal photos), the biometric prompt itself (needs a finger/PIN), a widget actually placed on the home screen, reboot/timezone/Doze delivery, dark mode, TalkBack, other Android versions.


Levels: IMPLEMENTED < UNIT TESTED < ANDROID COMPILED < DEVICE VERIFIED < RELEASE VERIFIED.

## Evidence (himtenduh, clean build)
- `./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:bundleRelease` -> BUILD SUCCESSFUL.
- JVM unit tests: **140 run, 0 failed** (pure Kotlin + Robolectric/Room in-memory). Suites: FieldCipher, StreamCrypto, WrappedKeyRing, Delivery (presets, month-end, leap day, DST gap/overlap incl. Lord Howe 30-min, fixed instant, boundaries, countdown), Domain/state machine, Markdown+Undo, Autosaver, CapsuleRepository (seal/open/atomicity/unreadable/exactly-once claim/cascade), Attachments + rotation + backup/restore + deletion, DeliveryReconciler (duplicates, denied permission, failure retry, overdue), AI service/parsers/policy.
- Lint (debug): 0 errors after fixing 4 real ones (API-33 `readNBytes` crash on Android 8-12, missing notification permission guard, API 27 theme attribute, Activity cast).
- Debug APK 15.6 MB, release (R8) APK 2.74 MB unsigned, AAB 6.0 MB unsigned. Merged manifest has no INTERNET (aapt2).
- Device: vivo V2312, Android 15, USB adb. Instrumented suite **5/5 pass** (twice): real Keystore round-trip/restart/rotation/key-loss; WorkManager delivery of a capsule sealed 6 s ahead -> READY_TO_OPEN + exactly one notification, no duplicate on re-reconcile, then opened; overdue capsule caught up by foreground reconcile; direct notification visible to system; UI smoke (5 tabs, editor typing -> "Saved on this phone", seal screen gating).
- Release (R8) build signed with a throwaway key (not kept) launched on the phone, navigated tabs, no crash. Uninstalled afterwards. This is a smoke check only, not RELEASE VERIFIED.

## NOT verified (do not assume working)
Reboot / timezone / clock-change rescheduling on device; Doze or vivo background kill over time; photo/video/document pickers; microphone recording and playback; encrypted attachment viewing in UI; PDF export output; widget; biometric lock and prompt; backup/restore through the system file picker (logic is JVM tested); key-lost recovery screen; notification-permission denial flow on device; Android versions other than 15; small/large screens; TalkBack; dark-mode visual review (only light mode was seen on the phone); schema migrations (none exist).
Release signing, Play upload, and production readiness: NOT done.
