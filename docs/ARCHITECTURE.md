# Future Me — Architecture (v0.1, proposal awaiting approval)

Status: PLAN ONLY. No application code exists yet.

## 0. Environment findings (himtenduh, 2026-11-07)
- Host `t25089@10.8.1.106`; all work lives under `~/RJ/FutureMe/` (no existing FutureMe/Capsule project found; nothing overwritten).
- Reusable toolchain at `~/RJ/DocuSmart/toolchain`: JDK 21.0.13, Gradle 9.8.2, Android SDK platforms 35/36/37, build-tools 34-37. System `java` is 11 (unsuitable) so we source an `env.sh` like DocuSmart's.
- Disk: /usershome 97% full (623 GB free) -> reuse the toolchain read-only instead of duplicating; own `GRADLE_USER_HOME` under FutureMe.
- Device testing: vivo V2312 (Android 15) on the laptop's adb; APKs copied locally, never adb-tunnelled to the shared server.
- Proposed layout: `~/RJ/FutureMe/{android-app,docs,logs,build-output,env.sh}`; source mirrored locally and rsynced, same as DocuSmart.

## 1. Product scope decisions
- v1 (Phases 1-5) = local-first app. Everything except AI, cloud backup, and "anonymous inspiration" works offline with no backend.
- AI (Phase 3) and sync/backup need a server we control (see Risks R1). The app never holds an LLM key.
- "Anonymous inspiration" (user-generated content shared between users) is OUT of v1: needs moderation, reporting, and Play UGC policy compliance. Revisit after backend exists.

## 2. Stack
Kotlin 2.x, Jetpack Compose + Material 3, MVVM + unidirectional state (StateFlow), Coroutines/Flow, Room (+KSP), DataStore (Proto-less, Preferences), WorkManager, AlarmManager, Hilt (KSP), Navigation-Compose (type-safe routes), Glance (widget), Coil (images), Media3 (audio/video playback only), BiometricPrompt, Play Billing (Phase 5). minSdk 26, targetSdk 35.
Deliberately NOT used: SQLCipher, Retrofit (use OkHttp+kotlinx.serialization), Firebase, any analytics SDK.

## 3. Module / package layout
Single Gradle module `:app` for Phase 1 (fast iteration), packages enforcing clean-architecture boundaries so splitting later is mechanical:
```
com.<id>.futureme
  core/        clock (injectable Clock), result types, dispatchers, crypto, files
  data/        db (Room), repo impls, datastore, work, ai (remote), billing
  domain/      models, repository interfaces, use cases (SealCapsule, ComputeDelivery, OpenCapsule, ...)
  ui/          theme, components, navigation, feature screens (home, write, capsules, reflections, profile, open)
```
Rule: `domain` has no Android imports (except tiny annotations); `ui` talks to `domain` use cases only. Split into `:core :data :domain :feature-*` once Phase 2 stabilises.

## 4. Data model (Room, schemaVersion 1, `exportSchema=true`, migration tests from v1 on)
Time values: `*_at` = epoch millis UTC (instant). Where wall-clock intent matters we also store the zone.
Sensitive text columns hold AES-GCM ciphertext blobs (see §7) — IDs, dates, status stay plaintext so we can query/index and schedule.

