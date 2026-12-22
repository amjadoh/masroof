package com.baraa.masroof.application.dashboard

import com.baraa.masroof.domain.model.LoanType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate

/** What proves a loan is over: the bank wrote a remaining balance of zero, or the owner said he paid all of it. */
enum class LoanEndReason { BANK_SAID_ZERO, OWNER_SAID }

/** [at] closes the life of the loan; [closure] is the owner's own word when he ended it, to take it back. */
data class LoanEnd(val at: Instant, val on: LocalDate, val reason: LoanEndReason, val closure: LoanClosure? = null)

/** The owner's «سددته كامل» for a loan, at the moment he pressed it. */
data class LoanClosure(val bankId: String, val loanType: LoanType, val at: Instant)

/** The owner's own closures. Bank evidence is never stored: it is read from the messages each time. */
interface LoanClosureStore {
    fun load(): List<LoanClosure>
    fun add(closure: LoanClosure)
    fun remove(closure: LoanClosure)

    companion object {
        val NONE = object : LoanClosureStore {
            override fun load(): List<LoanClosure> = emptyList()
            override fun add(closure: LoanClosure) = Unit
            override fun remove(closure: LoanClosure) = Unit
        }
    }
}

object LoanClosureCodec {
    @Serializable
    private data class Stored(val bank: String, val type: String, val at: Long)

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(closures: List<LoanClosure>): String = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Stored.serializer()),
        closures.map { Stored(it.bankId, it.loanType.name, it.at.toEpochMilli()) })

    /** A closure that no longer reads is dropped alone: its loan shows again, which hides nothing. */
    fun decodeOrEmpty(raw: String?): List<LoanClosure> = if (raw == null) emptyList() else
        runCatching { json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Stored.serializer()), raw) }.getOrDefault(emptyList())
            .mapNotNull { stored -> LoanType.entries.firstOrNull { it.name == stored.type }?.let { LoanClosure(stored.bank, it, Instant.ofEpochMilli(stored.at)) } }
}

/** One life of a loan: from after the one before it ([after], exclusive) to its end, or still open. */
data class LoanSpan(val after: Instant?, val end: LoanEnd?) {
    fun holds(at: Instant): Boolean = (after == null || at.isAfter(after)) && (end == null || !at.isAfter(end.at))
}

/**
 * A bank and a loan type name a loan, and the owner may take another of the same kind after paying one off. So a loan
 * is read as lives, one after the other: an end closes the life before it, and only something dated after that end
 * opens the next. An old installment read late carries its own old date, so it falls inside the life it belongs to.
 */
object LoanLifecycle {
    /**
     * [activity] are the moments the loan was used (granted, an installment, a payment to it), by their own dates.
     * A repeated end with nothing in between is the same end. The last span is open when the loan is still running.
     */
    fun spans(activity: List<Instant>, ends: List<LoanEnd>): List<LoanSpan> {
        val spans = mutableListOf<LoanSpan>()
        var after: Instant? = null
        for (end in ends.sortedBy { it.at }) {
            val span = LoanSpan(after, end)
            if (after != null && activity.none(span::holds)) continue
            spans += span
            after = end.at
        }
        val open = LoanSpan(after, null)
        if (after == null || activity.any(open::holds)) spans += open
        return spans
    }
}
