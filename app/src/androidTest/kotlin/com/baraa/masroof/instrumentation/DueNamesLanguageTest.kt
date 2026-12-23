package com.baraa.masroof.instrumentation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.baraa.masroof.application.dashboard.LocalizedDueNames
import com.baraa.masroof.application.locale.AppLocaleContextFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The phone is in English and the app in Arabic: names worked out away from a screen speak the app's language too. */
@RunWith(AndroidJUnit4::class)
class DueNamesLanguageTest {
    @Test
    fun namesAreInTheLanguageOfTheAppNotOfThePhone() {
        val before = Locale.getDefault()
        try {
            val phone = InstrumentationRegistry.getInstrumentation().targetContext
            val names = LocalizedDueNames { AppLocaleContextFactory.wrap(phone, "ar") }
            assertEquals("بطاقة ساب •• 4321", names.card(Bank("BANK_SAB"), "4321"))
            assertEquals("تمويل الأهلي", names.loan(Bank("BANK_SNB"), LoanType.PERSONAL))
        } finally {
            Locale.setDefault(before)
        }
    }
}