| Table | Columns (key ones) | Notes |
|---|---|---|
| `user_profile` | id (UUID, local), display_name, created_at, prefs_json | Single row now; `remote_user_id` nullable for future sync. |
| `time_capsule` | id (UUID), user_id FK, title_enc, body_enc, mood, status {DRAFT,SEALED,OPENED}, created_at, updated_at, sealed_at, delivery_at, delivery_zone_id, delivery_local_time, allow_editing, opened_at, notified_at, current_age, life_stage, version | Indexes: (status, delivery_at), (user_id, created_at). `DELIVERED` is NOT stored: derived = SEALED && now >= delivery_at (see §6). |
| `capsule_section` | id, capsule_id FK CASCADE, kind {GOALS,WORRIES,EXCITED,HOPE_CHANGE,HOPE_SAME,QUESTION,PREDICTION,PROMPT_ANSWER}, text_enc, position | Structured optional fields -> predictions can later be compared item-by-item (§H). |
| `attachment` | id, capsule_id FK CASCADE, type {PHOTO,AUDIO,VIDEO,DOCUMENT,LOCATION}, file_name (internal), mime, size_bytes, sha256, location_text_enc, created_at | Index capsule_id. File is copied into app-private encrypted storage; original URI is never relied on. |
| `future_prediction` | id, capsule_id FK, optimistic_enc, realistic_enc, unexpected_enc, model_id, prompt_version, created_at | Stores structured JSON per scenario. |
| `ai_letter` | id, capsule_id FK, tone, body_enc, model_id, created_at | "Saved separately", labelled AI fiction. |
| `reflection` | id, capsule_id FK, answers_enc (JSON of 4 Q&As), current_mood, ai_summary_enc?, created_at | |
| `draft` | capsule_id PK (UUID), snapshot_enc, updated_at | Autosave target, separate from sealed capsules so a crash never corrupts one. |
| `daily_thought` | id, text_enc, created_at, capsule_id? | Module (Phase 4+). |
| `schedule_state` | capsule_id PK, last_scheduled_at, mechanism, attempts | Observability for the scheduler (§6). |

Validation: title <= 120 chars, body <= 20k chars, delivery_at >= sealed_at + 1 min (Custom date min = tomorrow), status transitions enforced in one domain use case, not in UI. Room `@Transaction` for seal (capsule + schedule_state in one commit).
Free-tier cap (10 ACTIVE = SEALED and not yet opened) enforced in the SealCapsule use case; drafts and already-sealed/opened capsules are never blocked or hidden.

## 5. State machine
`DRAFT --seal--> SEALED --(time passes; derived "READY")--> user opens --> OPENED`
- Editing: DRAFT always; SEALED only if `allow_editing`; READY/OPENED never (letter is preserved as written). Reflections are separate rows, so the original is immutable.
- Early opening is not offered. Device-clock tampering can't be fully prevented offline (R5); mitigated by a server timestamp check once sync exists.

## 6. Reliable scheduled delivery
Principle: **the database is the source of truth, notifications are a convenience.** A missed alarm must never make a letter undeliverable.
1. **Derived readiness.** Capsule is "ready" when `now >= delivery_at` at read time. Home/Capsules screens recompute on every resume and on a minute tick via `Clock`. If every notification mechanism fails, the user still sees the unopened capsule next time they open the app.
2. **Scheduling layers** (`DeliveryScheduler`, idempotent, keyed by capsule id):
   - Primary: `AlarmManager.setExactAndAllowWhileIdle` when `canScheduleExactAlarms()` (uses `SCHEDULE_EXACT_ALARM`, user-grantable; we do NOT claim `USE_EXACT_ALARM`, which Play restricts to alarm/calendar apps). Otherwise `setAndAllowWhileIdle` (inexact, minutes of slack — acceptable because delivery is day-level, default 09:00 local).
   - Backup: WorkManager one-time work with `initialDelay` (survives process death/reboot natively).
   - Horizon rule: only the next ~30 days are armed. A **daily periodic reconcile worker** (+ app start) arms anything newly inside the horizon, so a 5-year capsule isn't riding one fragile alarm.
