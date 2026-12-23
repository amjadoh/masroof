package com.baraa.masroof.application.dashboard

import com.baraa.masroof.domain.model.LoanType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What ended a loan. All but the last two are read from the messages, with nothing for the owner to press. */
enum class LoanEndReason {
    /** The bank wrote a remaining balance of zero. */
    BANK_SAID_ZERO,
    /** The bank wrote that the financing was settled early, paid in full or closed. */
    BANK_SAID_CLOSED,
    /** The last known remaining balance, less what was paid after it, reached zero. */
    PAID_DOWN,
    OWNER_SAID,
    /** The owner stopped following it: not over, only out of sight. */
    OWNER_STOPPED,
    /** Its messages stopped long ago ([LoanSilence]). Not proof that it was paid: it only stands among the running ones no more. */
    WENT_SILENT,
}

/** [at] closes the loan's life. [proof] is the moment of the evidence itself, the name of this end in [LoanMark.Kind.KEPT_OPEN]. */
data class LoanEnd(val at: Instant, val on: LocalDate, val reason: LoanEndReason, val proof: Instant = at)

/** One thing the owner said about a loan from its menu. What the messages show is never stored: it is read each time. */
data class LoanMark(val bankId: String, val loanType: LoanType, val kind: Kind, val at: Instant, val amount: BigDecimal? = null) {
    enum class Kind {
        PAID_OFF,
        /** The end proven at [at] was wrong: it never ends the loan again. */
        KEPT_OPEN,
        /** The installment due on the day of [at] was paid. */
        INSTALLMENT_PAID,
        /** The whole amount still to pay, profit included, as of [at]. */
        BALANCE,
        STOPPED,
    }
}

interface LoanMarkStore {
    fun load(): List<LoanMark>
    fun add(mark: LoanMark)
    fun remove(mark: LoanMark)

    companion object {
        val NONE = object : LoanMarkStore {
            override fun load(): List<LoanMark> = emptyList()
            override fun add(mark: LoanMark) = Unit
            override fun remove(mark: LoanMark) = Unit
        }
    }
}

object LoanMarkCodec {
    @Serializable
    private data class Stored(val bank: String, val type: String, val kind: String, val at: Long, val amount: String? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val list = kotlinx.serialization.builtins.ListSerializer(Stored.serializer())

    fun encode(marks: List<LoanMark>): String =
        json.encodeToString(list, marks.map { Stored(it.bankId, it.loanType.name, it.kind.name, it.at.toEpochMilli(), it.amount?.toPlainString()) })

    /** A mark that no longer reads is dropped alone. */
    fun decodeOrEmpty(raw: String?): List<LoanMark> = if (raw == null) emptyList() else
        runCatching { json.decodeFromString(list, raw) }.getOrDefault(emptyList()).mapNotNull { stored ->
            runCatching { LoanMark(stored.bank, LoanType.valueOf(stored.type), LoanMark.Kind.valueOf(stored.kind),
                Instant.ofEpochMilli(stored.at), stored.amount?.let(::BigDecimal)) }.getOrNull()
        }
}

/** Something that happened to a loan, by its own date. */
data class LoanMoment(
    val at: Instant,
    /** Money borrowed, without its profit. */
    val granted: BigDecimal? = null,
    /** Money paid to it, each payment once. */
    val paid: BigDecimal? = null,
    /** The remaining balance as the bank wrote it, or as the owner did ([byOwner]). */
    val stated: BigDecimal? = null,
    val saidClosed: Boolean = false,
    val byOwner: Boolean = false,
    val transactionId: String? = null,
)

/** One life of a loan: a bank and a type name a loan, and the owner may take another of the same kind after paying one off. */
class LoanLife {
    val moments = mutableListOf<LoanMoment>()
    var end: LoanEnd? = null
    /** What is left to pay, profit included; null while no full amount was ever known. */
    var left: BigDecimal? = null
    var leftAsOf: Instant? = null
    /** What is left of the borrowed sums alone. It reaches zero before the loan is over, so it never ends it. */
    var principal: BigDecimal? = null
}

/**
 * Reads a loan as lives, one after the other. Within one, the remaining balance starts from the newest full amount known
 * (the bank's, or the owner's) and every payment after it takes it down; at zero the loan is over. Only something dated
 * after an end opens the next life, so an old installment read late falls inside the life it belongs to.
 */
object LoanLifecycle {
    /** Halalas only: a riyal left is a riyal owed. */
    private val ROUNDING = BigDecimal("0.99")
    /** The last payment's own message can arrive this long after the loan was seen to be over, and still be about it. */
    private val LATE_MESSAGE: Duration = Duration.ofDays(1)

