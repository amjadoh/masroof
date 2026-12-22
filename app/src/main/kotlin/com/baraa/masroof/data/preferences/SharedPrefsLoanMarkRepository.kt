package com.baraa.masroof.data.preferences

import android.content.SharedPreferences
import com.baraa.masroof.application.dashboard.LoanMark
import com.baraa.masroof.application.dashboard.LoanMarkCodec
import com.baraa.masroof.application.dashboard.LoanMarkStore

/** What the owner said about his loans lives with the onboarding preferences, so backups carry it and no table changes. */
class SharedPrefsLoanMarkRepository(private val prefs: SharedPreferences) : LoanMarkStore {
    override fun load(): List<LoanMark> = LoanMarkCodec.decodeOrEmpty(prefs.getString(KEY_LOAN_MARKS, null))

    @Synchronized
    override fun add(mark: LoanMark) { load().let { if (mark !in it) write(it + mark) } }

    @Synchronized
    override fun remove(mark: LoanMark) = write(load().filterNot { it == mark })

    private fun write(marks: List<LoanMark>) {
        val editor = prefs.edit()
        if (marks.isEmpty()) editor.remove(KEY_LOAN_MARKS) else editor.putString(KEY_LOAN_MARKS, LoanMarkCodec.encode(marks))
        check(editor.commit()) { "Loan mark was not saved" }
    }

    companion object {
        /** In [SharedPrefsOnboardingPreferencesRepository.PREFS_NAME]. */
        const val KEY_LOAN_MARKS: String = "loan_marks"
    }
}
