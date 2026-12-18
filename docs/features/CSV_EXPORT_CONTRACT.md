# CSV Export Contract — Schema v2 (S-014)

> The stable, documented contract for Richy Rich's CSV export. Free
> forever (REPORTS_AND_EXPORTS.md — a user's own records are never
> hostage). This document is normative: the exporter (`app/book/CsvExport.kt`)
> and its tests (`CsvExportTest`) must stay in sync with it. Changing
> anything here requires a schema-version bump and migration notes.

## 1. File-level rules

| Property | Value |
| --- | --- |
| Encoding | UTF-8, **no BOM** (byte-identical plain text; consumers that need a BOM add it themselves) |
| Line endings | CRLF (`\r\n`) — RFC 4180 § 2.1 |
| Field separator | `,` (U+002C) |
| Quoting | RFC 4180: a field containing a comma, double quote, CR or LF is wrapped in `"`; embedded `"` doubled (`""`) |
| Null / absent | empty string (never the text `null`, never `NaN`) |
| Header | always present, exact order below — a schema consumer may reject files whose header differs |
| Row order | ledger order: `date_local`, txn id, posting sort order, posting id (the same order the ledger UI shows) |
| Amounts | **integer minor units only** (signed by `side`, never by a `-` in `amount_minor`, which is always > 0); no floating point, no locale formatting, no thousands separators |
| Locale independence | by construction — no locale-formatted text anywhere in the file |

## 2. Schema v2 columns (posting grain)

One row per **posting** (journal line). A split entry contributes one row
per line; a transfer contributes two (out + in). Posting grain is the
only grain that preserves the accounting truth without aggregation, and
`txn_guid` re-groups the rows into entries.

| # | Column | Type | Semantics |
| --- | --- | --- | --- |
| 1 | `date` | ISO date | the entry's local date (`YYYY-MM-DD`) |
| 2 | `txn_guid` | string | stable transaction identity — links a split's rows together and to the app's transaction detail |
| 3 | `txn_type` | enum | `income` \| `expense` \| `transfer` \| `adjustment` \| `refund` \| `reversal` |
| 4 | `status` | enum | `posted` (only posted entries have postings — INV-3) |
| 5 | `account` | string | the posting's account name (a money place OR a category — D-012) |
| 6 | `account_type` | enum | `asset` \| `liability` \| `income` \| `expense` \| `equity` |
| 7 | `side` | enum | `debit` \| `credit` |
| 8 | `amount_minor` | integer > 0 | the amount in `currency` minor units; the sign is carried by `side` (debit increases asset/expense) |
| 9 | `currency` | ISO-4217 | the posting's native currency |
| 10 | `amount_base_minor` | integer > 0 | the same amount in the book's base currency minor units (FX at post time) |
| 11 | `category` | string, empty ok | the txn's income/expense category name (txn-grain value on a posting-grain column: the category IS one of the entry's accounts, D-012). Empty for plain transfers. **Merged/folded categories keep their historical name** (ADR-0004: the journal is never rewritten) — a fold is visible in aggregates, not by mutating history |
| 12 | `payee` | string, empty ok | the txn's payee (normalised form), or empty |
| 13 | `tags` | string, empty ok | the txn's tag names joined by `"; "` (semicolon+space), alphabetical. A tag name cannot contain the separator (tags are single-line by the entry input rule); commas/quotes inside a tag are RFC-4180-escaped with the whole field |
| 14 | `note` | string, empty ok | the txn's note, or empty |
| 15 | `reverses` | string, empty ok | the GUID of the entry this reversal voids (E9/E10 linkage); empty on non-reversals |
| 16 | `running_balance_minor` | integer | the posting's account signed running position after this line, in base-currency minor units (debit +, credit −), in ledger order — matches the ledger UI's running balance |

### Why posting grain (and its limits)

Transactions have 1..n postings; a single row per transaction cannot
represent a split (which accounts? which amounts?) without inventing an
aggregation that would hide the split's structure, and currency mixing
(native vs base) makes any single-amount form ambiguous. Posting grain
keeps every number exact; `txn_guid` + `category`/`payee`/`tags`/`note`
(the txn-grain columns repeated on each of the entry's rows) let any
consumer rebuild entry-grain views losslessly.

**Known limitation (documented, not hidden):** a *reversal* posts
mirrored lines to the same accounts; the CSV represents it as its own
posting rows linked by `reverses` — consumers computing "net activity"
must subtract reversals explicitly (or join on `reverses`), exactly like
the app's ledger does. No reversal netting is pre-applied.

### Excluded by design

No balances other than the running position, no database key material,
no settings, no FTS text, no device identifiers, no PIN/backup
passphrase data ever. The export contains only journal + its metadata.

## 3. Filtered export

`CsvExport.exportRows(repo, rows)` emits exactly the caller-supplied
ledger rows with the same metadata columns — the exported file equals
the visible filtered ledger (MVP gate: "filtered export equals filtered
view"). The filter itself lives in the caller (the ledger pipeline);
the exporter never adds or drops rows.

## 4. Compatibility

- **v1 → v2 (S-014):** v1 (S-008) had 9 columns: `date, txn_guid,
  txn_type, account, side, amount_minor, currency, amount_base_minor,
  running_balance_minor`. v2 keeps all of them with identical
  semantics and positions for the first 8; `running_balance_minor`
  moves from column 9 to 16; new columns `status, account_type,
  category, payee, tags, note, reverses` are added. **A v2 file is not
  column-compatible with a v1 consumer** — the header differs, so
  well-behaved consumers fail loudly rather than misparse. The app
  itself never *reads* CSV (import is D-CSVIMPORT-1, owner-pending);
  the version exists for external consumers and for our regression
  fixtures.
- Schema version marker: `CsvExport.SCHEMA_VERSION = 2`. The header
  line itself is the compatibility check.

## 5. Performance requirement

10k-entry export completes in ≤ 5 s on the documented test environment
(JVM: this repository's unit-test runner; device numbers are a
reference-device gate — P-XX series, owner hardware, still OPEN).
The exporter is O(rows + txns); the regression test holds the bound.

## 6. Import

**Not implemented.** `D-CSVIMPORT-1` (planning repo) is owner-pending;
the old "export → import reproduces identical balances" acceptance
criterion stays blocked on that decision and is not a licence to build
import now.
