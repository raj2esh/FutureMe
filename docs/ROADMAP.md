# Future Me — Roadmap & Phase 1 plan

Gate: each phase ends with a written report + device verification; I stop for your review before the next phase.

## Roadmap
| Phase | Scope | Exit criteria |
|---|---|---|
| 0 (this doc) | Env audit, architecture, schema, risks | You approve / adjust |
| 1 Foundation | Project + toolchain, theme, nav shell, Home, letter editor (all fields, prompts, autosave, draft recovery), Room v1, encrypted text storage | Create/edit/recover a draft offline, kill-app test, unit + UI tests, debug APK on phone |
| 2 Time capsule | Time cards, DeliveryCalculator, seal ceremony, edit-lock setting, Countdown screen, capsule mgmt, layered scheduler + notifications, opening animation, reflection Qs | Real-device: reboot / force-stop / Doze / tz-change delivery tests pass; boundary unit tests |
| 3 AI | Provider abstraction, consent UI, predictions, future letter (tones, regenerate, save), past-vs-present summary | Needs backend decision (R1); schema-validated JSON, safety behaviour tests |
| 4 Memory | Photos (Photo Picker), voice, short video, documents, timeline, PDF export, widget, daily thought | Encrypted attachments round-trip; export opens correctly |
| 5 Security & release | Biometric lock, recovery export/backup, billing + entitlements, accessibility pass, perf, R8, signed AAB | Release checklist like DocuSmart's |
| Later modules | Birthday / graduation / relationship capsules, AI memory summary, cloud sync, anonymous inspiration (needs moderation) | Each independent behind a flag |

## Phase 1 implementation plan (after approval)
1. `~/RJ/FutureMe/` scaffold: `env.sh` (reuses DocuSmart JDK/SDK/Gradle, own GRADLE_USER_HOME), version catalog, Gradle project (`:app`), Hilt, KSP, Room schema export, lint config, `docs/ADR-001..` log.
2. Core: injectable `Clock`, dispatchers, `Result` types, `Crypto` (Keystore-wrapped DEK, AES-GCM field encryption) with unit tests.
3. Data: Room v1 (`user_profile`, `time_capsule`, `capsule_section`, `draft`, plus stubs for later tables only if cheap), DAOs, repositories, first migration test harness.
4. Theme: colour/type/shape tokens, glass card, gradient background, fonts, light reduced-motion handling.
5. Navigation shell: 5-tab bottom bar, Home ("Hello, dreamer." / CTA "Write to Future Me"), placeholder-free empty states for sections that have no data yet.
6. Letter editor: title/body, mood picker, optional fields, writing-prompt chips, formatting (Markdown subset), autosave (debounced + on stop), draft recovery banner on next launch, discard confirmation. Sealing itself lands in Phase 2 — in Phase 1 a letter stays a safe draft.
7. Tests: domain/crypto/DAO unit tests, editor ViewModel tests, a few Compose tests; kill-process-mid-typing device test.
8. Build debug APK on himtenduh, install on vivo (phone awake/unlocked), write `docs/PHASE1_REPORT.md`, stop for review.

## Decisions I need from you (defaults in bold)
1. Application id / package: **`com.hey.futureme`** (matches your DocuSmart `com.hey.*` pattern).
2. minSdk: **26** (covers ~95%+ devices; simplifies notifications/crypto).
3. AI backend (Phase 3, not needed now): own small proxy service on a server you control vs. a managed option — can wait until Phase 3.
4. Anonymous inspiration: **defer past v1** (needs moderation/UGC policy).
5. Toolchain: **reuse DocuSmart's read-only** vs. a separate copy.
6. Delivery time-of-day default: **09:00 local** (user-adjustable).