    fun read(moments: List<LoanMoment>, paidOff: List<Instant>, keptOpen: Set<Instant>, day: (Instant) -> LocalDate): List<LoanLife> {
        val lives = mutableListOf(LoanLife())
        val ordered = (moments.map { it to false } + paidOff.map { LoanMoment(it) to true })
            // Of one moment, a payment comes before the balance the bank wrote then: that figure already holds it.
            .sortedWith(compareBy({ it.first.at }, { it.second }, { it.first.stated != null }))
        for ((moment, ownerClosed) in ordered) {
            var life = lives.last()
            fun close(reason: LoanEndReason) {
                if (moment.at in keptOpen) { life.left = null; life.leftAsOf = null; return }
                life.end = LoanEnd(moment.at, day(moment.at), reason)
            }
            val end = life.end
            if (end != null) {
                val stillLeft = (moment.stated ?: BigDecimal.ZERO) > ROUNDING
                if (ownerClosed || moment.granted == null && moment.paid == null && !stillLeft) continue
                if (moment.granted == null && !moment.at.isAfter(end.proof.plus(LATE_MESSAGE))) {
                    life.moments += moment
                    // The bank's newer figure wins over what the app worked out.
                    if (stillLeft) { life.end = null; life.left = moment.stated; life.leftAsOf = moment.at }
                    else life.end = end.copy(at = maxOf(end.at, moment.at))
                    continue
                }
                life = LoanLife().also(lives::add)
            }
            if (ownerClosed) { close(LoanEndReason.OWNER_SAID); continue }
            life.moments += moment
            if (moment.granted != null) {
                // More was borrowed, at a profit nobody stated: the full amount is unknown again.
                life.left = null
                life.leftAsOf = null
                life.principal = (life.principal ?: BigDecimal.ZERO) + moment.granted
            }
            if (moment.paid != null) life.principal = life.principal?.subtract(moment.paid)?.max(BigDecimal.ZERO)
            when {
                moment.stated != null -> { life.left = moment.stated.max(BigDecimal.ZERO); life.leftAsOf = moment.at }
                moment.paid != null && life.left != null -> {
                    life.left = life.left!!.subtract(moment.paid).max(BigDecimal.ZERO)
                    life.leftAsOf = moment.at
                }
            }
            when {
                moment.saidClosed -> close(LoanEndReason.BANK_SAID_CLOSED)
                moment.stated != null && !moment.byOwner && moment.stated <= ROUNDING -> close(LoanEndReason.BANK_SAID_ZERO)
                moment.paid != null && life.left?.let { it <= ROUNDING } == true -> close(LoanEndReason.PAID_DOWN)
            }
        }
        return lives.filter { it.moments.isNotEmpty() || it.end != null }.ifEmpty { listOf(LoanLife()) }
    }
}

/**
 * A financing that wrote every month or two and then nothing for a long time is not something he still pays. Only one
 * whose remaining balance nobody ever stated may go silent: a bank that states it is heard from again. A message after
 * it, or the owner's word, brings it back; so does an installment his statement shows, though no message told of it.
 */
object LoanSilence {
    /** Four installments that no message told of. */
    private const val MONTHS = 4L
    /** And clearly longer than it was ever quiet before. */
    private const val TIMES_LONGER = 1.5
    private const val HEARD_OFTEN = 4

