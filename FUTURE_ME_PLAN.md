# Future Me: plan and remaining-work checklist

NOTE (honest history): the prompt described an existing Phase 1 (65 JVM tests, README, docs). None existed on himtenduh or the laptop (verified by search; user chose "build from scratch"). Everything here was written in this session; no "65 tests" were preserved. Current JVM test count is in docs/TEST_REPORT.md.

| Phase | Scope | Status |
|---|---|---|
| 1 Foundation | project, theme, 5 tabs, Home, editor (autosave, recovery, formatting, undo, prompts), encrypted Room, Keystore | IMPLEMENTED, UNIT TESTED, ANDROID COMPILED, DEVICE VERIFIED (smoke + autosave in UI test) |
| 2 Capsule engine | presets/custom date, DST rules, preview, atomic sealing, state machine, countdown, WorkManager + reconcile + system-event receiver, notifications, opening ceremony | IMPLEMENTED, UNIT TESTED, DEVICE VERIFIED (WorkManager delivery + notification, catch-up); reboot / timezone-change NOT device verified |
| 3 AI | provider interface, prompts v1, strict parsers, rate limit, consent UI, honest disabled state | IMPLEMENTED, UNIT TESTED (fake provider in tests only); no provider exists, so nothing to verify on a device |
| 4 Memory | photo/video/doc pickers, voice recorder, encrypted vault, previews, timeline, thoughts, templates, PDF, widget | IMPLEMENTED, UNIT TESTED (vault, crypto, policy), ANDROID COMPILED; pickers, recorder, PDF, widget NOT device verified |
| 5 Security | biometric lock, FLAG_SECURE, key rotation, encrypted backup/restore, deletion | IMPLEMENTED, UNIT TESTED (rotation, backup, deletion); biometric + backup UI NOT device verified |
| 6 Integration | compile, lint, device tests, release | debug + R8 release build, lint clean, 5 device tests; release not signed or published |

## Known gaps / not done
- No reboot, timezone-change, or Doze device tests; vivo background-kill behaviour untested over days.
- Device verified in round 2: backup/restore (incl. system picker UI), mic recording, photo attach from URI, PDF export, widget layout. Not verified: photo/video/document picker UIs, biometric prompt, widget placed on home screen.
- Schema is v1; no migration has ever been needed, so migration code is an empty list (destructive migration is not enabled). Migration tests: none yet.
- Premium/billing intentionally absent. Cloud sync/backup absent. AI provider absent. Anonymous inspiration (UGC) not built.
- Strings are hard-coded English (no localisation). Accessibility: content descriptions on key visuals, reduce-motion setting, TalkBack skips animation; no formal TalkBack audit.
- Rich-text is a markdown subset (bold, italic, bullets).
