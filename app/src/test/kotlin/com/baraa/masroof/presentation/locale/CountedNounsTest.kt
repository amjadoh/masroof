package com.baraa.masroof.presentation.locale

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Arabic has six forms for a counted noun, so a plain string that puts one noun after a number is wrong for most numbers
 * ("2 حركة"). A sentence like that is a plural, or says the noun first: "الحركات: 2".
 */
class CountedNounsTest {
    /** Words after a number that do not count anything. */
    private val notCounted = setOf("من", "د", "س", "قبل", "بعدها", "تحتاجك", "تنتظر", "كإصدار", "أخرى")

    @Test
    fun noPlainSentencePutsANounAfterItsNumber() {
        val string = Regex("""<string name="([^"]+)"[^>]*>([^<]*)</string>""")
        val counted = Regex("""%(?:\d\$)?d (\p{IsArabic}+)""")
        val files = File("src/main/res/values").listFiles().orEmpty().filter { it.extension == "xml" }
        assertEquals("the Arabic strings were found", true, files.size > 10)
        val wrong = files.flatMap { file ->
            string.findAll(file.readText()).filter { found -> counted.findAll(found.groupValues[2]).any { it.groupValues[1] !in notCounted } }
                .map { it.groupValues[1] }
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
