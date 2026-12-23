package com.baraa.masroof.data.statement

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementRejection
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** Real PDF files made here from invented statements, through the reader the phone uses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PdfStatementParserTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val own = setOf(QualifiedAccount(Bank("BANK_EMIRATES_NBD"), "4444"))

    @Before fun prepare() = PDFBoxResourceLoader.init(context)

    @Test fun aStatementFileGivesItsMovements() {
        val result = read(file())
        assertTrue("$result", result is StatementParseResult.Accepted)
        val statement = (result as StatementParseResult.Accepted).statement
        assertEquals(listOf("24.43", "1500.00", "1350.00"), statement.entries.map { it.amount.amount.toPlainString() })
        assertEquals("150.00", statement.proof!!.closing.toPlainString())
    }

    @Test fun aFileWithAPasswordAPictureAndABrokenOneSayWhatTheyAre() {
        assertEquals(StatementRejection.ENCRYPTED, reason(file { it.protect(StandardProtectionPolicy("owner", "user", AccessPermission())) }))
        assertEquals(StatementRejection.IMAGE_ONLY, reason(PDDocument().use { document -> document.addPage(PDPage()); bytes(document) }))
        assertEquals(StatementRejection.UNREADABLE, reason("%PDF-1.4 broken".toByteArray()))
        val files = StatementFiles(PdfStatementParser(context), CanonicalCsvStatementParser())
        val picture = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0, 0)
        assertEquals(StatementRejection.IMAGE_ONLY, (files.read(picture.inputStream(), own) as StatementParseResult.Rejected).reason)
    }

    /** Forty-five full pages, as long as half a year of a busy account. */
    @Test fun aLongFileIsReadWithinItsTimeAndMemory() {
        val pages = 45
        val perPage = 28
        val bytes = PDDocument().use { document ->
            var balance = 100_000_00L
            for (page in 0 until pages) write(document, buildList {
                if (page == 0) { add(Triple(50, 20f, "IBAN SA0095000000000000004444")) }
                for (i in 0 until perPage) {
                    val day = 1 + page * perPage + i
                    val date = java.time.LocalDate.of(2026, 1, 1).plusDays(day / 8L)
                    val y = 60f + i * 24f
                    balance -= 1_25
                    add(Triple(60, y, date.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))))
                    add(Triple(140, y, "TEST SHOP NUMBER"))
                    add(Triple(330, y, "-1.25"))
                    add(Triple(470, y, "%d.%02d".format(java.util.Locale.ROOT, balance / 100, balance % 100)))
                }
            })
            bytes(document)
        }
        System.gc()
        val before = Runtime.getRuntime().run { totalMemory() - freeMemory() }
        val started = System.nanoTime()
        val result = read(bytes)
        val seconds = (System.nanoTime() - started) / 1_000_000_000.0
        val used = (Runtime.getRuntime().run { totalMemory() - freeMemory() } - before) / 1_048_576
        println("statement: ${pages} pages, ${bytes.size / 1024} KB, $seconds s, $used MB")
        assertTrue("$result", result is StatementParseResult.Accepted)
        assertEquals(pages * perPage, (result as StatementParseResult.Accepted).statement.entries.size)
        assertTrue("took $seconds s", seconds < 30)
    }

    private fun read(bytes: ByteArray) = PdfStatementParser(context).parse(bytes.inputStream(), own)

    private fun reason(bytes: ByteArray) = (read(bytes) as StatementParseResult.Rejected).reason

    private fun file(change: (PDDocument) -> Unit = {}): ByteArray = PDDocument().use { document ->
        for (words in InventedStatements.emirates().pages) write(document, words.map { Triple(it.x.toInt(), it.y, it.text) })
        change(document)
        bytes(document)
    }

    private fun write(document: PDDocument, texts: List<Triple<Int, Float, String>>) {
        val page = PDPage(PDRectangle.A4)
        document.addPage(page)
        PDPageContentStream(document, page).use { stream ->
            for ((x, y, text) in texts) {
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 8f)
                stream.newLineAtOffset(x.toFloat(), page.mediaBox.height - y)
                stream.showText(text)
                stream.endText()
            }
        }
    }

    private fun bytes(document: PDDocument) = ByteArrayOutputStream().also(document::save).toByteArray()
}
