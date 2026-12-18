package io.github.helloadityadev.richyrich.core.backup

import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.Account
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.JournalSnapshot
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Per-account S-014 metadata — the shared core:database shape. */
typealias AccountMetadata = JournalRepository.AccountBackupMetadata

/**
 * The payload JSON of RICHY-BACKUP v1: a lossless DTO mirroring the
 * domain [JournalSnapshot] (BACKUP_AND_RESTORATION.md § 1 "full journal
 * export: accounts, txns, postings, …"). The domain model itself stays
 * serialization-free (pure Kotlin, no plugin) — this mapper is the single
 * place the wire format knows about domain shapes, and it round-trips
 * exactly (every field carried, none invented).
 *
 * S-014 payload v1.1 (container format_version stays 1): the account,
 * tag, payee and settings metadata that S-013 shipped is now part of the
 * export. Every new field is OPTIONAL with a default, so v1.0 payloads
 * (and v1.0 readers, whose Json also sets ignoreUnknownKeys) keep
 * working — a v1.0 app restores a v1.1 backup but ignores the new
 * metadata; a v1.1 app restoring a v1.0 backup gets the pre-S-014
 * behaviour (no merge markers, tags, payees or settings) by defaults.
 * See docs/backup/BACKUP_TABLE_INVENTORY.md for the full mapping.
 */
object BackupPayloadCodec {
    @Serializable
    data class Payload(
        val baseCurrency: String,
        val accounts: List<AccountDto>,
        val txns: List<TxnDto>,
        /** S-014 v1.1: the payee directory (minimum-capture rows). */
        val payees: List<PayeeDto> = emptyList(),
        /** S-014 v1.1: the tag vocabulary. */
        val tags: List<TagDto> = emptyList(),
        /** S-014 v1.1: txn→tag assignments, keyed by txn GUID. */
        val txnTags: List<TxnTagDto> = emptyList(),
        /** S-014 v1.1: book-scoped settings (book.*, recurring.v1.*). */
        val settings: List<SettingDto> = emptyList(),
    )

    @Serializable
    data class AccountDto(
        val name: String,
        val type: String,
        val currency: String,
        /** S-014 v1.1: category merge marker (`merged_into:<id>`) or null. */
        val subtype: String? = null,
        /** S-014 v1.1: parent account NAME (null = root); payload references names, not storage ids. */
        val parent: String? = null,
        /** S-014 v1.1: epoch millis, or null when live. */
        val archivedAt: Long? = null,
        /** S-014 v1.1: user-arranged sort position. */
        val sortOrder: Long = 0,
        val icon: String? = null,
        val color: String? = null,
    )

    @Serializable
    data class TxnDto(
        val guid: String,
        val date: String,
        val txnType: String,
        val idempotencyKey: String? = null,
        val status: String,
        val seq: Int,
        val note: String? = null,
        val voidReason: String? = null,
        val reverses: String? = null,
        val refunds: String? = null,
        val supersedes: String? = null,
        val postings: List<PostingDto>,
        /** S-014 v1.1: payee NAME (null = no payee). */
        val payee: String? = null,
        /** S-014 v1.1: tag NAMES directly on the entry (alternative to txnTags). */
        val tags: List<String> = emptyList(),
    )

    @Serializable
    data class PostingDto(
        val account: String,
        val side: String,
        val amountNative: Long,
        val currency: String,
        val amountBase: Long,
    )

    @Serializable
    data class PayeeDto(
        val name: String,
    )

    @Serializable
    data class TagDto(
        val name: String,
    )

    @Serializable
    data class TxnTagDto(
        val txn: String,
        val tag: String,
    )

    @Serializable
    data class SettingDto(
        val key: String,
        val value: String,
    )

    /** The v1.1 metadata a snapshot export collects alongside the journal. */
    data class Metadata(
        val payees: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val txnTags: Map<String, List<String>> = emptyMap(),
        val settings: Map<String, String> = emptyMap(),
        /** Per-txn payee NAME by txn GUID (the txn→payee links ride the bundle, not TxnMetadata). */
        val txnPayees: Map<String, String> = emptyMap(),
    )

    /** Per-txn S-014 metadata the exporter supplies. */
    data class TxnMetadata(
        val payeeName: String? = null,
        val tags: List<String> = emptyList(),
    )

    fun encode(snapshot: JournalSnapshot): String = encode(snapshot, Metadata(), emptyMap(), emptyMap())

