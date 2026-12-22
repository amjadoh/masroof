package com.baraa.masroof.application.commitment

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** What one message from a pay-later service says about the owner's payments. */
sealed interface PayLaterMessage {
    /** A new order split into payments. */
    data class Plan(val schedule: PaymentSchedule) : PayLaterMessage

    /**
     * The service received a payment of [amount] on [day]. A [late] one was past its date; without an amount it is the
     * only payment the service said is late.
     */
    data class Received(val origin: PaymentScheduleOrigin, val amount: Money?, val day: LocalDate, val late: Boolean = false) : PayLaterMessage

    /**
     * The service itself says a payment whose date passed is still not paid. [store] and [amount] when it names them.
     * A [reminder] only asks for a payment: it is about a late one when it comes right after a date, with none near ahead.
     */
    data class Late(val origin: PaymentScheduleOrigin, val store: String?, val amount: Money?, val day: LocalDate,
        val reminder: Boolean = false) : PayLaterMessage

    /** A payment of [amount] for the order from [store] falls on [dueDate]. */
    data class Upcoming(val origin: PaymentScheduleOrigin, val store: String, val amount: Money, val dueDate: LocalDate) : PayLaterMessage
}

/**
 * Reads the messages Tamara and Tabby send themselves. They are not bank messages: nothing here moves a balance or
 * counts as spending (the bank's own message of each debit does that). They only say which payments are coming.
 *
 * - Tamara «تأكيد دفعة مقسمة إلى N / المتجر / الطلب / التاريخ»: N equal payments. The first is paid at checkout, on the
 *   day of the message; «التاريخ» is the date of the second; the rest follow monthly.
 * - Tabby «تم تأكيد عملية الشراء بقيمة X SAR من …»: the order's total. The first payment is paid at the purchase and
 *   the rest monthly; the number of payments is not stated, so four are expected until the first debit tells
 *   ([PaymentSchedules.states]).
 * - Tabby's long financing message states the total and the monthly installment.
 * - Tabby «لقد تلقينا سداد دفعتك» and Tamara «دفعة قادمة … مستحقة خلال يومين» confirm one payment.
 * - Either one's own notice that a payment is late, or was not taken, marks that payment. Nothing else makes one late:
 *   a debit message that never came does not.
 * Verification codes and everything else are not payments and read as null.
 */
