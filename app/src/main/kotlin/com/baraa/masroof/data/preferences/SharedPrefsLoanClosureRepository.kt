package com.baraa.masroof.data.preferences

import android.content.SharedPreferences
import com.baraa.masroof.application.dashboard.LoanClosure
import com.baraa.masroof.application.dashboard.LoanClosureCodec
import com.baraa.masroof.application.dashboard.LoanClosureStore

/** The owner's paid-off loans live with the onboarding preferences, so backups carry them and no table changes. */
class SharedPrefsLoanClosureRepository(private val prefs: SharedPreferences) : LoanClosureStore {
    override fun load(): List<LoanClosure> = LoanClosureCodec.decodeOrEmpty(prefs.getString(KEY_LOAN_CLOSURES, null))

    @Synchronized
    override fun add(closure: LoanClosure) = write(load() + closure)

    @Synchronized
    override fun remove(closure: LoanClosure) = write(load() - closure)

    private fun write(closures: List<LoanClosure>) {
        val editor = prefs.edit()
        if (closures.isEmpty()) editor.remove(KEY_LOAN_CLOSURES) else editor.putString(KEY_LOAN_CLOSURES, LoanClosureCodec.encode(closures))
        check(editor.commit()) { "Paid-off loan was not saved" }
    }

    companion object {
        /** In [SharedPrefsOnboardingPreferencesRepository.PREFS_NAME]. */
        const val KEY_LOAN_CLOSURES: String = "loan_closures"
    }
}
