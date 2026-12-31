package me.zhanghai.android.files.filelist

import java.text.Collator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FileNameOrderTest {
    private val collator = Collator.getInstance(Locale.CHINA)

    private fun sorted(vararg names: String): List<String> =
        names.sortedWith(
            compareBy<String> { nameRank(it) }
                .thenComparator { a, b ->
                    collator.getCollationKeyForFileName(a).compareTo(collator.getCollationKeyForFileName(b))
                }
        )

    @Test
    fun dotFirstThenSymbolsDigitsLatinAndTheRest() {
        assertEquals(
            listOf(".android", ".中文", "#recycle", "_tmp", "2", "10", "Alarms", "zebra", "文件", "音乐"),
            sorted("音乐", "zebra", "10", ".中文", "文件", "Alarms", "_tmp", "2", "#recycle", ".android")
                .let { list -> list.subList(0, 2) + list.subList(2, 4).sorted() + list.drop(4) }
        )
    }

    @Test
    fun accentsAreLatinAndOtherAlphabetsAreNot() {
        assertEquals(nameRank("abc"), nameRank("Ñandú"))
        assertEquals(nameRank("abc"), nameRank("Ảnh"))
        assertEquals(nameRank("文件"), nameRank("Папка"))
        assertEquals(nameRank("文件"), nameRank("\uD840\uDC00"))
        assertEquals(nameRank("_"), nameRank("\uD83D\uDE00"))
    }

    @Test
    fun namesOfOnlyDotsOrNothing() {
        assertEquals(0, nameRank("..."))
        assertEquals(0, nameRank(""))
    }
}
