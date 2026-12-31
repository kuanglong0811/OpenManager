/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.file.FileItem
import kotlin.math.sign

@Parcelize
data class FileSortOptions(
    val by: By,
    val order: Order,
    val isDirectoriesFirst: Boolean
) : Parcelable {
    /** @param symbolsAndLatinFirst see [nameRank] */
    fun createComparator(symbolsAndLatinFirst: Boolean = false): Comparator<FileItem> {
        val sortBy = by
        val descending = order == Order.DESCENDING
        val dirsFirst = isDirectoriesFirst
        return Comparator { a, b ->
            if (dirsFirst) {
                val aDir = a.attributes.isDirectory
                val bDir = b.attributes.isDirectory
                if (aDir != bDir) {
                    return@Comparator if (aDir) -1 else 1
                }
            }
            var cmp = when (sortBy) {
                By.NAME -> 0
                By.TYPE -> String.CASE_INSENSITIVE_ORDER.compare(a.extension, b.extension)
                By.SIZE -> a.attributes.size().compareTo(b.attributes.size())
                By.LAST_MODIFIED -> a.attributes.lastModifiedTime().compareTo(b.attributes.lastModifiedTime())
            }
            if (cmp == 0) {
                val aName = a.name
                val bName = b.name
                if (symbolsAndLatinFirst) {
                    cmp = nameRank(aName).compareTo(nameRank(bName))
                    if (cmp == 0) cmp = a.nameCollationKey.compareTo(b.nameCollationKey)
                    return@Comparator if (descending) -cmp.sign else cmp
                }
                val aUnimportant = aName.isNotEmpty() && (aName[0] == '.' || aName[0] == '#')
                val bUnimportant = bName.isNotEmpty() && (bName[0] == '.' || bName[0] == '#')
                if (aUnimportant != bUnimportant) {
                    cmp = if (aUnimportant) 1 else -1
                } else {
                    cmp = a.nameCollationKey.compareTo(b.nameCollationKey)
                }
            }
            if (descending) {
                when {
                    cmp > 0 -> -1
                    cmp < 0 -> 1
                    else -> 0
                }
            } else {
                cmp
            }
        }
    }

    enum class By {
        NAME,
        TYPE,
        SIZE,
        LAST_MODIFIED
    }

    enum class Order {
        ASCENDING,
        DESCENDING
    }
}

/**
 * Where a name goes in the order of MT Manager: the ones that begin with a dot, other symbols,
 * digits, Latin letters, and then the rest of the alphabets. Otherwise the names with a dot or # are
 * the last ones, and the language of the phone decides which alphabet goes first: in Chinese, the
 * Chinese names go before A.
 */
internal fun nameRank(name: String): Int {
    val start = name.indexOfFirst { it != '.' }
    if (start == -1) return 0
    val char = name[start]
    val rank = when {
        char in '0'..'9' -> 1
        // Half of a character beyond the first 65536: an emoji or a rare Chinese one.
        char.isSurrogate() -> if (Character.isLetter(name.codePointAt(start))) 3 else 0
        !char.isLetter() -> 0
        char < '\u0250' || char in '\u1E00'..'\u1EFF' -> 2
        else -> 3
    }
    return if (start > 0) rank else NAME_RANKS + rank
}

private const val NAME_RANKS = 4
