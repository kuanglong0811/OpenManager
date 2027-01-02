/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import org.json.JSONArray
import org.json.JSONObject

/** A song, album, artist or playlist, as a row or a card shows it. */
internal class Item(
    val kind: Kind,
    /** Of the song, or of the page that it opens. */
    val id: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val artist: String? = null,
    val album: String? = null,
    val durationS: Int = 0,
    /** The artist has a page, so it is one for sure. */
    val hasArtist: Boolean = false
) {
    enum class Kind { SONG, ALBUM, ARTIST, PLAYLIST }
}

/** Some items under a title. [isQuick]: the quick picks, the songs that each start a radio. */
internal class Shelf(val title: String, val items: List<Item>, val isQuick: Boolean = false) {
    val isSongs: Boolean get() = items.isNotEmpty() && items.all { it.kind == Item.Kind.SONG }
}

/** One page of the home, of a search, or of an album, artist or playlist. */
internal class Page(
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val shelves: List<Shelf>,
    val next: String?
) {
    val songs: List<Item> get() = shelves.flatMap { it.items }.filter { it.kind == Item.Kind.SONG }
}

/**
 * Reads the answers of YouTube Music. What to look for was learnt from Prism (GPL-3.0,
 * https://github.com/Yigder/Prism), innertube/Parser.kt; this one goes over each answer once.
 */
