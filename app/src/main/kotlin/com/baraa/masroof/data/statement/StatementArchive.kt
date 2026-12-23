package com.baraa.masroof.data.statement

import com.baraa.masroof.application.statement.PickedStatement
import com.baraa.masroof.application.statement.RefusedStatement
import com.baraa.masroof.application.statement.StatementUnpacker
import com.baraa.masroof.application.statement.UnpackedStatements
import com.baraa.masroof.domain.statement.StatementRejection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * One ZIP holding several statements. It stays in memory as it came, nothing of it is written anywhere, and each file is
 * inflated alone while it is read, so a broken one is lost alone. A file never gives more than the size the ZIP states for
 * it, and those sizes are bounded before anything is inflated. Names are only shown: no path is ever made of one.
 */
class StatementArchive(private val limits: Limits = Limits()) : StatementUnpacker {
    data class Limits(val archiveBytes: Int = 40 * MB, val files: Int = 60, val fileBytes: Int = 25 * MB, val totalBytes: Long = 100L * MB)

    override fun unpack(name: String, open: () -> InputStream?): UnpackedStatements? {
        val zip = (open() ?: return null).use { stream ->
            val head = ByteArray(SIGNATURE)
            var read = 0
            while (read < SIGNATURE) read += stream.read(head, read, SIGNATURE - read).takeIf { it > 0 } ?: break
            if (read < SIGNATURE || le(head).getInt(0) !in setOf(LOCAL, END)) return null
            val out = ByteArrayOutputStream().apply { write(head) }
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                if (out.size() + n > limits.archiveBytes) return refused(name, StatementRejection.ARCHIVE_TOO_BIG)
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val entries = try { directory(zip) } catch (_: IndexOutOfBoundsException) { null } ?: return refused(name, StatementRejection.UNREADABLE)
        // What a phone or a computer adds beside the files is nobody's statement.
        val files = entries.filterNot { it.path.endsWith("/") || it.path.startsWith("__MACOSX/") || it.shown.startsWith(".") }
        if (files.size > limits.files || files.sumOf { it.size } > limits.totalBytes) return refused(name, StatementRejection.ARCHIVE_TOO_BIG)
        if (files.isNotEmpty() && files.all { it.encrypted }) return refused(name, StatementRejection.ENCRYPTED)
        val kept = mutableListOf<PickedStatement>()
        val left = mutableListOf<RefusedStatement>()
        var foreign = 0
        for (file in files) {
            fun leave(why: StatementRejection) { left += RefusedStatement(file.shown, why, null) }
            when {
                file.unsafe -> leave(StatementRejection.ARCHIVE_UNSAFE_NAME)
                file.encrypted -> leave(StatementRejection.ENCRYPTED)
                file.size > limits.fileBytes -> leave(StatementRejection.OVERSIZED)
                else -> {
                    val head = try { String(inflate(zip, file, HEAD), Charsets.ISO_8859_1) } catch (_: IOException) { null }
                    when {
                        head != null && head.startsWith("PK") -> leave(StatementRejection.ARCHIVE_NESTED)
                        head == null || StatementFiles.isDocument(head) || TABLES.any { file.shown.endsWith(it, ignoreCase = true) } ->
                            kept += PickedStatement(file.shown) { ByteArrayInputStream(inflate(zip, file, null)) }
                        else -> { foreign++; leave(StatementRejection.UNRECOGNIZED) }
                    }
                }
            }
        }
        // An office document is a ZIP too: its parts are not a list of files to complain about.
        if (kept.isEmpty() && left.size == foreign) return refused(name, StatementRejection.ARCHIVE_EMPTY)
        return UnpackedStatements(kept, left)
    }

    private fun refused(name: String, why: StatementRejection) = UnpackedStatements(emptyList(), listOf(RefusedStatement(name, why, null)))

    private class Entry(val path: String, val encrypted: Boolean, val method: Int, val crc: Long, val packed: Long, val size: Long, val at: Long) {
        val shown = path.replace('\\', '/').substringAfterLast('/')
        /** A folder is fine; a way out of it, or a place on the phone, is a name made to do harm. */
        val unsafe = path.startsWith("/") || '\\' in path || ':' in path || path.any { it.code < SPACE } || path.split('/').any { it == ".." }
    }

    /** The ZIP's own list of its files; null when it has none that can be followed. */
    private fun directory(zip: ByteArray): List<Entry>? {
        val bytes = le(zip)
        val end = (zip.size - END_SIZE downTo maxOf(0, zip.size - END_SIZE - MAX_COMMENT)).firstOrNull { bytes.getInt(it) == END } ?: return null
        val count = bytes.getShort(end + 10).toInt() and 0xFFFF
        var at = bytes.getInt(end + 16).unsigned()
        val found = mutableListOf<Entry>()
        repeat(count) {
            if (at + CENTRAL_SIZE > end) return null
            val here = at.toInt()
            if (bytes.getInt(here) != CENTRAL) return null
            fun short(offset: Int) = bytes.getShort(here + offset).toInt() and 0xFFFF
            fun int(offset: Int) = bytes.getInt(here + offset).unsigned()
            val name = short(28)
            if (at + CENTRAL_SIZE + name > end) return null
            found += Entry(String(zip, here + CENTRAL_SIZE, name, Charsets.UTF_8), short(8) and 1 != 0, short(10), int(16), int(20), int(24), int(42))
            at += CENTRAL_SIZE + name + short(30) + short(32)
        }
        return found
    }

    /** The bytes of [entry], or only the first [only] of them. Anything but exactly what the ZIP says of it is an error. */
    private fun inflate(zip: ByteArray, entry: Entry, only: Int?): ByteArray {
        val bytes = le(zip)
        if (entry.at + LOCAL_SIZE > zip.size || bytes.getInt(entry.at.toInt()) != LOCAL) throw IOException("No such file in the archive")
        val header = entry.at.toInt()
        val from = entry.at + LOCAL_SIZE + (bytes.getShort(header + 26).toInt() and 0xFFFF) + (bytes.getShort(header + 28).toInt() and 0xFFFF)
        if (from + entry.packed > zip.size) throw IOException("The file is cut short")
        val wanted = minOf(entry.size, (only ?: Int.MAX_VALUE).toLong()).toInt()
        val data = when (entry.method) {
            STORED -> if (entry.packed != entry.size) throw IOException("The file is not the size it states") else zip.copyOfRange(from.toInt(), from.toInt() + wanted)
            DEFLATED -> {
                val inflater = Inflater(true)
                try {
                    inflater.setInput(zip, from.toInt(), entry.packed.toInt())
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(BUFFER)
                    // One byte past what is wanted tells that there is more than the ZIP states.
                    while (!inflater.finished() && out.size() <= wanted) {
                        val n = inflater.inflate(buffer, 0, minOf(buffer.size, wanted + 1 - out.size()))
                        if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                        out.write(buffer, 0, n)
                    }
                    if (only == null && out.size() != wanted) throw IOException("The file is not the size it states")
                    out.toByteArray()
                } catch (e: DataFormatException) {
                    throw IOException(e)
                } finally {
                    inflater.end()
                }
            }
            else -> throw IOException("A way of packing that is not known here")
        }
        if (only == null && CRC32().apply { update(data) }.value != entry.crc) throw IOException("The file is damaged")
        return data
    }

    private companion object {
        const val MB = 1024 * 1024
        const val SIGNATURE = 4
        const val BUFFER = 16 * 1024
        const val HEAD = 12
        const val SPACE = 32
        const val STORED = 0
        const val DEFLATED = 8
        const val LOCAL = 0x04034b50
        const val CENTRAL = 0x02014b50
        const val END = 0x06054b50
        const val LOCAL_SIZE = 30
        const val CENTRAL_SIZE = 46
        const val END_SIZE = 22
        const val MAX_COMMENT = 65_535
        val TABLES = listOf(".csv", ".txt")

        fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun Int.unsigned(): Long = toLong() and 0xFFFFFFFFL
    }
}
