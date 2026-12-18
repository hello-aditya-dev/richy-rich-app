package io.github.helloadityadev.richyrich.core.backup

import io.github.helloadityadev.richyrich.domain.model.JournalSnapshot
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Txn
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The payload JSON of RICHY-BACKUP v1: a lossless DTO mirroring the
 * domain [JournalSnapshot] (BACKUP_AND_RESTORATION.md § 1 "full journal
 * export: accounts, txns, postings, …"). The domain model itself stays
 * serialization-free (pure Kotlin, no plugin) — this mapper is the single
 * place the wire format knows about domain shapes, and it round-trips
 * exactly (every field carried, none invented).
 */
object BackupPayloadCodec {
    @Serializable
    data class Payload(
        val baseCurrency: String,
        val accounts: List<AccountDto>,
        val txns: List<TxnDto>,
    )

    @Serializable
    data class AccountDto(
        val name: String,
        val type: String,
        val currency: String,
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
    )

    @Serializable
    data class PostingDto(
        val account: String,
        val side: String,
        val amountNative: Long,
        val currency: String,
        val amountBase: Long,
    )

    fun encode(snapshot: JournalSnapshot): String =
        json.encodeToString(
            Payload(
                baseCurrency = snapshot.baseCurrency,
                accounts =
                    snapshot.accounts.map {
                        AccountDto(it.name, it.type.name, it.currency)
                    },
                txns =
                    snapshot.txns.map { t ->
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
                        )
                    },
            ),
        )

    fun decode(text: String): JournalSnapshot {
        val payload = json.decodeFromString<Payload>(text)
        return JournalSnapshot(
            baseCurrency = payload.baseCurrency,
            accounts =
                payload.accounts.map {
                    io.github.helloadityadev.richyrich.domain.model.Account(
                        it.name,
                        io.github.helloadityadev.richyrich.domain.model.AccountType
                            .valueOf(it.type),
                        it.currency,
                    )
                },
            txns =
                payload.txns.map { t ->
                    Txn(
                        guid = t.guid,
                        date = t.date,
                        txnType =
                            io.github.helloadityadev.richyrich.domain.model.TxnType
                                .valueOf(t.txnType),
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
                                    io.github.helloadityadev.richyrich.domain.model.Side
                                        .valueOf(it.side),
                                    it.amountNative,
                                    it.currency,
                                    it.amountBase,
                                )
                            },
                    )
                },
        )
    }

    private fun postingDto(p: Posting): PostingDto =
        PostingDto(p.account, p.side.name, p.amountNative, p.currency, p.amountBase)

    private val json = Json { ignoreUnknownKeys = true }
}
