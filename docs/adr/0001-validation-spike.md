# ADR-0001 — Track 0 validation spike: results and status

Date: 2026-12-17 · Status: accepted (with device measurements explicitly pending)

## Context

Backlog Track 0 is the three-day validation spike that gates the whole
implementation (`IMPLEMENTATION_BACKLOG.md`, tasks 0.1–0.4). Its purpose is
to prove the stack (Kotlin + Jetpack Compose, per TECHNOLOGY_DECISIONS.md
§ 5) can deliver the product's headline surfaces within the performance
budgets, before any feature work starts. This ADR records what was built,
what was measured, and what remains pending hardware — per the repository's
honesty rules, nothing unmeasured is claimed as passed.

## Task 0.1 — development repository with CI ✅ DONE

- Separate repository `richy-rich-app` (the planning repo `richy-rich-ledger`
  stays the permanent project memory and holds no application code).
- CI from the first commit: build + unit tests; ktlint 1.8.0 and detekt
  1.23.8 (both SHA-256-pinned); the Option A no-network permission audit.
- Conventional commits, owner authorship (D-003), version-catalog-pinned
  dependencies.

## Task 0.3 — E1–E33 + P01–P12 ported to core:domain ✅ DONE

- The Python verification harness is reproduced **byte-for-byte**:
  `:core:domain:test` prints the identical 46-check output
  (`RESULT: 46 passed, 0 failed (34+12 examples+properties)` /
  `ALL CHECKS PASSED`), asserted against the golden file generated from
  the Python harness itself.
- The property tests run on a bit-exact MT19937 port of CPython's
  `random.Random` (verified against a Python 3.12-generated fixture), so
  they exercise the exact journals the Python harness exercised.
- 48 JUnit tests, 0 failures. This is the acceptance baseline for Gate 1
  and must stay green on every commit.

## Task 0.2 — Compose ledger prototype scrolling 10k rows ◐ PROTOTYPE BUILT

What exists: `app/LedgerPrototypeScreen` — a LazyColumn of 10,000
deterministically generated ledger rows with the performance-relevant
architecture baked in from the start:

- immutable row model, precomputed running balances (zero arithmetic
  during composition or scroll);
- `items(key = row.id, contentType = "ledger-row")` for identity-stable
  recycling;
- the dataset is generated once (seeded LCG — identical on every device)
  and remembered, so scrolling never invalidates it;
- Material 3 defaults, light + dark following the system; the real design
  system is Track 2 work by design.

**Pending (hardware):** the verification criterion — 60 fps with zero jank
frames > 32 ms on the low-end reference device (P-06) — cannot be measured
in a build sandbox. Measurement method when hardware is available:
`adb shell dumpsys gfxinfo io.github.helloadityadev.richyrich framestats`
after a scripted fling-to-bottom over the 10k list, cross-checked with a
Macrobenchmark `FrameTimingMetric` case (TESTING_STRATEGY.md matrix).
Until then this task is architecturally done and measurement-open.

## Task 0.4 — APK size + cold start ◐ SIZE MEASURED, COLD START PENDING

Measured in the sandbox (R8 full mode + precise resource shrinking,
unsigned release — signing is CI-only per RELEASE_ENGINEERING.md):

| Artifact | Size | Budget (P-12) |
| --- | --- | --- |
| `app-release-unsigned.apk` | **0.94 MB** (965,756 bytes) | ≤ 25 MB — PASS |
| `app-debug.apk` (unshrunk, debuggable) | 12.92 MB | — |

The release size leaves two orders of magnitude of headroom for the real
feature set (database, design system, feature modules). Size will be
re-measured per release from CI artifacts.

**Pending (hardware):** cold start ≤ 2 s (P-01) on the reference device.
Method: `adb shell am start-activity -W` on a fresh install (both cold and
warm paths), recorded with the device matrix from
PERFORMANCE_REQUIREMENTS.md.

## Toolchain decisions recorded during the spike

