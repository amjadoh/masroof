package com.baraa.masroof.data.statement

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/** The text of a PDF with the place of every word. Latin words and numbers are split at their spaces; Arabic text stays as the reader orders it. */
internal object StatementPdfText {
    fun read(document: PDDocument, byPosition: Boolean): StatementPages {
        val pages = List(document.numberOfPages) { ArrayList<StatementWord>() }
        object : PDFTextStripper() {
            init { sortByPosition = byPosition }

            override fun writeString(text: String, positions: MutableList<TextPosition>) {
                if (text.isBlank() || positions.isEmpty()) return
                val page = pages[currentPageNo - 1]
                if (text.any { it.code in ARABIC || it.code in FORMS_A || it.code in FORMS_B }) {
                    page += StatementWord(text.trim(), positions.minOf { it.xDirAdj }, positions.maxOf { it.xDirAdj + it.widthDirAdj }, positions.first().yDirAdj)
                    return
                }
                var word = StringBuilder()
                var from = 0f
                var to = 0f
                fun close(y: Float) {
                    if (word.isNotEmpty()) page += StatementWord(word.toString(), from, to, y)
                    word = StringBuilder()
                }
                for (position in positions) {
                    val letters = position.unicode.orEmpty()
                    if (letters.isBlank()) { close(position.yDirAdj); continue }
                    if (word.isEmpty()) from = position.xDirAdj
                    word.append(letters)
                    to = position.xDirAdj + position.widthDirAdj
                }
                close(positions.last().yDirAdj)
            }
        }.getText(document)
        return StatementPages(pages)
    }

    private val ARABIC = 0x0600..0x06ff
    private val FORMS_A = 0xfb50..0xfdff
    private val FORMS_B = 0xfe70..0xfeff
}
