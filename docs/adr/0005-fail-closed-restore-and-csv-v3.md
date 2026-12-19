# ADR-0005 — Fail-closed restore validation; CSV schema v3 (per-posting category, unambiguous tag join, logical row count)

**Status:** Accepted (S-015). Owner review invited — this hardens the
S-014 payload v1.1 and CSV v2 contracts without changing the container
format or the crypto stack.

**Context.** Independent inspection after S-014 found four fidelity
defects, all reproduced in source before any change:

1. **CSV split-category loss (P0-A):** `CsvExport.exportRows` derived ONE
   txn-grain category via `categoryNameForTxn` (first income/expense
   account among the entry's postings) and repeated it on every posting
   row — a split with Groceries + Coffee exported "Groceries" on the
   Coffee row and on the asset row. The S-014 test asserted only the
   Groceries row, so the suite was green while the data was wrong.
2. **CSV completion row count (P0-B):** `SettingsViewModel.exportCsv`
   counted `\n` characters in the finished CSV to build the completion
   summary. RFC-4180 quoted fields may contain CR/LF (the S-014 suite
   itself proves a multiline note round-trips), so the summary could
   over-report rows on valid files.
3. **Filtered export not wired (P0-C):** `exportRows(repo, rows)` existed
   but no UI produced a filtered export; only Settings → whole-book was
   wired.
4. **Permissive restore fallbacks (P1-E) + ambiguous tag join (P1-D):**
   `rebuildFromSnapshot` silently rooted accounts whose parent name did
   not resolve, kept untranslatable merge markers in ambiguous name
   form, and skipped unknown tag/payee references; and tag names could
   legally contain `"; "` (the CSV v2 join separator), making the
   exported `tags` field ambiguous.

**Decision.**

1. **CSV schema v3** (contract updated in
   `docs/features/CSV_EXPORT_CONTRACT.md`):
   - `category` becomes **posting-grain**: the row's own `account` name
     when that account is an income/expense account, empty on
     asset/liability/equity counterpart rows. Every split category is
     preserved on its own line; the column set/order/header are
     unchanged (behavioral change documented; the app reads no CSV, so
     no consumer migration exists — import stays D-CSVIMPORT-1).
   - The `tags` field becomes a **JSON array of strings**
     (`CsvExport.tagsToJson`/`parseTags`). S-015 first shipped a
     U+001F UNIT SEPARATOR join; the S-016 audit found the raw control
     byte violates RFC-4180 `TEXTDATA` (strict parsers reject the file;
     spreadsheet importers mangle the cell), so the JSON form — fully
     printable, unambiguous for any tag value — replaced it before any
     release. The repository still REJECTS control characters in
     tag/category/payee names at a single central validation seam
     (`requireTypeNameSafe`); commas, quotes, semicolons and Unicode
     remain valid names.
   - The exporter returns `CsvExport.Result(csv, dataRowCount)` — the
     LOGICAL record count — and every summary (Settings and the ledger
     filtered export) reports that number, never a newline count.
2. **Fail-closed restore validation (P1-E):** `validateRestoreMetadata`
   runs first, inside the restore transaction, BEFORE the wipe. It
   rejects: duplicate account/payee/tag names; metadata for accounts
   absent from the payload; missing/self/cyclic parents; merge markers
   whose target is missing, self, or not a category account; txn
   payee/tag references outside the payload directories; unknown txn
   GUIDs in tag/payee/link metadata; journal link GUIDs that do not
   resolve; settings keys outside the `book.*`/`recurring.v1.*`
   allowlist; control characters in carried names. The permissive
   S-014 fallbacks are REMOVED (the unresolvable-parent branch is now
   an unreachable fail-closed guard). Diagnostics are typed codes
   without names/values — hostile/private payload content never
   reaches logs.
3. **Filtered export wiring (P0-C):** `BookViewModel.exportVisibleCsv(
   visibleRows, writeBytes)` exports EXACTLY the caller's visible row
   set (no re-query, no re-filter — the export equals the view by
   construction) and stays Context-free; the composable supplies the
   SAF content-resolver write with `LocalContext` on `Dispatchers.IO`.
   LedgerScreen exposes "Export view as CSV" with busy state, exact
   rows/bytes completion, error surfacing, and picker-cancellation
   inertness.

**Why fail-closed over repair.** A backup restore replaces the user's
only copy of their financial history. A malformed payload that gets
"repaired" (parent rooted, reference dropped) produces a book that LOOKS
restored but is silently different data — strictly worse than a clear
failure after which the current book is untouched. The S-014 fallbacks
were defensive conveniences; validation makes them unreachable.

**Consequences.**

- `BackupValidationFailClosedTest` (12 cases) proves every rejection
  leaves the populated live book (journal, metadata, FTS) unchanged.
- `TypeNameSafetyTest` (5 cases) proves the create/rename/post paths
  reject control characters; `CsvExportTest` (14 cases) pins v3
  semantics incl. multi-category split ordering arrangements and the
  hostile-tag round-trip; `FilteredCsvExportTest` (5 cases) pins
  export-equals-view, logical counts, empty results and failed writes.
- Existing books are unaffected: live paths only REJECT new bad input;
  the restore allowlist matches what v1.1 already exported. A crafted
  backup attempting to overwrite `app.*` settings is now rejected
  outright.
- v1.0 payloads still restore with v1 behaviour (all new fields
  optional; validation only constrains the metadata a payload DOES
  carry).