1. **AGP 9 built-in Kotlin.** AGP 9 no longer applies
   `org.jetbrains.kotlin.android`; Kotlin support is built in and adopts
   the KGP version pinned at the root (`kotlin.jvm` 2.5.0 apply false),
   so the whole repository compiles with one Kotlin version.
2. **compileSdk 37.2** (platform `android-37.2`): Compose BOM 2026.12.00
   artifacts require ≥ 37.1. minSdk stays 26 per the blueprint;
   targetSdk 37.
3. **Compose BOM 2026.12.00** with Material 3 as foundation only.
4. **Lint-vital deferred**: `checkReleaseBuilds = false` — the AndroidX
   lint-vital pass doubles peak memory during release builds and belongs
   to the CI/Track 4 hardening pass; ktlint + detekt already gate every
   push.
5. **Sandbox memory calibration**: Gradle daemon `-Xmx1536m` +
   Kotlin daemon `-Xmx1024m` keeps the 2-CPU/4 GB build environment
   inside its memory ceiling (R8 crashed at higher heaps).
6. **ktlint composable naming**: `@Composable` functions are PascalCase
   by framework convention — `ktlint_function_naming_ignore_when_annotated_with=Composable`
   in `.editorconfig` and the equivalent detekt `ignoreAnnotated` entry.

## Gate 0 assessment

0.1 ✅ · 0.3 ✅ · 0.2 ◐ (prototype built; frame-budget measurement needs a
device) · 0.4 ◐ (size PASS at 0.94 MB vs 25 MB; cold-start needs a device).

The stack is validated as buildable, testable and comfortably within the
size budget; the frame-rate and cold-start gates remain open until they
run on the reference hardware. Per the backlog ("any failure → stack
decision revisited"), nothing measured has failed, so Track 1 proceeds;
the two open measurements carry into the first hardware session.

## ADR-0001 addendum — CI repair: SQLDelight migration-verification baseline (S-004)

**Root cause.** SQLDelight 2.4.1's `verifyMigrations` requires a schema
snapshot file (`<version>.db`) inside the sqldelight source folder — the
verify task compares the current `.sq` catalog against that snapshot with
the `.sqm` chain replayed on top. The plugin registers **no task to
generate that snapshot**, and the v0.2 schema landed without one, so
`:core:database:verifyMainRichyRichDatabaseMigration` failed in CI run
`50149923673` ("Verifying a migration requires a database file to be
present"). `build` locally had never been run after the schema commit,
which is why this surfaced in CI first.

**Repair (no verification disabled, no failure masked).**
- Added `:core:database:generateSchemaSnapshot` — a JavaExec task that
  writes the snapshot from SQLDelight's own generated `RichyRichDatabase`
  `Schema` object (test-source tool
  `GenerateSchemaSnapshot.kt`), so the baseline is by construction exactly
  what SQLDelight derives from the `.sq` sources.
- Generated and committed `core/database/src/main/sqldelight/1.db`
  (v0.2 = schema version 1; `*.db` marked binary in `.gitattributes`).
- Added `MigrationBaselineTest`: the committed snapshot's full
  `sqlite_master` catalog must equal a freshly generated schema (the same
  comparison the Gradle verify task makes), plus the version pin (1).
- Fresh-database creation is already covered by `DatabaseSchemaTest`
  (11 tests on a real in-memory SQLite).

**Local verification before pushing:** `./gradlew build` green (107
tasks, includes `verifyMainRichyRichDatabaseMigration`), 74 tests /
0 failures across modules, ktlint + detekt clean, merged-manifest audit
clean (no network permissions).

**Future schema changes:** add `2.sqm` (and so on), re-run
`:core:database:generateSchemaSnapshot`, commit the new `2.db` with the
migration — the verify task then proves the chain reproduces the current
schema (gap-checked, catalog-diffed).

**CI confirmation (S-004):** the repair landed green —
`https://github.com/hello-aditya-dev/richy-rich-app/actions/runs/50157413378`
(all three jobs: build+tests, ktlint+detekt, Option A audit). Subsequent
commits `2779b12` (validation gap-closers) and `40ecdaf` (backlog 1.7+1.8,
Gate 1) follow on the same pipeline.
