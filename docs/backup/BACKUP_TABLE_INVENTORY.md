# Backup/Restore Table Inventory and Mapping (S-014, Workstream A1)

> Source-to-backup/restore mapping for every data-bearing table in the
> SQLDelight schema, verified against the actual code (not old specs).
> This is the release-gate inventory required by the S-014 directive § 6.

## Container summary (RICHY-BACKUP v1)

| Layer | File / class | Role |
| --- | --- | --- |
| Container | `core/backup/.../RichyBackup.kt` | magic `RICHYBAK1`, plaintext JSON header (format_version=1, app_version, schema_version, KDF params, key_check, payload SHA-256, counts, base_currency), AES-256-GCM sealed payload, trailer (magic + SHA-256) |
| Payload | `core/backup/.../BackupPayloadCodec.kt` | JSON DTO: `baseCurrency`, `accounts[]`, `txns[]` (each with `postings[]`) |
| App service | `app/.../BackupService.kt` | snapshotJson() (export), createBackup, readHeader, verifyAndDecrypt, applyRestore → `rebuildFromJournal` |
| Restore | `core/database/.../JournalRepository.rebuildFromJournal` | ONE transaction: wipe → seed currencies → insert txns → accounts → postings + events → base-currency setting → FTS rebuild |

## Table inventory (schema v0.2, 14 files)

| Table / object | Data-bearing? | Serialized into backup? | Restored? | Restore order & FK deps | Rebuilt or preserved | S-014 status |
| --- | --- | --- | --- | --- | --- | --- |
| `account` | Yes — chart of accounts incl. categories (D-012) | **Partial**: only `name`, `type`, `currency_code` | Partial — name/type/currency only | After `currency`; before `posting` | Rebuilt (fresh rows) | **GAP → fixed in v1.1**: `subtype` (merge marker `merged_into:<id>`), `parent_id` (hierarchy), `archived_at`, `sort_order`, `icon`, `color` are dropped on export; hierarchy/merge/archive/sort are lost through a round trip |
| `txn` | Yes — transaction headers | Yes — guid/date/type/idempotency_key/status/note/void_reason + link GUIDs | **Partial**: `reverses`/`refunds`/`supersedes` GUIDs are in the payload but `rebuildFromJournal` inserts them as **null**; `payee_id` forced null | First (before postings) | Rebuilt | **GAP → fixed in v1.1**: link columns restored; payee link restored via new `payees` map |
| `posting` | Yes — journal lines | Yes — account name + side + amounts + currency | Yes | After `account` + `txn` | Rebuilt | OK (amounts/sides/order exact) |
| `txn_events` | Yes — audit trail | No (regenerated: one `posted` event per txn on restore) | Regenerated | After `txn` | Rebuilt (regenerated, not copied) | Intentional: original `occurred_at`/`payload_json` and non-`posted` events (voided/reversed/confirmed) are not carried; documented limitation |
| `settings` | Yes — base currency, theme, locale, onboarding cursor, `recurring.v1.*` rules, last-backup timestamps | **Partial**: only `book.base_currency` (derived from `Journal.baseCurrency`) | Partial | Last | Rebuilt | **GAP → fixed in v1.1**: book-scoped settings (`book.*`, `recurring.v1.*`) now carried; device-scoped app settings (`app.*`, `onboarding.step`) intentionally excluded (see rationale) |
| `tag` | Yes — tag vocabulary | **No** | Wiped, never restored | — | Wiped only | **GAP → fixed in v1.1** |
| `txn_tag` | Yes — tag assignments | **No** | Wiped, never restored | — | Wiped only | **GAP → fixed in v1.1** |
| `payee` | Yes — payee directory (minimum capture) | **No** | Wiped, never restored | — | Wiped only | **GAP → fixed in v1.1** |
| `search_index` (FTS5) | Derived | No (derived) | Rebuilt from restored DB state via `rebuildSearchIndex()` inside the restore transaction | After all data tables | Rebuilt | OK — derived data, never trusted from a backup |
| `currency` | Yes — currency registry (seeded) | Implicitly (accounts carry currency; rows re-seeded via `Currencies.forCode`) | Re-seeded | First (before accounts) | Rebuilt (re-seeded) | OK |
| `recurring_rule` | Defined in schema; **unused by app code** (rules live in `settings` as `recurring.v1.*`) | n/a | n/a | — | n/a | Not serialized — the shipped recurring feature stores rules in `settings`, which v1.1 carries |
| `recurring_instance` | Defined in schema; unused by app code | n/a | n/a | — | n/a | Same as above |
| `budget` | Defined in schema; unused by app code | n/a | n/a | — | n/a | No data to carry |
| `exchange_rate` | Defined in schema; unused by app code | n/a | n/a | — | n/a | No data to carry |
| `v_posted_posting` (view), posting IMMUTABILITY triggers | Schema objects | No (DDL) | Recreated by schema creation | — | — | OK |

