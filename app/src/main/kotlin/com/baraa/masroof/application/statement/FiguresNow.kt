package com.baraa.masroof.application.statement

import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.core.money.Money

/** What the app shows now, to stand beside what a file would make of it: by `bankId:number`, and by bank and loan type. */
data class FiguresNow(val balances: Map<String, SignedMoneyAmount> = emptyMap(), val loans: Map<Pair<String, String>, Money> = emptyMap())
