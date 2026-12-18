# ADR-0003 — At-rest database encryption: SQLCipher-style page encryption vs Keystore-wrapped database file

**Status:** Proposed (S-006, Track 2.3). The decision criterion in
SECURITY_ARCHITECTURE.md § 3 is *the low-end device benchmark*; the
on-device numbers are the owner's to measure with the committed harness
(§ "Methodology" below). What this ADR fixes now: the candidate set,
the measured sandbox JVM baselines, the dependency posture of each
candidate, and the provisional selection with its fallback rule.

**Context.** The journal database (`richy-rich.db`) must be encrypted
at rest with AES-256-GCM under a Keystore-held key
(SECURITY_ARCHITECTURE.md § 2/§ 3). SQLDelight 2.4.1 + the AndroidX
SupportSQLiteOpenHelper driver are already in place (Track 2.1).
Threat rows: "device thief pulls data via ADB/root" and "physical
tamper with the database file".

**Candidates.**

1. **A — Full-file page encryption, SQLCipher-style.** The whole SQLite
   file encrypted page-by-page. On this stack that means the
   `sqlcipher-android` artifact family (SQLDelight's `android-driver`
   + a SupportFactory pass-through key). Costs: a vendored native
   library (~3–4 MB per ABI, APK budget P-12 = ≤ 25 MB total), a
   third-party fork maintained outside AOSP, and every page fetch pays
   the cipher cost — the 10k-row scroll (P-06) rides the same path.
2. **B — Keystore-wrapped whole-file encryption at the file layer.**
   The database file is an ordinary SQLite file inside an encrypted
   container: at open, the app unwraps (Keystore) a 256-bit file key,
   decrypts the container to the private cache dir, opens SQLite on the
   plain file, and re-encrypts atomically on close/checkpoint. The
   cipher work is O(file) at open/close only — steady-state queries
   are native SQLite speed. Costs: a plaintext window in the app's
   private cache directory while open (mode 0700, noexec), and
   open/close latency proportional to database size.

**Sandbox measurements (JVM x86-64, single worker, this repo,
2026-12-18).** Committed harness:
`core/database/src/test/.../spike/EncryptionSpikeTest.kt` (runs the REAL
JournalRepository against a REAL file-backed SQLite journal, the REAL
AES-256-GCM Cipher and Bouncy Castle's Argon2id). Measured:

| Measurement | Value |
| --- | --- |
| Seeded journal | 10,000 entries → 4.79 MB SQLite file |
| Whole-file AES-256-GCM seal | **133 ms** |
| Whole-file AES-256-GCM open | **66 ms** (round-trip integrity verified) |
| Argon2id m=64 MiB, t=3, p=1 | **411 ms** (architecture's initial calibration) |
| Argon2id m=32 MiB, t=2, p=1 | **97 ms** (proposed recalibration) |
| countTxns on the plain DB | 3 ms for 10,000 rows (steady-state cost Candidate B preserves) |

Interpretation: the architecture's initial calibration (m=64, t=3) is
already *within* the ≤ 500 ms budget on this desktop-class JVM, but a
low-end reference device is typically 3–6× slower and would blow the
budget. The provisional production calibration is therefore
**m=32 MiB, t=2, p=1** (≈ 100 ms here → plausibly 300–600 ms on
low-end), recorded per-backup in the header so old backups stay
readable if the parameters strengthen later. The binding on-device
numbers remain the owner's to measure (methodology below).

**Provisional decision — Candidate B (Keystore-wrapped file),**
because:
- it keeps the APK native-free (no SQLCipher .so per ABI), preserving
  the Option-A minimal-dependency posture and the ≤ 25 MB budget;
- steady-state query/scroll performance is untouched by the cipher
  (P-06 risk concentrates into one measurable open/close cost);
- the plaintext-window risk of B is bounded: file lives only in
  `getCacheDir()`-scoped storage (0700) which requires root or ADB
  backup *enabled by the user* — the same attacker strength needed to
  defeat SQLCipher's in-memory key anyway;
- it uses only approved primitives (Keystore-held key + platform
  AES-256-GCM).

**Fallback rule.** If the on-device measurement of the open/close
latency at a 10k-entry book exceeds the interaction budget (cold-open
budget from ADR-0001), or if the owner's reference test shows the
plaintext window unacceptable, switch to Candidate A and re-verify
P-06 (60 fps/10k rows) — the schema, repository and query surface do
not change (the driver is swapped inside `DatabaseModule`).

**Methodology for the owner's on-device numbers (the missing evidence
this ADR honestly needs before "accepted"):**
1. The committed harness `EncryptionSpikeTest` is pure JVM code but
   exercises the same primitives production uses; to run it on-device
   it is also exposed as an instrumented measurement step — build the
   app and run on the reference device, then record here:
   `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.helloadityadev.richyrich.core.database.spike.EncryptionSpikeInstrumented`
   (device-side variant to be added when the app module wires it).
2. Record the five numbers in this file's "On-device measurements"
   table (AES-GCM seal/open at a 10k-entry book, Argon2id at both
   calibrations, cold-open total) and flip the status to
   Accepted/Rejected per the fallback rule. Until then the on-device
   table stays OPEN and the decision stays **Proposed**.

**On-device measurements (reference low-end device): OPEN — owner
action.** No numbers are claimed without hardware.

**Consequences.** `core:backup` (Track 2.4) will need the same
AES-256-GCM + Argon2id file machinery for the RICHY-BACKUP container —
B's engine is shared, not duplicated. The Argon2id implementation is
Bouncy Castle (`bcprov-jdk18on`), a maintained, audited pure-Java
provider; version pinned in the catalog.