## Restore order (v1.1, one transaction)

0. **`validateRestoreMetadata()` (S-015 P1-E)** — fail-closed pre-commit
   validation: duplicate names, missing/self/cyclic parents, unresolvable
   merge targets, tag/payee/link references outside the payload,
   non-allowlisted settings keys, and control characters in names all
   REJECT before the wipe. See ADR-0005.
1. `wipeAllTables()` (posting guards off → wipe → guards on; txn_events, txn, txn_tag, tag, payee, account, currency, settings)
2. Currencies (accounts reference them)
3. Accounts — with `parent_id`, `subtype` (merge markers), `archived_at`, `sort_order`, `icon`, `color`; parents inserted before children
4. Txns — with link ids (reverses/refunds/supersedes resolved from GUIDs; forward references resolved by two-pass: insert all headers, then UPDATE link columns) and `payee_id`
5. Payees (before txn payee links) — ids remapped by name
6. Tags + txn_tag joins — ids remapped by name
7. Postings + regenerated `posted` events
8. Settings (book-scoped; base currency plus carried keys)
9. FTS5 rebuild (`rebuildSearchIndex()` — derived data rebuilt from final DB state, so merge-fold category text and tag names land correctly)

## Intentionally excluded data (explicit rationale)

| Excluded | Rationale |
| --- | --- |
| `app.theme`, `app.haptics`, `app.lock_timeout_minutes`, `onboarding.step` settings | Device/install-scoped preferences, not book data: a restore replaces the BOOK, not the device's theme or where the user is in onboarding. Backups are also used to move a book between installs. |
| `txn_events` history rows | Regenerated as one `posted` event per transaction on restore. Original event timestamps/actors/payloads are device history, not book content. Documented limitation: the audit trail of *when* events happened does not travel. |
| `search_index` | Derived data by design (S-010/S-011); rebuilt inside the restore transaction. A serialized index could not be trusted (contentless FTS5 stores no content to verify against). |
| Unused schema tables (`budget`, `exchange_rate`, `recurring_rule`, `recurring_instance`) | No application code writes them; carrying empty tables adds no data. The shipped recurring feature stores rules in `settings` (`recurring.v1.*`), which v1.1 carries. |
| `payload_json` (idempotency payload on txn) | Regenerated as needed on first post; restore inserts with null payload (same as v1 behavior for the header field) |

## Compatibility

- Container `format_version` stays **1** (header/layout unchanged).
- Payload JSON gains **optional** fields with defaults (`accounts[].subtype/archived/parentId/sortOrder`, `txns[].payee/tags`, `payees[]`, `tags[]`, `txnTags[]`, `settings[]`). `ignoreUnknownKeys = true` + nullable/defaulted DTO fields mean v1.1 reads v1.0 payloads (absent fields → defaults: no merge markers, no tags, no payees) and v1.0 readers that ignore unknown keys... v1.0's codec also sets `ignoreUnknownKeys = true`, so a v1.0 app restoring a v1.1 backup keeps working but ignores the new metadata (graceful degradation, documented).
- Schema version stays 1 (no `.sqm` migration needed; the new payload fields ride existing columns).
- A v1.0 fixture exists in-repo (every v1-created backup); the round-trip suite asserts v1-shape JSON (no new fields present) restores correctly.
