package com.baraa.masroof.data.statement

/**
 * Invented statements, each laid out the way one bank prints its own: the same columns, date forms and wrapping, with
 * made-up names, numbers and amounts. A row is its distance from the top and its pieces of text with their left edges.
 */
internal object InventedStatements {
    private const val LETTER = 5f

    class Sheet {
        val pages = mutableListOf<MutableList<StatementWord>>(mutableListOf())
        private var y = 0f

        /** One printed row, [down] points under the last one. Text ending in «|» stands with its right edge at the given place. */
        fun row(down: Float = 12f, vararg pieces: Pair<Int, String>) {
            y += down
            for ((x, text) in pieces) {
                val arabic = text.any { it.code in 0x0600..0x06ff }
                if (arabic) { pages.last() += StatementWord(text, x.toFloat(), x + text.length * LETTER, y); continue }
                var at = if (text.endsWith("|")) x - (text.length - 1) * LETTER else x.toFloat()
                for (word in text.removeSuffix("|").split(' ')) {
                    if (word.isNotEmpty()) pages.last() += StatementWord(word, at, at + word.length * LETTER, y)
                    at += (word.length + 1) * LETTER
                }
            }
        }

        fun page() { pages += mutableListOf<StatementWord>(); y = 0f }
        fun build() = StatementPages(pages)
    }

    fun sheet(block: Sheet.() -> Unit): StatementPages = Sheet().apply(block).build()

    /** Newest first, one signed amount column and the balance; the wording stands above and below its date. */
    fun snbCurrent(balanceOfPurchase: String = "952.00"): StatementPages = sheet {
        row(40f, 270 to "سجل العمليات")
        row(14f, 120 to "11100000005555", 300 to "الحساب الجاري")
        row(14f, 40 to "Date", 120 to "Description", 380 to "Amount", 470 to "Balance")
        row(20f, 120 to "TEST SHOP POSID:7700000011AAA شراء عبر نقاط بيع - مدى")
        row(9f, 40 to "02/11/2026", 120 to "Riyadh SA0000 ***1111 VAT CHRG: 0.00", 430 to "-48.00|", 520 to "$balanceOfPurchase|")
        row(9f, 120 to "Charges: 0.00")
        row(14f, 40 to "01/11/2026", 120 to "CHNL:Online Channel عكس ضريبة القيمة المضافة", 430 to "0.04|", 520 to "1,000.00|")
        row(14f, 40 to "01/11/2026", 120 to "CHNL:Online Channel عكس رسوم تحويل", 430 to "0.25|", 520 to "999.96|")
        row(14f, 40 to "01/11/2026", 120 to "CHNL:Online Channel ضريبة القيمة المضافة", 430 to "-0.08|", 520 to "999.71|")
        row(14f, 40 to "01/11/2026", 120 to "CHNL:Online Channel رسوم تحويل", 430 to "-0.50|", 520 to "999.79|")
        row(14f, 120 to "حوالة فورية محلية صادرة تحويل الى شخص تجريبي")
        row(9f, 40 to "01/11/2026", 120 to "20261101TESTREF0000000000000", 430 to "-200.00|", 520 to "1,000.29|")
        row(14f, 40 to "31/10/2026", 120 to "سحب نقدي - صراف آلي", 430 to "-100.00|", 520 to "1,200.29|")
    }