object PayLaterSmsReader {
    private const val NUMBER = "([0-9][0-9,]*(?:\\.[0-9]+)?)"
    private val TAMARA_PLAN = Regex("تأكيد دفعة مقسمة إلى\\s*([0-9]+)")
    private val TAMARA_STORE = Regex("المتجر\\s*:\\s*(.+)")
    private val TAMARA_ORDER = Regex("الطلب\\s*:\\s*$NUMBER\\s*SAR")
    private val TAMARA_DATE = Regex("التاريخ\\s*:\\s*([0-9]{1,2})/([0-9]{1,2})/([0-9]{4})")
    private val TAMARA_UPCOMING = Regex("دفعة قادمة بقيمة\\s*$NUMBER\\s*SAR\\s*لطلبك من\\s*(.+?)\\s*مستحقة خلال\\s*(يومين|يوم|[0-9]+)")
    private val TABBY_PURCHASE = Regex("تم تأكيد عملية الشراء بقيمة\\s*$NUMBER\\s*SAR\\s*من\\s*(.+?)\\.\\s")
    private val TABBY_FINANCING = Regex("إجمالي مبلغ التمويل\\s*:\\s*SAR\\s*$NUMBER\\.?\\s*القسط الشهري\\s*:\\s*SAR\\s*$NUMBER")
    private val TABBY_FINANCING_DATE = Regex("التاريخ\\s*:\\s*([0-9]{4})-([0-9]{2})-([0-9]{2})")
    private val TABBY_RECEIVED = Regex("تلقينا سداد دفعتك بمقدار\\s*$NUMBER\\s*SAR")
    private const val TABBY_EXPECTED_PAYMENTS = 4
    private const val PAYMENT_WORD = "(?:دفعت|دفعة|قسط|payment|installment|instalment)"
    private const val LATE_WORD = "(?:متأخر|تأخر|تأخير|فات موعد|تجاوز(?:ت)? موعد|مضى موعد|لم يتم (?:سداد|خصم|دفع)|لم نتمكن من (?:خصم|تحصيل|سحب)|تعذر (?:خصم|تحصيل|سحب)|overdue|past due|\\blate\\b|missed|(?:could ?n.t|unable to) (?:collect|charge|process))"
    private val LATE_NOTICE = Regex("$PAYMENT_WORD.{0,80}$LATE_WORD|$LATE_WORD.{0,80}$PAYMENT_WORD", RegexOption.IGNORE_CASE)
    private val REMINDER = Regex("(?:تذكير|نذكرك|reminder).{0,80}$PAYMENT_WORD|$PAYMENT_WORD.{0,80}(?:ما زالت|لا تزال|مازالت|still) .{0,20}(?:مستحق|غير مدفوع|due|unpaid)", RegexOption.IGNORE_CASE)
    private val AHEAD = Regex("قادم|القادم|خلال|غدا|غدًا|ستخصم|سيتم|upcoming|will be|tomorrow", RegexOption.IGNORE_CASE)
    /** What would happen if it were late, or that nothing is. */
    private val NOT_LATE = Regex("تجنب|لتفادي|لتجنب|في حال|إذا|اذا|بدون تأخير|بدون رسوم|avoid|\\bif\\b|no late|without", RegexOption.IGNORE_CASE)
    /** The payment came: whatever the sentence calls it («دفعتك المتأخرة»), it is not late any more. */
    private val PAID = Regex("(?<!ما )(?<!لم )(?<!\\p{L})(?:تلقينا|استلمنا|تم استلام|تم سداد|تم دفع|تم خصم (?:دفعت|قسط))|(?<!not )(?<!n.t )(?:we received|we have received|payment received|received your)|successfully (?:paid|collected)", RegexOption.IGNORE_CASE)
    private val LATE_AMOUNT = Regex("(?:SAR|ر\\.س\\.?|ريال)\\s*$NUMBER|$NUMBER\\s*(?:SAR|ر\\.س|ريال)", RegexOption.IGNORE_CASE)
    private val LATE_STORE = Regex("(?:لطلبك من|طلبك من|لدى|order (?:from|at))\\s+([^\\n.،,]+)", RegexOption.IGNORE_CASE)

    fun origin(sender: String): PaymentScheduleOrigin? = when (sender.trim().lowercase()) {
        "tamara" -> PaymentScheduleOrigin.TAMARA
        "tabby" -> PaymentScheduleOrigin.TABBY
        else -> null
    }

    fun read(sender: String, body: String, receivedOn: LocalDate): PayLaterMessage? {
        val origin = origin(sender) ?: return null
        val text = latinDigits(body)
        return runCatching {
            late(origin, text, receivedOn) ?: when (origin) {
                PaymentScheduleOrigin.TAMARA -> tamara(text, receivedOn)
                PaymentScheduleOrigin.TABBY -> tabby(text, receivedOn)
                PaymentScheduleOrigin.MANUAL -> null
            }
        }.getOrNull()
    }

