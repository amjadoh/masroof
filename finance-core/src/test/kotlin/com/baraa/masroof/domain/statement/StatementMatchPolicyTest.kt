package com.baraa.masroof.domain.statement

import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class StatementMatchPolicyTest {
    @Test fun theSameDigitsAtAnotherBankOrOnACardAreSomethingElse() {
        val account = QualifiedAccount(Bank("BANK_SNB"), "3001")
        assertEquals("account:BANK_SNB:3001", account.containerId)
        assertEquals("card:BANK_SNB:3001", account.copy(card = true).containerId)
        assertNotEquals(account, QualifiedAccount(Bank("BANK_SAB"), "3001"))
        assertNotEquals(account, account.copy(card = true))
    }
}