3. **Re-arm triggers:** `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIMEZONE_CHANGED`, `TIME_SET`, `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`, app launch, and after restore/import. Receiver does a cheap DB query and re-arms; heavy work goes to WorkManager.
4. **Catch-up:** reconcile finds sealed capsules with `delivery_at <= now AND notified_at IS NULL` and posts the (single, grouped) notification late. `notified_at` makes it exactly-once per capsule.
5. **Time zones:** at seal time store the instant (UTC) AND `delivery_zone_id` + `delivery_local_time`. Policy: preset durations (30d, 6m, 1y, 5y) are calendar-computed in the user's zone at the chosen local time (e.g. 1y after 2026-11-07 09:00 Asia/Kolkata); on `TIMEZONE_CHANGED` we recompute the instant so the letter arrives at 09:00 where the user is — configurable "keep absolute instant" is a later setting. DST gaps/overlaps resolved with `ZonedDateTime` (`ofLocal` earlier-offset rule); Feb 29 + 1y -> Feb 28.
6. **OEM battery killers (vivo/Xiaomi/Oppo):** alarms can be dropped on force-stop. Mitigations: layers 2+4, an in-app "Delivery reliability" check (notifications on? exact alarms? battery-unrestricted?) with deep links, and honest copy. Verified on the real vivo test device in Phase 2 (reboot, force-stop, Doze, tz change).
7. **Notification:** channel "Capsule delivery", `POST_NOTIFICATIONS` requested contextually (on first seal, not first launch); notification text is generic ("Your future self is waiting") — never letter content — and uses `VISIBILITY_PRIVATE`.
8. **Testability:** all time via injected `Clock`; `DeliveryCalculator` is pure and unit-tested at boundaries (midnight, DST, leap day, tz change, year 2038+). WorkManager `TestDriver` and instrumented tests with `adb shell date`/`cmd alarm` for device checks.

## 7. Privacy & security
- Local-first; `allowBackup=false` + `dataExtractionRules` excluding everything (Android auto-backup would copy ciphertext without the Keystore key -> unreadable; explicit export/backup replaces it).
- **Encryption at rest:** field-level AES-256-GCM for sensitive text via a random data key (DEK) wrapped by a non-biometric Android Keystore key (hardware-backed where available). Attachments: chunked AES-GCM streaming files in `filesDir/vault/` (no plaintext cache; playback via a streaming `DataSource`/temp decrypt in `cacheDir` wiped on close). The DEK is **not** bound to biometrics — a biometric re-enrolment must never destroy letters.
- **App lock:** optional BiometricPrompt (BIOMETRIC_STRONG | DEVICE_CREDENTIAL) gating UI; `FLAG_SECURE` on letter screens (setting); recents thumbnail hidden when locked.
- **Never lose letters:** autosave every few seconds + on stop to `draft`; sealing is one transaction; a "Recovery export" (encrypted .futureme file with user passphrase, Argon2/PBKDF2 key) is available from Profile before any risky operation; Room migrations tested; destructive migration disabled.
- **Cloud backup/sync (Phase 5+/server):** client-side encryption with a key derived from a user passphrase (server never sees plaintext); explicit consent screen; per-feature toggle.
- **AI consent:** every AI call shows exactly what will be sent (checkbox per field: body / goals / mood...) and requires an explicit tap; default OFF; consent is per request, not global. Server minimises/does not log content. AI output never written over the user's letter.
- Deletion: per capsule, "delete all data" (DB + vault + keys), confirmation with the capsule not recoverable.
- Permissions: Photo Picker / `ACTION_OPEN_DOCUMENT` (no storage permissions), `RECORD_AUDIO` only when recording, location is a typed description (no location permission), `POST_NOTIFICATIONS`, `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`.

## 8. AI architecture (Phase 3)
```
domain.ai.AiProvider            interface: predictFutures(PredictionInput): AiResult<FuturePredictionDto>
                                           writeFutureLetter(LetterInput, Tone): AiResult<LetterDto>
                                           summarizeChange(CompareInput): AiResult<ReflectionSummaryDto>
data.ai.RemoteAiProvider        talks to OUR proxy (Bearer = per-install token / Play Integrity), never to an LLM vendor directly
data.ai.LocalAiProvider         stub for future on-device model
data.ai.PromptTemplates         versioned templates (prompt_version stored with results)
data.ai.RateLimiter             client-side (DataStore) + server-side authoritative
```
- Structured JSON: response schema validated with kotlinx.serialization (strict, bounded lengths); one auto-repair retry; on failure -> friendly error, no partial save.
- Safety: fixed disclaimer ("speculative, for reflection and entertainment — not a forecast") rendered by the app from constants, not by the model; letters labelled "AI-generated fiction". Prompts instruct against guarantees, medical/financial/legal advice, and judging unmet goals. If input suggests self-harm, the app shows supportive resources instead of generating cheerful fiction (server-side classifier + client keyword guard).
- Premium gating is in the use case; free users see a preview of the feature, not a broken screen.