    private fun late(origin: PaymentScheduleOrigin, text: String, receivedOn: LocalDate): PayLaterMessage? {
        // A dot inside a number or «ر.س» does not end a sentence.
        val sentences = text.split(Regex("[\\n!؟?]|\\.\\s")).filterNot(NOT_LATE::containsMatchIn)
        if (sentences.any { PAID.containsMatchIn(it) && LATE_NOTICE.containsMatchIn(it) }) return PayLaterMessage.Received(origin, amountIn(text), receivedOn, late = true)
        val said = sentences.any(LATE_NOTICE::containsMatchIn)
        if (!said && sentences.none { REMINDER.containsMatchIn(it) && !AHEAD.containsMatchIn(it) }) return null
        val amount = amountIn(text)
        return PayLaterMessage.Late(origin, LATE_STORE.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }, amount, receivedOn, reminder = !said)
    }

    private fun amountIn(text: String): Money? =
        LATE_AMOUNT.findAll(text).toList().singleOrNull()?.groupValues?.let { it[1].ifEmpty { it[2] } }?.let(::money)

    private fun tamara(text: String, receivedOn: LocalDate): PayLaterMessage? {
        TAMARA_PLAN.find(text)?.let { plan ->
            val count = plan.groupValues[1].toInt()
            val store = TAMARA_STORE.find(text)?.groupValues?.get(1)?.trim() ?: return null
            val total = money(TAMARA_ORDER.find(text)?.groupValues?.get(1) ?: return null)
            val date = TAMARA_DATE.find(text) ?: return null
            val second = LocalDate.of(date.groupValues[3].toInt(), date.groupValues[2].toInt(), date.groupValues[1].toInt())
            if (count !in 2..PaymentSchedules.MAX_PAYMENTS || total.amount.signum() <= 0) return null
            val amounts = PaymentSchedules.split(total, count)
            val payments = amounts.mapIndexed { index, amount ->
                // The first payment is taken at checkout; «التاريخ» is the second.
                if (index == 0) ScheduledPayment(1, receivedOn, amount, markedPaidOn = receivedOn)
                else ScheduledPayment(index + 1, second.plusMonths(index - 1L), amount)
            }
            // Longer plans carry a fee the message does not state: their amount is expected until a debit shows it.
            return PayLaterMessage.Plan(PaymentSchedule(id(PaymentScheduleOrigin.TAMARA, store, receivedOn, total),
                PaymentScheduleOrigin.TAMARA, store, payments, total = total, confirmed = false))
        }
        TAMARA_UPCOMING.find(text)?.let { upcoming ->
            val days = when (val stated = upcoming.groupValues[3]) { "يومين" -> 2L; "يوم" -> 1L; else -> stated.toLong() }
            return PayLaterMessage.Upcoming(PaymentScheduleOrigin.TAMARA, upcoming.groupValues[2].trim(),
                money(upcoming.groupValues[1]), receivedOn.plusDays(days))
        }
        return null
    }

    private fun tabby(text: String, receivedOn: LocalDate): PayLaterMessage? {
        TABBY_FINANCING.find(text)?.let { financing ->
            val total = money(financing.groupValues[1])
            val installment = money(financing.groupValues[2])
            if (installment.amount.signum() <= 0 || total.amount < installment.amount) return null
            val count = total.amount.divide(installment.amount, 0, RoundingMode.CEILING).toInt()
            if (count !in 1..PaymentSchedules.MAX_PAYMENTS) return null
            val start = TABBY_FINANCING_DATE.find(text)?.let {
                LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt())
            } ?: receivedOn
            val amounts = List(count) { index ->
                if (index < count - 1) installment
                else Money.of(total.amount.subtract(installment.amount.multiply(BigDecimal(count - 1))), total.currency)
            }
            return PayLaterMessage.Plan(PaymentSchedule(id(PaymentScheduleOrigin.TABBY, "financing", start, total),
                PaymentScheduleOrigin.TABBY, "Tabby", PaymentSchedules.monthly(start.plusMonths(1), amounts), total = total))
        }
        TABBY_PURCHASE.find("$text ")?.let { purchase ->
            val total = money(purchase.groupValues[1])
            val store = purchase.groupValues[2].trim()
            if (total.amount.signum() <= 0 || store.isEmpty()) return null
            val payments = PaymentSchedules.monthly(receivedOn, PaymentSchedules.split(total, TABBY_EXPECTED_PAYMENTS)).map {
                if (it.number == 1) it.copy(markedPaidOn = receivedOn) else it
            }
            return PayLaterMessage.Plan(PaymentSchedule(id(PaymentScheduleOrigin.TABBY, store, receivedOn, total),
                PaymentScheduleOrigin.TABBY, store, payments, total = total, confirmed = false))
        }
        TABBY_RECEIVED.find(text)?.let {
            return PayLaterMessage.Received(PaymentScheduleOrigin.TABBY, money(it.groupValues[1]), receivedOn)
        }
        return null
    }

    /** The same message read twice (a history scan after the live one) makes the same schedule, not a second one. */
    private fun id(origin: PaymentScheduleOrigin, store: String, day: LocalDate, total: Money): String =
        "${origin.name.lowercase()}:${storeKey(store)}:$day:${total.amount.toPlainString()}"

    /** Letters and digits only, lower case: «Test Store - Instore» and «teststore-instore» are one store. */
    fun storeKey(store: String): String = PaymentSchedules.fold(store).filter(Char::isLetterOrDigit)

    private fun money(value: String): Money = Money.of(BigDecimal(value.replace(",", "")), Currency.SAR)

    private fun latinDigits(value: String): String = buildString(value.length) {
        for (char in value) append(when (char) {
            in '٠'..'٩' -> '0' + (char - '٠')
            in '۰'..'۹' -> '0' + (char - '۰')
            else -> char
        })
    }
}

