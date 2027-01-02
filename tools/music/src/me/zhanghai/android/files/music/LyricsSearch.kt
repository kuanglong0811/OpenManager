/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Lyrics from LRCLIB (https://lrclib.net), which is free and open, also without times. */
internal object LyricsSearch {
    private const val BASE = "https://lrclib.net/api"
    private val HEADERS = mapOf("User-Agent" to "OpenManager (https://github.com/uamo11/OpenManager)")

    /** "(Official Video)", "[Remastered 2011]", "- 2009 Remaster", "(feat. …)": not in the name of the song. */
    private val EXTRA = Regex("""\s*(?:[(\[][^)\]]*\b(?:official|video|audio|lyrics?|remaster(?:ed)?|feat|ft|with|visualizer|hd|hq|4k)\b[^)\]]*[)\]]|\s-\s.*\bremaster(?:ed)?\b.*|\s(?:feat|ft)\.\s.*)""", RegexOption.IGNORE_CASE)
    private val MARKS = Regex("""\p{M}+""")
    private val OTHER = Regex("""[^\p{L}\p{N}]+""")

    fun cleanTitle(title: String): String = title.replace(EXTRA, "").trim().ifEmpty { title }

    fun find(title: String, artist: String?, album: String?, durationS: Int): String? {
        val name = cleanTitle(title)
        // Of several artists, the first is how the song is listed.
        val first = artist?.substringBefore(",")?.substringBefore(" & ")?.trim().orEmpty()
        val query = "track_name=${encode(name)}&artist_name=${encode(first)}"
        if (first.isNotEmpty() && durationS > 0) {
            val exact = request("$BASE/get?$query" + (album?.let { "&album_name=${encode(it)}" } ?: "") + "&duration=$durationS")
                ?.let { JSONObject(it) }
            if (exact != null && fits(exact, name, first, durationS)) textOf(exact)?.let { return it }
        }
        return pick(JSONArray(request("$BASE/search?$query") ?: return null), name, first, durationS)
    }

    /** The one that is this song: with times before those without, and then the closest in length. */
    fun pick(found: JSONArray, title: String, artist: String, durationS: Int): String? =
        (0 until found.length()).mapNotNull { found.optJSONObject(it) }
            .filter { fits(it, title, artist, durationS) && textOf(it) != null }
            .minWithOrNull(compareBy({ synced(it) == null }, { if (durationS > 0) abs(it.optDouble("duration", 0.0) - durationS) else 0.0 }))
            ?.let { textOf(it) }

    private fun fits(found: JSONObject, title: String, artist: String, durationS: Int): Boolean {
        val duration = found.optDouble("duration", 0.0)
        if (durationS > 0 && duration > 0 && abs(duration - durationS) > 6) return false
        val foundTitle = plain(cleanTitle(found.optString("trackName")))
        val wanted = plain(title)
        if (foundTitle != wanted && !foundTitle.contains(wanted) && !wanted.contains(foundTitle)) return false
        val foundArtist = plain(found.optString("artistName"))
        val wantedArtist = plain(artist)
        return wantedArtist.isEmpty() || foundArtist.contains(wantedArtist) || wantedArtist.contains(foundArtist)
    }

    private fun synced(found: JSONObject): String? = text(found, "syncedLyrics")

    private fun textOf(found: JSONObject): String? = synced(found) ?: text(found, "plainLyrics")

    private fun text(found: JSONObject, key: String): String? = if (found.isNull(key)) null else found.optString(key).ifBlank { null }

    /** Without accents, signs or capitals. */
    private fun plain(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").replace(OTHER, "").lowercase(Locale.ROOT)

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    /** Null when it has none. */
    @Throws(IOException::class)
    private fun request(url: String): String? = try {
        YouTube.get(url, HEADERS)
    } catch (e: YouTube.Failure) {
        if (e.code == 404) null else throw e
    }
}
