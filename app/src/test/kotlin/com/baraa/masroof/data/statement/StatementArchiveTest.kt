package com.baraa.masroof.data.statement

import com.baraa.masroof.application.statement.UnpackedStatements
import com.baraa.masroof.domain.statement.StatementRejection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One ZIP with several statements, and the ones made to do harm. Every file is invented. */
class StatementArchiveTest {
    private val pdf = "%PDF-1.4 invented".toByteArray()
    private val table = "# masroof-statement-v1\n".toByteArray()

    @Test fun aZipGivesItsFilesWithTheirOwnNamesAndSkipsWhatAComputerAdds() {
        val zip = zip("كشوف/bank one.pdf" to pdf, "كشوف/table.csv" to table, "كشوف/" to ByteArray(0), "__MACOSX/كشوف/._bank one.pdf" to pdf, ".DS_Store" to pdf)
        val inside = unpack(zip)
        assertEquals(listOf("bank one.pdf", "table.csv"), inside.files.map { it.readName() })
        assertTrue(inside.refused.isEmpty())
        assertArrayEquals(pdf, inside.files[0].open()!!.readBytes())
        // Read again, as for an account that is added with its statement.
        assertArrayEquals(table, inside.files[1].open()!!.readBytes())
        assertArrayEquals(table, inside.files[1].open()!!.readBytes())
    }

    @Test fun aStoredFileIsReadToo() {
        val zip = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("a.pdf").apply { method = ZipEntry.STORED; size = pdf.size.toLong(); compressedSize = size; crc = CRC32().apply { update(pdf) }.value })
            z.write(pdf)
        } }.toByteArray()
        assertArrayEquals(pdf, unpack(zip).files.single().open()!!.readBytes())
    }

    @Test fun aFileByItselfIsNoArchive() {
        assertNull(StatementArchive().unpack("a.pdf") { pdf.inputStream() })
        assertNull(StatementArchive().unpack("a.csv") { ByteArray(2).inputStream() })
        assertNull(StatementArchive().unpack("gone") { null })
    }

    @Test fun aBombIsRefusedBeforeItIsOpenedAndOneThatLiesGivesNoMoreThanItSays() {
        val limits = StatementArchive.Limits(archiveBytes = 100_000, files = 3, fileBytes = 50_000, totalBytes = 120_000)
        fun unpack(zip: ByteArray) = requireNotNull(StatementArchive(limits).unpack("all.zip") { zip.inputStream() })
        fun zeros(size: Int) = pdf + ByteArray(size)
        // One file too large is left alone; together too large, or too many, and the ZIP is refused.
        unpack(zip("big.pdf" to zeros(60_000), "good.pdf" to pdf)).let { inside ->
            assertEquals(listOf("good.pdf"), inside.files.map { it.readName() })
            assertEquals(listOf("big.pdf" to StatementRejection.OVERSIZED), inside.refused.map { it.name to it.reason })
        }
        val whole = listOf("all.zip" to StatementRejection.ARCHIVE_TOO_BIG)
        assertEquals(whole, unpack(zip("a.pdf" to zeros(49_000), "b.pdf" to zeros(49_000), "c.pdf" to zeros(49_000))).refused.map { it.name to it.reason })
        assertEquals(whole, unpack(zip("a.pdf" to pdf, "b.pdf" to pdf, "c.pdf" to pdf, "d.pdf" to pdf)).refused.map { it.name to it.reason })
        val random = java.util.Random(7)
        assertEquals(whole, unpack(zip("a.pdf" to ByteArray(110_000).also(random::nextBytes))).refused.map { it.name to it.reason })
        // It says a hundred bytes and holds forty thousand.
        val liar = zip("liar.pdf" to zeros(40_000), "good.pdf" to pdf).also { bytes -> le(bytes).putInt(central(bytes) + 24, 100) }
        val inside = unpack(liar)
        assertThrowsIo { inside.files.first { it.readName() == "liar.pdf" }.open() }
        assertArrayEquals(pdf, inside.files.first { it.readName() == "good.pdf" }.open()!!.readBytes())
    }

    @Test fun aNameThatPointsOutsideAndAZipInsideAreLeftOut() {
        val inside = unpack(zip("../../databases/masroof.db.pdf" to pdf, "/sdcard/a.pdf" to pdf, "..\\b.pdf" to pdf, "inner.zip" to zip("x.pdf" to pdf), "hidden.pdf" to zip("y.pdf" to pdf), "good.pdf" to pdf))
        assertEquals(listOf("good.pdf"), inside.files.map { it.readName() })
        assertEquals(listOf("masroof.db.pdf", "a.pdf", "b.pdf").map { it to StatementRejection.ARCHIVE_UNSAFE_NAME } +
            listOf("inner.zip", "hidden.pdf").map { it to StatementRejection.ARCHIVE_NESTED }, inside.refused.map { it.name to it.reason })
    }

    @Test fun aLockedZipSaysSoAndOneWithNoStatementsToo() {
        val locked = zip("a.pdf" to pdf).also { bytes -> le(bytes).putShort(central(bytes) + 8, 1) }
        assertEquals(listOf("all.zip" to StatementRejection.ENCRYPTED), unpack(locked).refused.map { it.name to it.reason })
        val document = zip("[Content_Types].xml" to "<x/>".toByteArray(), "word/document.xml" to "<x/>".toByteArray())
        assertEquals(listOf(StatementRejection.ARCHIVE_EMPTY), unpack(document).refused.map { it.reason })
        assertEquals(listOf(StatementRejection.ARCHIVE_EMPTY), unpack(zip()).refused.map { it.reason })
        val cut = zip("a.pdf" to pdf).let { it.copyOf(it.size - 30) }
        assertEquals(listOf(StatementRejection.UNREADABLE), unpack(cut).refused.map { it.reason })
    }

    @Test fun oneDamagedFileIsLostAlone() {
        val noise = ByteArray(5_000).also(java.util.Random(3)::nextBytes)
        val zip = zip("damaged.pdf" to pdf + noise, "good.pdf" to pdf)
        for (i in 2_000..2_050) zip[i] = (zip[i] + 1).toByte()
        val inside = unpack(zip)
        assertThrowsIo { inside.files[0].open() }
        assertArrayEquals(pdf, inside.files[1].open()!!.readBytes())
    }

    private fun unpack(zip: ByteArray): UnpackedStatements = requireNotNull(StatementArchive().unpack("all.zip") { zip.inputStream() })

    private fun assertThrowsIo(work: () -> Unit) = assertTrue(runCatching(work).exceptionOrNull() is IOException)

    private fun le(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    /** Where the ZIP's list of files begins. */
    private fun central(bytes: ByteArray) = le(bytes).getInt(bytes.size - 22 + 16)

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((name, bytes) in files) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()
}