internal object YouTubeParser {
    private const val RADIO = "RDAMVM"
    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})""")
    private val SIZE = Regex("""=w\d+-h\d+""")

    fun page(answer: JSONObject): Page {
        val shelves = ArrayList<Shelf>()
        var header: JSONObject? = null
        var cover: String? = null
        var next: String? = null
        visit(answer) { key, node ->
            when (key) {
                "musicCarouselShelfRenderer" -> {
                    shelf(text(node.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")?.opt("title")), node.optJSONArray("contents"))?.let { shelves += it }
                    false
                }
                "musicShelfRenderer", "musicPlaylistShelfRenderer", "musicShelfContinuation", "musicPlaylistShelfContinuation" -> {
                    shelf(text(node.opt("title")), node.optJSONArray("contents"))?.let { shelves += it }
                    next = continuation(node) ?: next
                    false
                }
                "gridRenderer", "gridContinuation" -> {
                    shelf(text(node.optJSONObject("header")?.optJSONObject("gridHeaderRenderer")?.opt("title")), node.optJSONArray("items"))?.let { shelves += it }
                    next = continuation(node) ?: next
                    false
                }
                "appendContinuationItemsAction" -> {
                    shelf("", node.optJSONArray("continuationItems"))?.let { shelves += it }
                    next = token(node.optJSONArray("continuationItems")) ?: next
                    false
                }
                "musicResponsiveHeaderRenderer", "musicImmersiveHeaderRenderer", "musicDetailHeaderRenderer", "musicVisualHeaderRenderer" -> {
                    if (header == null) header = node
                    if (cover == null) cover = cover(node)
                    false
                }
                "sectionListRenderer", "sectionListContinuation" -> {
                    next = continuation(node) ?: next
                    true
                }
                else -> true
            }
        }
        val title = text(header?.opt("title"))
        // The songs of an album do not say what is the same for all: it is only above them.
        val artist = split(header?.optJSONObject("straplineTextOne")).joinToString(", ") { it.text }
        val whole = if (artist.isEmpty()) shelves else shelves.map { shelf ->
            if (shelf.items.none { it.kind == Item.Kind.SONG && it.coverUrl == null }) shelf else Shelf(shelf.title, shelf.items.map {
                if (it.kind != Item.Kind.SONG || it.coverUrl != null) it else ofAlbum(it, title, artist, cover)
            }, shelf.isQuick)
        }
        return Page(title, subtitleOf(header), cover, whole, next)
    }

    private fun ofAlbum(song: Item, album: String, albumArtist: String, coverUrl: String?): Item {
        // Without an artist, what was taken for one is how many times it was played.
        val artist = if (song.hasArtist) song.artist else albumArtist
        return Item(song.kind, song.id, song.title, artist.orEmpty(), coverUrl, artist, album, song.durationS)
    }

    /** What goes on after a song: the queue of its radio. */
    fun queue(answer: JSONObject): List<Item> {
        val items = ArrayList<Item>()
        visit(answer) { key, node ->
            if (key == "playlistPanelVideoRenderer") {
                val id = node.optString("videoId")
                val byline = split(node.optJSONObject("longBylineText"))
                if (id.isNotEmpty()) items += song(id, text(node.opt("title")), byline, cover(node), seconds(text(node.opt("lengthText"))))
                false
            } else {
                true
            }
        }
        return items.distinctBy { it.id }
    }

    /** Whether the answer is for somebody, or null if it does not say. */
    fun isSignedIn(answer: JSONObject): Boolean? {
        val all = answer.optJSONObject("responseContext")?.optJSONArray("serviceTrackingParams") ?: return null
        for (i in 0 until all.length()) {
            val params = all.optJSONObject(i)?.optJSONArray("params") ?: continue
            for (j in 0 until params.length()) {
                val param = params.optJSONObject(j) ?: continue
                if (param.optString("key") == "logged_in") return param.optString("value") == "1"
            }
        }
        return null
    }

    fun accountName(answer: JSONObject): String? {
        var name: String? = null
        visit(answer) { key, node ->
            if (key == "activeAccountHeaderRenderer") name = text(node.opt("accountName")).ifEmpty { null }
            name == null
        }
        return name
    }

    fun suggestions(answer: JSONObject): List<String> {
        val texts = ArrayList<String>()
        visit(answer) { key, node ->
            if (key == "searchSuggestionRenderer") texts += text(node.opt("suggestion"))
            key != "searchSuggestionRenderer"
        }
        return texts.filter { it.isNotBlank() }
    }

    private fun shelf(title: String, contents: JSONArray?): Shelf? {
        if (contents == null) return null
        val items = ArrayList<Item>(contents.length())
        var radios = 0
        for (i in 0 until contents.length()) {
            val content = contents.optJSONObject(i) ?: continue
            val row = content.optJSONObject("musicResponsiveListItemRenderer")
            val item = if (row != null) row(row) else content.optJSONObject("musicTwoRowItemRenderer")?.let { card(it) }
            if (item == null) continue
            items += item
            if (row != null && item.kind == Item.Kind.SONG && watch(row)?.optString("playlistId") == RADIO + item.id) radios++
        }
        return if (items.isEmpty()) null else Shelf(title, items, radios * 2 > items.size)
    }

    private fun row(row: JSONObject): Item? {
        val columns = row.optJSONArray("flexColumns") ?: return null
        val texts = (0 until columns.length()).map {
            columns.optJSONObject(it)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
        }
        val title = text(texts.firstOrNull())
        if (title.isEmpty()) return null
        val id = row.optJSONObject("playlistItemData")?.optString("videoId").orEmpty().ifEmpty { watch(row)?.optString("videoId").orEmpty() }
        val parts = texts.drop(1).flatMap { split(it) }
        if (id.isNotEmpty()) {
            val fixed = row.optJSONArray("fixedColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
            return song(id, title, parts, cover(row), seconds(text(fixed?.opt("text"))))
        }
        // It opens a page. A song without an id cannot be played here.
        val browse = row.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: return null
        return open(browse, title, parts.joinToString(" · ") { it.text }, cover(row))
    }

    private fun card(card: JSONObject): Item? {
        val title = text(card.opt("title"))
        val parts = split(card.optJSONObject("subtitle"))
        val endpoint = card.optJSONObject("navigationEndpoint") ?: return null
        val id = endpoint.optJSONObject("watchEndpoint")?.optString("videoId").orEmpty()
        if (id.isNotEmpty()) return song(id, title, parts, cover(card), 0)
        return open(endpoint.optJSONObject("browseEndpoint") ?: return null, title, text(card.opt("subtitle")), cover(card))
    }

    private fun open(browse: JSONObject, title: String, subtitle: String, coverUrl: String?): Item? {
        val kind = when (pageType(browse)) {
            "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK" -> Item.Kind.ALBUM
            "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" -> Item.Kind.ARTIST
            "MUSIC_PAGE_TYPE_PLAYLIST" -> Item.Kind.PLAYLIST
            else -> return null
        }
        return Item(kind, browse.optString("browseId"), title, subtitle, coverUrl)
    }

    private class Part(val text: String, val pageType: String?)

    private fun song(id: String, title: String, parts: List<Part>, coverUrl: String?, durationS: Int): Item {
        val artists = parts.filter { it.pageType == "MUSIC_PAGE_TYPE_ARTIST" || it.pageType == "MUSIC_PAGE_TYPE_USER_CHANNEL" }
        val times = parts.mapNotNull { seconds(it.text).takeIf { s -> s > 0 } }
        // An artist without a page is the first text that is not something else.
        val artist = artists.joinToString(", ") { it.text }
            .ifEmpty { parts.firstOrNull { it.pageType == null && seconds(it.text) == 0 }?.text.orEmpty() }
        val album = parts.firstOrNull { it.pageType == "MUSIC_PAGE_TYPE_ALBUM" }?.text
        val duration = if (durationS > 0) durationS else times.lastOrNull() ?: 0
        return Item(Item.Kind.SONG, id, title, artist, coverUrl, artist.ifEmpty { null }, album, duration, artists.isNotEmpty())
    }

    /** The texts between the dots. */
    private fun split(text: JSONObject?): List<Part> {
        val runs = text?.optJSONArray("runs") ?: return emptyList()
        return (0 until runs.length()).mapNotNull { i ->
            val run = runs.optJSONObject(i) ?: return@mapNotNull null
            val value = run.optString("text").trim()
            if (value.isEmpty() || value == "•" || value == "&" || value == ",") return@mapNotNull null
            Part(value, run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.let { pageType(it) })
        }
    }

    private fun pageType(browse: JSONObject): String? = browse.optJSONObject("browseEndpointContextSupportedConfigs")
        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType")

    private fun watch(row: JSONObject): JSONObject? {
        val play = row.optJSONObject("overlay")?.optJSONObject("musicItemThumbnailOverlayRenderer")?.optJSONObject("content")
            ?.optJSONObject("musicPlayButtonRenderer")?.optJSONObject("playNavigationEndpoint")?.optJSONObject("watchEndpoint")
        if (play != null) return play
        return row.optJSONArray("flexColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")
    }

    /** In the size that is drawn: the server makes it, and nothing bigger is downloaded. */
    fun sized(url: String, px: Int): String = SIZE.replace(url, "=w$px-h$px")

    private fun cover(node: JSONObject): String? {
        var best: JSONArray? = null
        visit(node) { key, child ->
            if (key == "thumbnail" && best == null) best = child.optJSONArray("thumbnails")
            best == null
        }
        return best?.optJSONObject(best!!.length() - 1)?.optString("url")?.takeIf { it.startsWith("https://") }
    }

    private fun subtitleOf(header: JSONObject?): String {
        if (header == null) return ""
        return listOf(text(header.opt("straplineTextOne")), text(header.opt("subtitle")), text(header.opt("secondSubtitle")))
            .filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun continuation(node: JSONObject): String? {
        val data = node.optJSONArray("continuations")?.optJSONObject(0)
        return data?.optJSONObject("nextContinuationData")?.optString("continuation")
            ?: token(node.optJSONArray("contents"))
    }

    private fun token(contents: JSONArray?): String? =
        contents?.optJSONObject(contents.length() - 1)?.optJSONObject("continuationItemRenderer")?.optJSONObject("continuationEndpoint")
            ?.optJSONObject("continuationCommand")?.optString("token")

    fun seconds(text: String): Int {
        val (hours, minutes, seconds) = TIME.matchEntire(text)?.destructured ?: return 0
        return (hours.toIntOrNull() ?: 0) * 3600 + minutes.toInt() * 60 + seconds.toInt()
    }

    private fun text(value: Any?): String {
        val runs = (value as? JSONObject)?.optJSONArray("runs") ?: return (value as? JSONObject)?.optString("simpleText").orEmpty()
        val out = StringBuilder()
        for (i in 0 until runs.length()) out.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        return out.toString().trim()
    }

    /** Each object below [node] with its name; what [onObject] says no to is not gone into. */
    private fun visit(node: Any?, onObject: (String, JSONObject) -> Boolean) {
        when (node) {
            is JSONObject -> for (key in node.keys()) {
                val child = node.opt(key)
                if (child !is JSONObject || onObject(key, child)) visit(child, onObject)
            }
            is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), onObject)
        }
    }
}