    /** Newest first; separate debit and credit columns, and the year printed under the day. */
    fun barq(): StatementPages = sheet {
        row(30f, 20 to "Account Statement")
        row(14f, 20 to "22 Sep 2026 - 22 Dec 2026")
        row(14f, 20 to "Name", 210 to "IBAN")
        row(14f, 210 to "SA0030100000000000007777")
        row(20f, 25 to "Date", 93 to "Transaction ID", 218 to "Transaction Details", 375 to "Dr. (SAR)", 430 to "Cr. (SAR)", 509 to "Balance (SAR)")
        row(20f, 25 to "3 Dec", 93 to "P2P000001-", 414 to "300.00|", 569 to "0.00|")
        row(2.6f, 218 to "Outgoing internal transfer,")
        row(7f, 25 to "2026", 93 to "0001AAAA1A")
        row(6f, 218 to "*2222, TEST PERSON")
        row(14f, 25 to "2 Dec", 93 to "IPSO000002-", 468 to "300.00|", 569 to "300.00|")
        row(2.6f, 218 to "Incoming local transfer,")
        row(7f, 25 to "2026", 93 to "0002AAAA2A")
        row(6f, 218 to "شخص تجريبي ,5555*")
        row(14f, 25 to "28 Nov", 93 to "P2P000003-", 414 to "50.00|", 569 to "0.00|")
        row(2.6f, 218 to "Outgoing internal transfer,")
        row(7f, 25 to "2026", 93 to "0003AAAA3A")
        row(6f, 218 to "*3333, OTHER PERSON")
    }

    /** Oldest first; the balance on the left, the date on the right, a signed amount in its own column. */
    fun alinma(closing: String = "120.00"): StatementPages = sheet {
        row(20f, 99 to "Brief Statement of Account")
        row(14f, 43 to "Date", 217 to "From 2026-11-01 TO 2026-11-27")
        row(14f, 50 to "Account Number", 258 to "68200000003333")
        row(14f, 50 to "Opening Balance", 282 to "200.00")
        row(14f, 50 to "Closing Balance", 284 to closing)
        row(14f, 50 to "Number Of Deposits", 295 to "1")
        page()
        row(40f, 43 to "Balance", 130 to "Credit", 200 to "Debit", 300 to "Transaction Description", 480 to "Transaction Date")
        row(20f, 280 to "شراء مدى من متجر تجريبي")
        row(9f, 90 to "150.00|", 230 to "-50.00|", 480 to "02/11/2026")
        row(9f, 280 to "رقم المرجع 111111")
        row(16f, 280 to "حوالة واردة من حساب 5555 SA0010000000000000005555")
        row(9f, 90 to "250.00|", 165 to "100.00|", 480 to "05/11/2026")
        row(9f, 280 to "تاريخ الاستحقاق 05/11/2026")
        row(16f, 280 to "Mada Card SAR 130 TEST STORE")
        row(9f, 90 to "120.00|", 230 to "-130.00|", 480 to "20/11/2026")
    }

    /** Oldest first; the wording comes first and its amounts last, the balance only after the day's last movement, and no year. */
    fun sabCurrent(): StatementPages = sheet {
        row(20f, 95 to "2026/11/04", 152 to "1448/05/24", 210 to "من")
        row(14f, 95 to "2026/12/03", 152 to "1448/06/23", 210 to "الى")
        row(14f, 133 to "901-111111-222", 308 to "رقم الحساب")
        row(20f, 80 to "0.00|", 165 to "2,500.00|", 235 to "2,500.00|", 282 to "2", 340 to "2")
        row(20f, 60 to "رصيد", 126 to "إيداعات", 198 to "سحوبات", 310 to "التفاصيل", 523 to "التاريخ")
        row(20f, 294 to "HB TEST00001AAAA", 439 to "تحويل", 523 to "11/26")
        row(10f, 278 to "SA0010000000000000005555", 523 to "11/26")
        row(10f, 324 to "26NOV26 10:20:30")
        row(10f, 272 to "INCOMING INSTANT PAYMENT")
        row(10f, 147 to "2,000.00|", 295 to "REF TEST-00001 10:20:30")
        row(16f, 295 to "Transfer to VISA Credit C", 439 to "تحويل", 523 to "11/26")
        row(10f, 298 to "TO 0000000000009999", 523 to "11/26")
        row(10f, 48 to "0.00|", 207 to "2,000.00|", 295 to "REF TEST-00002 10:21:30")
        row(16f, 294 to "HB TEST00003AAAA", 439 to "تحويل", 523 to "11/29")
        row(10f, 278 to "SA0010000000000000005555", 523 to "11/29")
        row(10f, 147 to "500.00|", 295 to "REF TEST-00003 10:20:30")
        row(16f, 295 to "Transfer to VISA Credit C", 439 to "تحويل", 523 to "11/29")
        row(10f, 298 to "TO 0000000000009999", 523 to "11/29")
        row(10f, 48 to "0.00|", 207 to "500.00|", 295 to "REF TEST-00004 10:21:30")
    }