    fun since(life: LoanLife, today: LocalDate, stillPaid: (Instant) -> Boolean = { false }, day: (Instant) -> LocalDate): Instant? {
        if (life.end != null || life.left != null) return null
        val heard = life.moments.map { it.at }.distinctBy(day).sorted()
        if (heard.size < HEARD_OFTEN) return null
        val last = heard.last()
        if (stillPaid(last)) return null
        if (!day(last).plusMonths(MONTHS).isBefore(today)) return null
        val longest = heard.zipWithNext { a, b -> ChronoUnit.DAYS.between(day(a), day(b)) }.max()
        return last.takeIf { ChronoUnit.DAYS.between(day(last), today) > longest * TIMES_LONGER }
    }
}

/** The next unpaid installment and its size, known because the installments keep to a day of the month. */
data class LoanPlan(val nextDue: LocalDate, val amount: BigDecimal)

/**
 * When a loan's installments fall. A date counts as known only when two installments came a month apart: a bank that
 * writes nothing about installments, or one that takes money on no fixed day, gives no ground to call anything late.
 */
object LoanRhythm {
    /** An installment is late when this many days passed after its date with no payment. */
    const val GRACE_DAYS = 3L
    /** More missed dates than this is a loan that went silent (closed or moved), not one that is late. */
    const val MAX_LATE = 3
    private const val WINDOW_DAYS = 5L
    private const val EARLY_DAYS = 10L
    private val FULL = BigDecimal("0.90")
    private val LARGE = BigDecimal("1.5")

    fun plan(payments: List<Pair<LocalDate, BigDecimal>>): LoanPlan? {
        val ordered = payments.sortedBy { it.first }
        fun onDay(base: LocalDate, date: LocalDate): Long? {
            val months = ChronoUnit.MONTHS.between(base, date.plusDays(WINDOW_DAYS))
            return months.takeIf { it >= 0 && abs(ChronoUnit.DAYS.between(base.plusMonths(it), date)) <= WINDOW_DAYS }
        }
        val base = ordered.map { it.first }.filter { date -> ordered.any { onDay(date, it.first) == 1L } }
            .maxWithOrNull(compareBy({ date -> ordered.count { onDay(date, it.first) != null } }, { it })) ?: return null
        val size = ordered.takeLast(SIZES).groupingBy { it.second.stripTrailingZeros() }.eachCount()
            .maxWithOrNull(compareBy({ it.value }, { it.key }))!!.key
        var covered = 0L
        var credit = BigDecimal.ZERO
        var amount = size
        // The month's own sum when it came in parts or the rate moved; a large early payment is not an installment's size.
        fun installment(paid: BigDecimal) = credit.min(paid.max(size)).takeIf { it > size && it <= size * LARGE } ?: size
        for ((date, paid) in ordered.filter { !it.first.isBefore(base) }) {
            credit += paid
            if (credit < size * FULL) continue
            val on = onDay(base, date)
            if (on != null && on >= covered) {
                // Taken on its own day: the months before it were paid too, only their messages never came.
                covered = on + 1
                amount = installment(paid)
                credit = BigDecimal.ZERO
            } else while (credit >= size * FULL && !base.plusMonths(covered).isAfter(date.plusDays(EARLY_DAYS))) {
                covered++
                amount = installment(paid)
                credit = (credit - size).max(BigDecimal.ZERO)
            }
        }
        return LoanPlan(base.plusMonths(covered), amount)
    }

