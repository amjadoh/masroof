package com.baraa.masroof.application.transaction

import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.ParsedEvent

/** Keeps every automatic join of two messages visible and undoable. */
interface MessageJoinLog {
    /** False once the user took the join of this message back. */
    fun allowed(rawSmsId: String): Boolean

    /** [joining] is about to lose its own row and stand under [kept]. Called before the write, so no join is unlogged. */
    fun beforeJoin(kept: FinancialTransaction, joining: ParsedEvent)

    /** This message was joined with another by proof that stands, however far apart their times are. */
    fun stands(rawSmsId: String): Boolean = false

    companion object {
        val NONE = object : MessageJoinLog {
            override fun allowed(rawSmsId: String) = true
            override fun beforeJoin(kept: FinancialTransaction, joining: ParsedEvent) = Unit
        }
    }
}
