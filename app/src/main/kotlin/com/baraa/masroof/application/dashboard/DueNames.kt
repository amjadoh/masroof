package com.baraa.masroof.application.dashboard

import android.content.Context
import com.baraa.masroof.R
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType

/** What a card, a financing or an account is called among the payments: on the home, in the reminders and in the export. */
interface DueNames {
    fun card(bank: Bank, last4: String): String
    fun loan(bank: Bank, type: LoanType): String
    fun account(bank: Bank, last4: String): String
    /** [card] again, for what was bought on it after its last statement: two dues of one card are told apart by name. */
    fun afterStatement(card: String): String

    companion object {
        /** Digits and type names alone, for reading a projection without a screen. */
        val PLAIN = object : DueNames {
            override fun card(bank: Bank, last4: String) = last4
            override fun loan(bank: Bank, type: LoanType) = RegistryDisplayLabels.loanTypeLabel(type)
            override fun account(bank: Bank, last4: String) = last4
            override fun afterStatement(card: String) = card
        }
    }
}

/** In the language of the app, with the bank's everyday name. [context] is asked for each time: the language can change. */
class LocalizedDueNames(private val context: () -> Context) : DueNames {
    override fun card(bank: Bank, last4: String): String = context().let { it.getString(R.string.due_name_card, bankName(it, bank), last4) }

    override fun account(bank: Bank, last4: String): String = context().let { it.getString(R.string.due_name_account, bankName(it, bank), last4) }

    override fun afterStatement(card: String): String = context().getString(R.string.due_name_after_statement, card)

    override fun loan(bank: Bank, type: LoanType): String = context().let {
        it.getString(when (type) {
            LoanType.PERSONAL -> R.string.due_name_loan_personal
            LoanType.AUTO -> R.string.due_name_loan_auto
            LoanType.MORTGAGE -> R.string.due_name_loan_mortgage
        }, bankName(it, bank))
    }

    private fun bankName(context: Context, bank: Bank): String = SHORT[bank.id]?.let(context::getString)
        // Never the internal id of a bank: a bank with no name here is one the app does not read.
        ?: context.getString(R.string.bank_not_named)

    private companion object {
        val SHORT = mapOf("BANK_SNB" to R.string.bank_short_snb, "BANK_SAB" to R.string.bank_short_sab, "BANK_ALINMA" to R.string.bank_short_alinma,
            "BANK_EMIRATES_NBD" to R.string.bank_short_emirates_nbd, "BANK_BARQ" to R.string.bank_short_barq, "BANK_STC" to R.string.bank_short_stc,
            "BANK_ALJAZIRA" to R.string.bank_short_aljazira, "BANK_ALRAJHI" to R.string.bank_short_alrajhi, "BANK_D360" to R.string.bank_d360,
            "BANK_ANB" to R.string.bank_anb, "BANK_RIYAD" to R.string.bank_riyad, "BANK_BSF" to R.string.bank_bsf, "BANK_ALBILAD" to R.string.bank_albilad)
    }
}
