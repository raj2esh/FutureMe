# Future Me
*A message from your past. A surprise from your future.*

Android app (Kotlin, Jetpack Compose, Material 3, Room, WorkManager, Android Keystore). Package `app.futureme`, minSdk 26.
Write letters to your future self, seal them until a fixed moment, get told when they arrive, open them, reflect, compare past and present.
Local-first and encrypted. **No INTERNET permission. AI is architecture-only and honestly shows "AI features are not connected yet."**

Status: see `docs/TEST_REPORT.md` for exactly what is implemented / unit tested / compiled / device verified / release verified.

## Build (himtenduh)
```
source ~/RJ/FutureMe/env.sh   # JDK 21 + SDK from the DocuSmart toolchain
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
./gradlew :app:assembleRelease :app:bundleRelease      # unsigned unless keystore.properties exists
```
Local dev: edit in `/home/raj/FutureMe`, `./sync.sh` to mirror, `./gw.sh <tasks>` to build remotely, `./count.sh` for unit-test totals.

## Docs
FUTURE_ME_PLAN.md (plan/checklist) · ARCHITECTURE.md · docs/SECURITY.md · docs/DATABASE.md · docs/AI_INTEGRATION.md · docs/TEST_REPORT.md · docs/RELEASE_GUIDE.md