## 9. UI / design
Dark navy base (#0B1026-ish), purple->soft-blue gradient accents used sparingly, warm-white (#F4EFE6) type, glass cards (translucent surface + 1dp light border + blur on API 31+, solid fallback below), serif display font for letters (bundled OFL font, e.g. Fraunces/Lora) + sans UI font. Motion: capsule seal (lid closes + glow), countdown ring, opening animation (Canvas/AGSL on 33+, fallback crossfade); all respecting "reduce motion". Accessibility: TalkBack labels, 48dp targets, contrast >= 4.5:1, font scaling to 200%.
Navigation: bottom bar Home / Write / Capsules / Reflections / Profile; Write is a full-screen flow (Editor -> Time selection -> Seal ceremony); Opening is a modal destination launched from notification deep link.

## 10. Monetization
`Entitlements` interface (domain) with a Play Billing implementation in Phase 5 and a local "all unlocked" debug implementation until then. Free: 10 active capsules, editor, standard delivery, basic reflections. Premium: unlimited, AI, voice/video, PDF, advanced timeline, encrypted sync. **Invariant (tested):** downgrade/expiry never hides, locks, or deletes existing letters/attachments; it only blocks creating new premium-only items.

## 11. Technical risks
| # | Risk | Severity | Mitigation |
|---|---|---|---|
| R1 | No backend/LLM proxy exists; AI and sync can't ship without one (and keys must not be in the APK) | High | Decide provider + proxy hosting before Phase 3; Phases 1-2 independent of it. |
| R2 | Notifications dropped by OEM battery management / Doze / permission denied | High | §6 layered scheduling, DB-derived readiness, reliability checker, real-device tests. |
| R3 | Data loss: Keystore key lost (factory reset, restore to new phone, key invalidation) makes ciphertext unreadable | High | Non-biometric key, no auto-backup, user-passphrase recovery export, clear messaging. |
| R4 | Time zone / DST / clock-change bugs | Med | Injected Clock, pure calculator, boundary tests. |
| R5 | User can change device clock to open early | Low-Med | Accept offline; server time check for synced capsules later. |
| R6 | Rich-text editing in Compose is immature | Med | v1 = lightweight Markdown subset (bold, italic, lists, headings) with a custom visual transformation; avoid WebView editors. |
| R7 | Video/audio capsules bloat storage; encrypted playback complexity | Med | Size caps (video ≤ 60 s / quality capped), storage meter, premium-only, Phase 4 spike first. |
| R8 | Sensitive/emotional content + AI (self-harm, hallucinated "prophecy") | High | Safety design §8, fixed disclaimers, no outcome certainty language, review of prompts. |
| R9 | Play policy: exact alarms, UGC (anonymous inspiration), data safety form, AI disclosure | Med | Use inexact fallback, defer UGC, accurate data-safety declarations. |
| R10 | App name "Future Me" trademark/availability | Med | Working name; clearance before store listing (same stance as DocuSmart). |
| R11 | Scope (dozens of features) | Med | Phase gating; additional features are independent modules behind flags. |
| R12 | Shared GPU server disk 97% full | Low | Reuse toolchain; keep build outputs trimmed. |

## 12. Testing strategy
JVM unit tests (domain, DeliveryCalculator, state machine, crypto round-trip, JSON parsing) + Room in-memory/migration tests + Compose UI tests (Robolectric where reliable; device for text-field/dialog flows, per prior lessons) + real-device scheduling tests (reboot, force-stop, Doze, tz change) on the vivo phone only when awake/unlocked. Lint + R8 release build verified on device before each phase sign-off, as in DocuSmart.
