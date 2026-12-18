# ADR-0002 — App lock: PIN verification without stored PIN material

**Status:** Accepted (S-006, Track 2.2). Owner review invited — the
SECURITY_ARCHITECTURE.md § 4 fixes the REQUIREMENTS (PIN/pattern,
BiometricPrompt, FLAG_SECURE, configurable auto-lock); this ADR records
the implementation-level design chosen for PIN verification, which the
specification leaves open.

**Context.** Track 2.2 needs first-run PIN setup, PIN unlock, and a
lockout policy, with the hard constraint "no secrets or PINs stored in
plaintext" (continuation directive §5) and the architecture's rule that
the lock is a *privacy boundary* while the data underneath is encrypted
regardless.

**Decision.** The PIN is never stored, hashed alone, or derived from.
At setup we generate a random 32-byte seed and:

1. seal it AES-256-GCM under the Android Keystore key `rr-lock-pin`
   (StrongBox requested on Android 9+; fresh 96-bit CSPRNG nonce per
   seal — the architecture § 3 nonce discipline), and
2. store `HMAC-SHA-256(seed, "richy-rich.pin.v1" || PIN)` next to it.

Verification unwraps the seed via the Keystore, recomputes the HMAC and
compares in constant time. Removing the lock deletes the Keystore key and
the record together.

**Why.** A stolen preferences file carries ZERO PIN entropy: the seed is
random, so there is no offline brute-force accelerator. The Keystore key
is non-exportable, so an attacker without the running device cannot
unwrap the seed at all. No custom cryptography is used — Keystore,
platform AES-256-GCM, HMAC-SHA-256 (Conscrypt) are all in the
architecture's approved primitive set.

**Alternatives rejected.**
- *Storing a hash of the PIN* (e.g. bcrypt/argon2 of the PIN): makes the
  PIN offline-brute-forceable from the file, and the PIN space (10^4..10^12
  digits) is far too small for a raw password-style hash without a heavy
  KDF on every unlock (heat + latency on the ≤ 200 ms budget).
- *Keystore `setUserVerificationRequired` biometric-bound key only*: no
  PIN fallback — the spec requires PIN/pattern + biometric.
- *Pattern lock storage*: same design applies; pattern is a Track 2.5
  settings-surface option, not a separate crypto path.

**Lockout policy** (recorded here because the spec says "secure handling
of failed attempts" without numbers): 5 wrong attempts → 30 s cooldown;
8 → 60 s; 11 → 120 s; 14+ → 5 min (cap). The deadline is persisted in the
lock state, so restarting the process does NOT clear it. During lockout
even the correct PIN is rejected until the window expires.

**Consequences.** Unlock latency is one Keystore unwrap + one HMAC
(sub-millisecond envelope). FLAG_SECURE follows the lock's enabled
state; cold start always begins locked when a PIN is set; `onStop`
(not `onPause`) triggers relocking so overlays (dialogs, shade) never
falsely lock. Tests: 13 JVM tests (state machine, ladder, relock,
process-death deadline, gate guard) + 7 instrumented tests against the
REAL Keystore (round-trip, wrong-PIN storm, replace, clear, no-plaintext
dump scan, tampered-record fails closed, on-device unlock flow).
