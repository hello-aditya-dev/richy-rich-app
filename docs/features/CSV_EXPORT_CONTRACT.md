# CSV Export Contract — Schema v3 (S-015)

> **v3 (S-015, revised S-016) changes from v2 (S-014):** (1)
> `category` becomes a POSTING-GRAIN column — v2 repeated ONE txn-grain
> category on every row of a split, misstating multi-category splits
> (S-015 P0-A); (2) `tags` becomes a JSON array of strings — v2's
> `"; "` join was ambiguous for names containing the separator, and the
> interim S-015 U+001F join, while unambiguous, put a raw control byte
> inside the cell, violating RFC-4180 `TEXTDATA` (S-016 revision; see
> ADR-0005); (3) the exporter returns the exact logical data-record
> count instead of callers counting physical newlines, which RFC-4180
> quoted fields may legally contain (S-015 P0-B). **v3 files are not
> row-compatible with v2 consumers that read `category`/`tags`; the
> header is unchanged, so consumers must check behavior by version, not
> header alone.** Import does not exist (D-CSVIMPORT-1), so no migration
> of produced files is required.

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

## 2. Schema v3 columns (posting grain)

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
| 11 | `category` | string, empty ok | **POSTING-GRAIN (v3)**: this row's `account` name exactly when that account's `account_type` is `income` or `expense` (the category IS an account, D-012); EMPTY on asset/liability/equity counterpart rows. A split therefore carries each line's own category — every category of a multi-category split is preserved, each on its own row. A plain transfer carries none. A single-category entry shows the category on exactly the category's row(s). **Merged/folded categories keep their historical name** (ADR-0004: the journal is never rewritten) |
| 12 | `payee` | string, empty ok | the txn's payee (normalised form), or empty |
| 13 | `tags` | string, empty ok | the txn's tag names as a **JSON array of strings** (`CsvExport.tagsToJson`, e.g. `["food","rent"]`), alphabetical. S-016 replaced the interim S-015 U+001F join after an RFC-4180 audit: raw control bytes fall outside the `TEXTDATA` production (printable ASCII only), so strict parsers reject them and spreadsheet importers mangle them. The JSON form is fully printable, is ordinary RFC-4180 cell text (the cell is quoted and inner quotes doubled), and is unambiguous for ANY tag value — semicolons, commas, quotes and Unicode round-trip exactly via `CsvExport.parseTags`. Empty field = no tags |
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

- **v2 → v3 (S-015, tags revised S-016):** column set, order and header
  line are UNCHANGED. `category` semantics change from txn-grain (one
  value repeated on all of a txn's rows) to posting-grain (each row's
  own category, empty on counterpart rows) — the v2 form could misstate
  multi-category splits. `tags` changes from `"; "`-joined to a JSON
  array (S-016 final form; the S-015 U+001F interim was withdrawn
  before any release as RFC-4180-noncompliant). **A v2-era
  consumer reading `category` or splitting `tags` on `"; "` will
  misread a v3 file**; because the header is identical, such consumers
  must be updated deliberately (no v2 consumer outside the regression
  fixtures exists: the app never reads CSV — import is D-CSVIMPORT-1,
  owner-pending — and v2 shipped only within S-014, never released).
- **v1 → v2 (S-014):** v1 (S-008) had 9 columns: `date, txn_guid,
  txn_type, account, side, amount_minor, currency, amount_base_minor,
  running_balance_minor`. v2 kept the first 8 identical; moved
  `running_balance_minor` from column 9 to 16; added `status,
  account_type, category, payee, tags, note, reverses`. A v2 file is
  not column-compatible with a v1 consumer — the header differs.
- Schema version marker: `CsvExport.SCHEMA_VERSION = 3`. The header
  line is NOT sufficient to distinguish v2 from v3 (it is identical);
  behavioral version is carried by the constant and this document.

## 5. Performance requirement

10k-entry export completes in ≤ 5 s on the documented test environment
(JVM: this repository's unit-test runner; device numbers are a
reference-device gate — P-XX series, owner hardware, still OPEN).
The exporter is O(rows + txns); the regression test holds the bound.
The completion summary's row count is the exporter's LOGICAL record
count (`CsvExport.Result.dataRowCount`), never a physical-newline
count — RFC-4180 quoted fields may contain CR/LF (S-015 P0-B).

## 6. Import

**Not implemented.** `D-CSVIMPORT-1` (planning repo) is owner-pending;
the old "export → import reproduces identical balances" acceptance
criterion stays blocked on that decision and is not a licence to build
import now.