    /** Oldest first; «27Nov26», separate columns, balances marked Cr, and the amount brought and carried forward. */
    fun emirates(): StatementPages = sheet {
        row(20f, 49 to "STATEMENT OF ACCOUNT")
        row(14f, 301 to "Account No.", 412 to "1010000004444")
        row(14f, 301 to "IBAN", 412 to "SA0095000000000000004444")
        row(20f, 62 to "DATE", 126 to "TRANSACTION DESCRIPTION", 480 to "BALANCE")
        row(16f, 102 to "BROUGHT FORWARD", 539 to "24.43Cr|")
        row(14f, 60 to "01Nov26", 102 to "LOANS-REPAY-1111", 369 to "24.43|", 539 to "0.00|")
        row(10f, 102 to "2026-11-01 01:02:03")
        row(14f, 60 to "27Nov26", 102 to "SADAD LOAN TEST", 449 to "1,500.00|", 539 to "1,500.00Cr|")
        row(14f, 60 to "27Nov26", 102 to "LOANS-REPAY-1111", 369 to "1,350.00|", 539 to "150.00Cr|")
        row(16f, 102 to "CARRIED FORWARD", 539 to "150.00Cr|")
    }

    /** Oldest first; both amount columns always filled, one of them with zero, and «SAR» after every amount. */
    fun alrajhi(deposits: String = "900.00"): StatementPages = sheet {
        row(20f, 192 to "Account Statement")
        row(14f, 41 to "Account Number", 257 to "100000000002222")
        row(14f, 41 to "IBAN Number", 231 to "SA0080000000000000002222")
        row(14f, 41 to "Opening Balance", 277 to "0.00 SAR")
        row(14f, 41 to "Closing Balance", 277 to "0.00 SAR")
        row(14f, 41 to "Number Of Deposits", 296 to "1")
        row(14f, 41 to "Total Deposits", 267 to "$deposits SAR")
        row(14f, 41 to "Total Withdrawals", 267 to "900.00 SAR")
        row(14f, 41 to "On The Period", 218 to "2026/08/01", 295 to "-", 327 to "2026/08/31")
        page()
        row(30f, 71 to "الرصيد", 166 to "دائن", 255 to "مدين", 367 to "تفاصيل العملية", 508 to "التاريخ")
        row(20f, 419 to "حوالة فورية واردة")
        row(9f, 63 to "900.00 SAR", 154 to "900.00 SAR", 248 to "0.00 SAR", 426 to "الوقت:10:20:30", 496 to "2026/08/10")
        row(18f, 421 to "حوالة فورية صادرة")
        row(9f, 67 to "0.58 SAR", 158 to "0.00 SAR", 244 to "899.42 SAR", 333 to "TEST BANK AND/0000000000000001", 496 to "2026/08/11")
        row(18f, 399 to "رسوم حوالة فورية صادرة")
        row(9f, 67 to "0.00 SAR", 158 to "0.00 SAR", 248 to "0.58 SAR", 333 to "TEST BANK AND/0000000000000001", 496 to "2026/08/11")
    }

