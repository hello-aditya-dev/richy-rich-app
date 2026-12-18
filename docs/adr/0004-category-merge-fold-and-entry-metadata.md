# ADR-0004 — Category merge by view-level folding; payee/tag metadata on the atomic post path

**Status:** Accepted (S-013). Owner review invited — the feature spec
(`CATEGORIES_AND_TAGS.md`, `DATABASE_SCHEMA.md`) leaves the merge
approach explicitly open ("journal reclassification entries or
view-level folding — final choice during Phase 3 design").

**Context.** Categories are accounts in the chart of accounts (D-012);
a posting to an income/expense account IS the category assignment.
Postings are immutable at every layer (domain INV-7 and database-side
triggers that `RAISE(ABORT)` on any UPDATE/DELETE). The journal is the
source of truth; balances and reports are derived, never stored. A
merge must preserve history and produce aggregate reporting identical
to "as if entries had used the target".

**Decision 1 — merge = view-level folding.**

Merging category S into category T:

1. S is archived (`archived_at` set) — it disappears from new-entry
   pickers immediately.
2. S's free `subtype` column records `merged_into:<T.id>` — the fold
   mapping. No schema migration is needed (the column exists and was
   previously always null for user accounts).
3. The journal is untouched: no reclassification entries, no posting
   edits. History (ledger, transaction detail, audit trail) reads
   exactly as before.
4. Query-level folding: `categoryTotals` attributes S's postings to T;
   the entry picker and management UI never offer S again; FTS index
   text for S's historical transactions gains T's name (rebuild), so
   search hits under either name.

**Why.** The alternative — journal reclassification entries — must post
new reversing/reposting transactions through the engine. That changes
transaction counts and transaction-grain views, complicates
reversal/void chains (E9/E10/E32), and still needs view-level handling
to avoid double-counting during the transition. Folding achieves
identical aggregates by construction with zero journal risk, and is
reversible (clear the mapping to un-merge).

**Constraints enforced by the repository** (`CategoryRuleError`,
plain-language): no self-merge; same income/expense type only; the
target must not itself be merged (no chains, so no cycles); no active
subcategories under the source (archived children keep their own
history untouched); duplicate names refused; asset/liability/equity
accounts are never user-manageable categories.

**Decision 2 — payee/tag capture rides the atomic post transaction.**

`JournalRepository.post(txn, accountIds, metadata: PostMetadata?)`
resolves/creates the payee row and tag links INSIDE the same
transaction as the txn header + postings + search index row: a posting
failure rolls everything back — no orphan payees, no dangling
`txn_tag` rows, no index lag.

- Name normalization is Kotlin-side (trim, collapse internal
  whitespace, Unicode-aware casefold for duplicate detection): SQLite
  `UNIQUE` is BINARY and `NOCASE` is ASCII-only, so database-level
  collation alone cannot dedupe `Café` vs `café`. Display casing is
  preserved (first-seen form wins).
- The idempotency payload stays (date, type, postings) — metadata is
  not journal identity. A retried post with the same key replays the
  same entry even if the tag set differs; this is documented, intended
  behavior.
- Tags are metadata lenses: assignment/removal never touches postings,
  so balances cannot move (proven by test). FTS index text updates
  per-row (contentless delete with the exact current values + reinsert)
  for entry-time edits; management-time renames/merges rebuild the
  index atomically (delete-all + reinsert from DB state).

**Restore honesty.** The v1 backup payload is (name, type, currency)
accounts + journal rows; payees/tags/category metadata are not yet part
of the export. `rebuildFromJournal` therefore wipes tag/payee tables
(now explicitly) and the restored book has no tags/payees — an existing,
documented limitation of the backup format, unchanged by this ADR.

**Consequences.**

- Merge/rename/archive/reorder are repository-level operations with
  tests proving aggregate parity, history preservation and search
  consistency (`CategoryTagPayeeRepositoryTest`).
- Subcategory depth ≤ 2 is enforced centrally (parent must be a root);
  pickers only offer active categories of the entry's flow type.
- Seeding (`ensureDefaultCategories`) checks per-name existence, so
  renamed/archived/user-created categories are never overwritten.