/** Applies pay-later messages to the stored schedules. */
object PayLaterSchedules {
    private val SAME = BigDecimal("0.01")
    private const val RECEIVED_WINDOW_DAYS = 20L
    private const val UPCOMING_WINDOW_DAYS = 6L
    private const val LATE_WINDOW_DAYS = 45L
    private const val REMINDER_DAYS = 10L

    /**
     * [schedules] after [message]; the same list when the message changes nothing.
     * - A plan is added once.
     * - A received payment marks the nearest unpaid payment of that amount.
     * - A late notice marks the unpaid payment it is about: past its date, of its amount and store when it names them,
     *   the last one of the only order that fits. When several orders fit, none is marked.
     * - An upcoming payment corrects the nearest unpaid payment of that store (its amount, its date, and the amount
     *   of those after it), and makes a one-payment schedule when the order itself was never seen.
     */
    fun apply(schedules: List<PaymentSchedule>, message: PayLaterMessage): List<PaymentSchedule> = when (message) {
        is PayLaterMessage.Plan -> if (schedules.any { it.id == message.schedule.id }) schedules else schedules + message.schedule

        is PayLaterMessage.Received -> {
            // The same message read again (a history scan) finds the payment it already closed.
            val seen = schedules.any { schedule -> schedule.origin == message.origin && schedule.payments.any {
                it.markedPaidOn == message.day && (message.amount == null || it.amount.amount.subtract(message.amount.amount).abs() <= SAME)
            } }
            val window = if (message.late) LATE_WINDOW_DAYS else RECEIVED_WINDOW_DAYS
            val target = if (seen) null else schedules.filter { it.origin == message.origin }
                .flatMap { schedule -> schedule.payments.filter { it.markedPaidOn == null }.map { schedule to it } }
                .filter { (_, payment) -> if (message.amount == null) payment.saidLateOn != null else payment.amount.amount.subtract(message.amount.amount).abs() <= SAME }
                .filter { (_, payment) -> !message.late || !payment.dueDate.isAfter(message.day) }
                .let { fitting -> if (message.amount == null) listOfNotNull(fitting.singleOrNull()) else fitting }
                .filter { (_, payment) -> kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(payment.dueDate, message.day)) <= window }
                .minByOrNull { (_, payment) -> kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(payment.dueDate, message.day)) }
            if (target == null) schedules else schedules.map { schedule ->
                if (schedule.id != target.first.id) schedule else schedule.copy(payments = schedule.payments.map {
                    if (it.number == target.second.number) it.copy(markedPaidOn = message.day) else it
                })
            }
        }

        is PayLaterMessage.Late -> {
            val store = message.store?.let(PayLaterSmsReader::storeKey)
            val target = schedules.filter { it.origin == message.origin && (store == null || sameStore(PayLaterSmsReader.storeKey(it.name), store)) }
                .filterNot { schedule -> message.reminder && schedule.payments.any { !it.dueDate.isBefore(message.day) &&
                    !it.dueDate.isAfter(message.day.plusDays(REMINDER_DAYS)) } }
                .mapNotNull { schedule -> schedule.payments.filter { payment ->
                    payment.markedPaidOn == null && payment.dueDate.isBefore(message.day) &&
                        !payment.dueDate.isBefore(message.day.minusDays(if (message.reminder) REMINDER_DAYS else LATE_WINDOW_DAYS)) &&
                        (message.amount == null || payment.amount.amount.subtract(message.amount.amount).abs() <= SAME)
                }.maxByOrNull { it.dueDate }?.let { schedule to it } }
                .singleOrNull()
            if (target == null || target.second.saidLateOn != null) schedules else schedules.map { schedule ->
                if (schedule.id != target.first.id) schedule else schedule.copy(payments = schedule.payments.map {
                    if (it.number == target.second.number) it.copy(saidLateOn = message.day) else it
                })
            }
        }

        is PayLaterMessage.Upcoming -> {
            val store = PayLaterSmsReader.storeKey(message.store)
            // Paid payments are looked at too: the same reminder read again finds its payment and changes nothing.
            val target = schedules.filter { it.origin == message.origin && sameStore(PayLaterSmsReader.storeKey(it.name), store) }
                .flatMap { schedule -> schedule.payments.map { schedule to it } }
                .filter { (_, payment) -> kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(payment.dueDate, message.dueDate)) <= UPCOMING_WINDOW_DAYS }
                .minWithOrNull(compareBy<Pair<PaymentSchedule, ScheduledPayment>>(
                    { (_, payment) -> kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(payment.dueDate, message.dueDate)) },
                    { (_, payment) -> payment.amount.amount.subtract(message.amount.amount).abs() }))
            if (target != null && target.second.markedPaidOn != null) schedules
            else if (target == null) {
                val id = "${message.origin.name.lowercase()}:$store:${message.dueDate}:${message.amount.amount.toPlainString()}:single"
                if (schedules.any { it.id == id }) schedules
                else schedules + PaymentSchedule(id, message.origin, message.store, listOf(ScheduledPayment(1, message.dueDate, message.amount)))
            } else schedules.map { schedule ->
                if (schedule.id != target.first.id) schedule else schedule.copy(confirmed = true, payments = schedule.payments.map {
                    when {
                        it.markedPaidOn != null || it.number < target.second.number -> it
                        it.number == target.second.number -> it.copy(amount = message.amount, dueDate = message.dueDate)
                        else -> it.copy(amount = message.amount)
                    }
                })
            }
        }
    }

    private fun sameStore(a: String, b: String): Boolean = a.isNotEmpty() && b.isNotEmpty() && (a == b || a.startsWith(b) || b.startsWith(a))
}

/**
 * Takes every incoming message, live or from a history scan, and keeps the stored schedules in step with what Tamara
 * and Tabby say. A message from anyone else is ignored. Never throws: a message it cannot read changes nothing.
 */
class PayLaterIntake(
    private val all: () -> List<PaymentSchedule>,
    private val put: (PaymentSchedule) -> Boolean,
    private val zoneId: java.time.ZoneId,
    private val onChanged: () -> Unit = {},
) {
    fun offer(sender: String, body: String, receivedAt: java.time.Instant): Boolean = try {
        val message = PayLaterSmsReader.read(sender, body, receivedAt.atZone(zoneId).toLocalDate())
        if (message == null) false else {
            val before = all()
            val changed = PayLaterSchedules.apply(before, message).filter { it !in before }.count(put)
            if (changed > 0) onChanged()
            changed > 0
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