    /**
     * S-014: encode with the metadata extension. Account metadata is keyed
     * by account NAME; per-txn payee/tags come from [Metadata] (the
     * [TxnMetadata] parameter is the per-txn override form; the bundle is
     * the production path). Anything absent gets the v1-compatible
     * defaults (no marker, root, live, sort 0, no payee, no tags).
     */
    fun encode(
        snapshot: JournalSnapshot,
        metadata: Metadata,
        accountMetadata: Map<String, AccountMetadata> = emptyMap(),
        txnMetadata: Map<String, TxnMetadata> = emptyMap(),
    ): String =
        json.encodeToString(
            Payload(
                baseCurrency = snapshot.baseCurrency,
                accounts =
                    snapshot.accounts.map {
                        val m = accountMetadata[it.name] ?: AccountMetadata()
                        AccountDto(
                            name = it.name,
                            type = it.type.name,
                            currency = it.currency,
                            subtype = m.subtype,
                            parent = m.parentName,
                            archivedAt = m.archivedAt,
                            sortOrder = m.sortOrder,
                            icon = m.icon,
                            color = m.color,
                        )
                    },
                txns =
                    snapshot.txns.map { t ->
                        val override = txnMetadata[t.guid] ?: TxnMetadata()
                        TxnDto(
                            guid = t.guid,
                            date = t.date,
                            txnType = t.txnType.name,
                            idempotencyKey = t.idempotencyKey,
                            status = t.status,
                            seq = t.seq,
                            note = t.note,
                            voidReason = t.voidReason,
                            reverses = t.reverses,
                            refunds = t.refunds,
                            supersedes = t.supersedes,
                            postings = t.postings.map(::postingDto),
                            payee = override.payeeName ?: metadata.txnPayees[t.guid],
                            tags = metadata.txnTags[t.guid] ?: emptyList(),
                        )
                    },
                payees = metadata.payees.map { PayeeDto(it) },
                tags = metadata.tags.map { TagDto(it) },
                txnTags =
                    metadata.txnTags.flatMap { (guid, names) ->
                        names.map { name -> TxnTagDto(guid, name) }
                    },
                settings = metadata.settings.map { (k, v) -> SettingDto(k, v) },
            ),
        )

    /** The v1.1 payload with all metadata, for restore. */
    data class Decoded(
        val snapshot: JournalSnapshot,
        val payees: List<String>,
        val tags: List<String>,
        val txnTags: Map<String, List<String>>,
        val settings: Map<String, String>,
        val accountMetadata: Map<String, AccountMetadata>,
        val txnPayees: Map<String, String>,
        val txnTagNames: Map<String, List<String>>,
    )

    fun decode(text: String): JournalSnapshot = decodeFull(text).snapshot

    /** S-014: full decode including the v1.1 metadata (absent ⇒ defaults). */
    fun decodeFull(text: String): Decoded {
        val payload = json.decodeFromString<Payload>(text)
        val snapshot =
            JournalSnapshot(
                baseCurrency = payload.baseCurrency,
                accounts =
                    payload.accounts.map {
                        Account(
                            it.name,
                            AccountType.valueOf(it.type),
                            it.currency,
                        )
                    },
                txns =
                    payload.txns.map { t ->
                        Txn(
                            guid = t.guid,
                            date = t.date,
                            txnType = TxnType.valueOf(t.txnType),
                            idempotencyKey = t.idempotencyKey,
                            status = t.status,
                            reverses = t.reverses,
                            refunds = t.refunds,
                            supersedes = t.supersedes,
                            voidReason = t.voidReason,
                            seq = t.seq,
                            note = t.note,
                            postings =
                                t.postings.map {
                                    Posting(
                                        t.guid,
                                        it.account,
                                        Side.valueOf(it.side),
                                        it.amountNative,
                                        it.currency,
                                        it.amountBase,
                                    )
                                },
                        )
                    },
            )
        return Decoded(
            snapshot = snapshot,
            payees = payload.payees.map { it.name },
            tags = payload.tags.map { it.name },
            txnTags = payload.txnTags.groupBy({ it.txn }, { it.tag }),
            settings = payload.settings.associate { it.key to it.value },
            accountMetadata =
                payload.accounts.associate {
                    it.name to
                        AccountMetadata(
                            subtype = it.subtype,
                            parentName = it.parent,
                            archivedAt = it.archivedAt,
                            sortOrder = it.sortOrder,
                            icon = it.icon,
                            color = it.color,
                        )
                },
            txnPayees = payload.txns.mapNotNull { it.payee?.let { p -> it.guid to p } }.toMap(),
            txnTagNames = payload.txns.map { it.guid to it.tags }.toMap(),
        )
    }

    private fun postingDto(p: Posting): PostingDto =
        PostingDto(p.account, p.side.name, p.amountNative, p.currency, p.amountBase)

    private val json = Json { ignoreUnknownKeys = true }
}