    private fun abs(value: Long) = kotlin.math.abs(value)
    private const val SIZES = 6
}

/**
 * The bank's own words that a financing is over. Offers, requests, refusals and a single installment do not count,
 * except the last one; nor does something else that was closed (a complaint, a ticket). The financing must be named in
 * the same line or in the title: a line below that only mentions it says nothing about what was closed.
 */
object LoanClosingWords {
    private val SUBJECT = Regex("تمويل|قرض|\\bloan\\b|\\bfinanc")
    private val NOT_DONE = setOf("لم", "لن", "لا", "ما", "غير", "تعذر", "فشل", "رفض", "طلب", "طلبك", "بطلب", "سيتم", "راح", "سوف", "اذا", "لو", "عند",
        "سدد", "سددي", "بادر", "يمكنك", "تقدر", "احصل", "واحصل", "استفد", "واستفد", "عرض", "عرضنا", "السماح", "صلاحيه", "مهله", "ترغب", "للاستفاده",
        "not", "if", "can", "could", "will", "offer", "request", "unable", "failed", "when", "get", "enjoy", "until")
    private val INSTALLMENT = Regex("قسط|دفعه|دفعت|installment|instalment")
    private val LAST_INSTALLMENT = Regex("(?:اخر|\\blast|\\bfinal)\\s+(?:loan\\s+|financing\\s+)?(?:ال)?(?:قسط|دفعه|installment|instalment|payment)|(?:قسط|دفع[هت])\\S*\\s+(?:ال)?(?:اخير|نهائي)")
    /** What a bank also closes or settles, that is not the financing. */
    private val SOMETHING_ELSE = Regex("شكو|بلاغ|تذكره|استفسار|ملاحظت|complaint|ticket|\\bcase\\b|inquiry|enquiry")
    private val PAID_IN_FULL = Regex("(?:تم|تمت|جري)\\s+(?:\\S+\\s+){0,2}?(?:ال)?(?:سداد|تسديد)\\s+(?:\\S+\\s+){0,2}?(?:ال)?(?:مبكر|كامل|بالكامل|كاملا)" +
        "|(?:تم|تمت|جري)\\s+(?:بالكامل|كامل)\\s+(?:ال)?سداد")
    private val CLOSED = Regex("(?:تم|تمت|جري)\\s+(?:\\S+\\s+)?(?:ال)?(?:اقفال|اغلاق|انهاء|تسويه)(?:\\s|$)" +
        "|(?:انتهي|انتهت|اكتمل|اكتملت)\\s+(?:\\S+\\s+){0,2}?(?:ال|لل)?(?:تمويل|قرض|سداد)" +
        "|(?:تمويل|قرض)\\S*\\s+(?:\\S+\\s+){0,6}?قد\\s+(?:اكتمل|انتهي|اقفل|اغلق)" +
        "|(?:loan|financ\\w*)\\b.{0,40}\\b(?:fully paid|paid off|settled|closed|paid in full)" +
        "|(?:fully paid|paid off|settled|closed|early settlement of)\\b.{0,30}\\b(?:loan|financ)")

    /** A step or an amount due that was finished, not the financing: «إنهاء إجراءات التمويل», «تسوية المبلغ المستحق من التمويل». */
    private val ONLY_A_PART = Regex("(?:اقفال|اغلاق|انهاء|تسويه|سداد|تسديد|انتهي|انتهت|اكتمل|اكتملت)\\s+(?:\\S+\\s+)?" +
        "(?:(?:ال)?(?:اجراء|معامل|طلب)\\S*|(?:ال)?(?:مبلغ|مبالغ)\\s+(?:ال)?(?:مستحق|متاخر)\\S*|(?:ال)?(?:مستحقات|متاخرات|رسوم))" +
        "|(?:due|overdue|past due)\\s+amount|amount\\s+(?:due|overdue)|arrears")

    fun closes(body: String): Boolean {
        val text = fold(body)
        val title = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        return text.split('\n', '.', '!', '؟', '?').any { line ->
            // What was closed: named in the line itself, or in the title over it.
            val about = if (SUBJECT.containsMatchIn(line)) line else "$title $line"
            val said = (CLOSED.containsMatchIn(line) || PAID_IN_FULL.containsMatchIn(line)) && SUBJECT.containsMatchIn(about) &&
                !ONLY_A_PART.containsMatchIn(line) && (!INSTALLMENT.containsMatchIn(about) || LAST_INSTALLMENT.containsMatchIn(about)) && !SOMETHING_ELSE.containsMatchIn(about)
            said && line.split(Regex("[^\\p{L}\\p{N}]+")).none { it in NOT_DONE || it.startsWith("طلب") }
        }
    }

    private fun fold(value: String): String = value.lowercase()
        .replace(Regex("[\\u064B-\\u0652\\u0640\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "")
        .replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
}
