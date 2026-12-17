# Richy Rich — App

> **Your money. Every entry. Accounted for.**

This is the **development repository** for the Richy Rich Android application —
the implementation. The project's permanent memory, blueprint and decision
register live in the separate planning repository:
**[richy-rich-ledger](https://github.com/hello-aditya-dev/richy-rich-ledger)**.
Nothing in this repository re-decides what the blueprint already decided.

## Status

Track 0 — the validation spike — is in progress (backlog task
`docs/context/IMPLEMENTATION_BACKLOG.md` in the planning repo).

## Architecture (fixed by the blueprint — do not invent here)

- **Stack:** Kotlin + Jetpack Compose (Material 3 as foundation only),
  SQLDelight, Hilt (app level only), Coroutines + Flow, Navigation-Compose,
  BiometricPrompt, Android Keystore + AES-256-GCM + standard Argon2id.
  minSdk 26. JDK 21 toolchain.
- **Module layout** (per `APPLICATION_STRUCTURE.md`):

```text
app                     → navigation shell, DI wiring, build variants
core:designsystem       → tokens + components
core:domain             → PURE KOTLIN: accounting engine, lifecycle, rules
core:database           → SQLDelight schema/queries + repositories impl
core:backup             → encrypted backup/restore + integrity
core:common             → time, money formatting, locale helpers
feature:ledger          → ledger screens, filters, running balances UI
feature:entry           → entry sheet, keypad, splits, suggestions
feature:accounts        → accounts hub/detail, opening balances
feature:insights        → analytics, budgets, goals (Pro surfaces)
feature:settings        → settings, backup UI, integrity check UI
feature:search          → global search
```

`core:domain` has **zero Android dependencies** and compiles/tests on the JVM
alone. The E1–E33 worked examples + P01–P12 property tests from the planning
repository's verification harness are this module's acceptance suite and must
stay green on every commit.

- **Accounting model (non-negotiable):** append-only double-entry journal;
  balances = sum of ALL postings (no status filters); void = linked mirror
  entry; refunds = partial reversals with cumulative caps; FX at
  weighted-average cost with explicit realised gains/losses; net worth at
  book value; rounding residuals to `FX:Rounding`.
- **No INTERNET permission** (Option A). The app is offline-first; Pro
  entitlements are Ed25519-signed licence keys verified locally.
- **Application ID:** `io.github.helloadityadev.richyrich` (permanent).

## Build

Requires JDK 21 and the Android SDK (platform 36, build-tools 36.0.0).

```sh
./gradlew build          # everything: compile + unit tests + lint
./gradlew :core:domain:test   # the accounting acceptance suite
```

## Rules (from the planning repository — binding here)

1. Commits: conventional commits, small reviewable diffs, authored as
   `hello-aditya-dev` (D-003) — agents never commit with their own identity.
2. ktlint + detekt run in CI and fail the build on violations.
3. The E1–E33 suite must stay green; a failing accounting test stops all
   feature work.
4. No secrets, no signing keys, no tokens in this repository, ever.
5. Never request banking credentials; never scrape banks; the ledger and
   export are free forever.
6. At every milestone, the planning repository's state files
   (`PROJECT_STATE.md`, `HANDOFF.md`, `SESSION_LOG.md`) are updated — the
   repository, not any chat, is the project memory.

## License

**All rights reserved.** No open-source licence is granted. See
`LICENSE_DECISION.md` in the planning repository — the licence choice is a
pending owner decision (D-004).