    /** A card whose pages each begin with the amount brought forward; credits end with a minus; foreign purchases print their parts below. */
    fun snbCard(secondPage: String = "148.75"): StatementPages = sheet {
        row(20f, 66 to "4111 11XX XXXX 8888", 250 to "MR TEST PERSON")
        row(14f, 470 to "10-DEC-26")
        row(14f, 66 to "03/01/27", 240 to "5000.00", 420 to "78.75")
        page()
        row(20f, 66 to "4111 11XX XXXX 8888", 250 to "MR TEST PERSON")
        row(20f, 250 to "B/F AS OF 10/11/26", 540 to "20.00|")
        row(16f, 63 to "11-NOV-26", 150 to "11-NOV-26", 240 to "LOCAL E-COMM", 320 to "TEST STORE", 540 to "100.00|")
        row(12f, 47 to "11-1448", 300 to "Riyadh SAR")
        row(16f, 63 to "20-NOV-26", 150 to "21-NOV-26", 240 to "INT. E-COMMERCE", 320 to "Test App", 540 to "28.75|")
        row(12f, 300 to "Dublin USD 7.00")
        row(12f, 240 to "EXCHANGE RATE 3.7500")
        row(12f, 430 to "SAR 26.25")
        row(12f, 240 to "VAT SAR 0.38")
        page()
        row(20f, 250 to "B/F OF PREVIOUS PAGE", 540 to "$secondPage|")
        row(16f, 63 to "25-NOV-26", 150 to "25-NOV-26", 240 to "BRANCH APP", 320 to "CREDIT CARD PAYMENT", 545 to "70.00-|")
        page()
        row(20f, 250 to "B/F OF PREVIOUS PAGE", 540 to "78.75|")
        row(14f, 240 to "XX PAY A MINIMUM OF 5% OF SR0100")
    }

    /**
     * A card with a summary line: previous, purchases, payments, credits, fees, the tax already inside them, the new
     * balance, then the installment billed apart from it.
     */
    fun sabCard(purchases: String = "300.00"): StatementPages = sheet {
        row(20f, 21 to "9010000001", 210 to "Visa", 412 to "30/09/2026", 508 to "25/10/2026")
        row(20f, 233 to "XXXXXXXXXX009999")
        row(14f, 214 to "TEST PERSON AA")
        row(16f, 15 to "02/09/2026", 90 to "TEST Riyadh", 271 to "0.00|", 344 to "0.00|", 434 to "0.00|", 497 to "0.00|", 564 to "200.00|")
        row(16f, 15 to "05/09/2026", 90 to "OTHER Jeddah", 271 to "0.00|", 344 to "0.00|", 434 to "0.00|", 497 to "0.00|", 564 to "100.00|")
        row(16f, 15 to "10/09/2026", 90 to "Payment received Riyadh", 271 to "0.00|", 497 to "0.00|", 564 to "150.00|", 567 to "CR")
        row(16f, 15 to "11/09/2026", 90 to "EPP REG-test.com", 271 to "0.00|", 497 to "0.00|", 564 to "200.00|", 567 to "CR")
        row(16f, 15 to "12/09/2026", 90 to "Annual Fee + VAT", 271 to "0.00|", 497 to "3.00|", 564 to "23.00|")
        row(16f, 15 to "30/09/2026", 90 to "DEAL 01 INT 0 % 1 of 04", 271 to "0.00|", 497 to "0.00|", 564 to "50.00|")
        row(60f, 50 to "50.00|", 120 to "$purchases|", 190 to "-350.00|", 240 to "0.00|", 304 to "23.00|", 360 to "3.00|", 427 to "23.00|", 490 to "50.00|", 559 to "73.00|")
    }

    /** Nothing moved: only the two balances and a count of zero. */
    fun quietPeriod(): StatementPages = sheet {
        row(20f, 26 to "STATEMENT OF ACCOUNT")
        row(14f, 26 to "Account Number", 252 to "11100000005555")
        row(14f, 105 to "0", 225 to "02/12/2026", 416 to "02/11/2026")
        row(14f, 26 to "End Balance", 425 to "Starting Balance")
        row(14f, 85 to "35.00", 220 to "0.00", 343 to "0.00", 484 to "35.00")
    }

    /** Some page of numbers and dates that is no statement. */
    fun somethingElse(): StatementPages = sheet {
        row(20f, 26 to "Delivery note")
        row(14f, 26 to "Order date 01/11/2026", 300 to "12.00")
        row(14f, 26 to "Thank you")
    }
}
