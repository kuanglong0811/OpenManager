/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import me.zhanghai.android.files.viewer.audio.OnlineMusic
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The answers have the shape of the real ones, with only what is read of them. */
class MusicPluginTest {
    private fun run(text: String, page: String? = null, id: String = "UC1") = if (page == null) """{"text":"$text"}""" else
        """{"text":"$text","navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_$page"}}}}}"""

    private fun thumbnail(url: String) = """"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://a/small"},{"url":"$url"}]}}}"""

    private fun row(id: String, title: String, vararg runs: String, playlist: String = "PL1", time: String? = null, cover: String? = "https://a/b=w120-h120-l90-rj") = """{"musicResponsiveListItemRenderer":{
        ${if (cover != null) thumbnail(cover) + "," else ""}
        "flexColumns":[
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title","navigationEndpoint":{"watchEndpoint":{"videoId":"$id","playlistId":"$playlist"}}}]}}},
          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[${runs.joinToString(""",{"text":" • "},""")}]}}}],
        ${if (time != null) """"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"$time"}]}}}],""" else ""}
        "playlistItemData":{"videoId":"$id"}}}"""

    private fun card(id: String, title: String, page: String) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$title"}]},
        "subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"2013"}]},
        "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_$page"}}}}}}"""

    private fun carousel(title: String, vararg items: String) = """{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":
        {"title":{"runs":[{"text":"$title"}]}}},"contents":[${items.joinToString(",")}]}}"""

    @Test
    fun `a country without YouTube Music is not said`() {
        for (country in listOf("CN", "CU", "IR", "", "419")) assertEquals("US", YouTube.country(country))
        for (country in listOf("US", "ES", "TW", "HK", "RU", "VN")) assertEquals(country, YouTube.country(country))
    }

    @Test
    fun `the quick picks are told from other songs in any language`() {
        val page = YouTubeParser.page(JSONObject("""{"contents":{"sectionListRenderer":{"contents":[
            ${carousel("Tendencias", row("t1", "Uno", run("A", "ARTIST")), row("t2", "Dos", run("B", "ARTIST")))},
            ${carousel("Mixes", row("q1", "One", run("A", "ARTIST"), run("Al", "ALBUM"), playlist = "RDAMVMq1"), row("q2", "Two", run("B", "ARTIST"), playlist = "RDAMVMq2"))},
            ${carousel("Discos", card("MPREb_1", "Disc", "ALBUM"), card("x", "Pod", "PODCAST_SHOW_DETAIL_PAGE"))}
            ],"continuations":[{"nextContinuationData":{"continuation":"more"}}]}}}"""))
        assertEquals(listOf("Tendencias", "Mixes", "Discos"), page.shelves.map { it.title })
        assertEquals(listOf(false, true, false), page.shelves.map { it.isQuick })
        assertEquals("more", page.next)
        val song = page.shelves[1].items[0]
        assertEquals(listOf("q1", "One", "A", "Al"), listOf(song.id, song.title, song.artist, song.album))
        assertEquals("https://a/b=w48-h48-l90-rj", YouTubeParser.sized(song.coverUrl!!, 48))
        // What cannot be opened is not there.
        assertEquals(listOf("Disc"), page.shelves[2].items.map { it.title })
        assertEquals(Item.Kind.ALBUM, page.shelves[2].items[0].kind)
    }

    @Test
    fun `the songs of an album take from it what they do not say`() {
        val page = YouTubeParser.page(JSONObject("""{"contents":{"header":{"musicResponsiveHeaderRenderer":{${thumbnail("https://a/album")},
            "title":{"runs":[{"text":"Disc"}]},"straplineTextOne":{"runs":[${run("Band", "ARTIST")}]}}},
            "musicShelfRenderer":{"contents":[
              ${row("a", "One", run("Guest", "ARTIST"), time = "4:35", cover = null)},
              ${row("b", "Two", run("21 M plays"), time = "1:02:03", cover = null)}]}}}"""))
        assertEquals("Disc", page.title)
        assertEquals(listOf("Guest", "Band"), page.songs.map { it.artist })
        assertEquals(listOf("Band", "Guest"), page.songs.map { it.subtitle }.sorted())
        assertEquals(listOf(275, 3723), page.songs.map { it.durationS })
        assertTrue(page.songs.all { it.album == "Disc" && it.coverUrl == "https://a/album" })
        assertNull(page.next)
    }

    @Test
    fun `the queue of a radio has each song once`() {
        fun video(id: String) = """{"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"T$id"}]},"lengthText":{"runs":[{"text":"3:07"}]},
            "longBylineText":{"runs":[${run("A", "ARTIST")},{"text":" • "},${run("Al", "ALBUM")},{"text":" • "},{"text":"2001"}]}}}"""
        val queue = YouTubeParser.queue(JSONObject("""{"a":{"contents":[${video("1")},${video("2")},${video("1")}]}}"""))
        assertEquals(listOf("1", "2"), queue.map { it.id })
        assertEquals(listOf("A", "Al", 187), listOf(queue[0].artist, queue[0].album, queue[0].durationS))
        assertTrue(YouTubeParser.queue(JSONObject("{}")).isEmpty())
        assertTrue(YouTubeParser.page(JSONObject("""{"error":{"code":1}}""")).shelves.isEmpty())
    }

    @Test
    fun `lyrics are those of this song`() {
        fun lyrics(title: String, artist: String, duration: Int, synced: String?, plain: String?) = JSONObject()
            .put("trackName", title).put("artistName", artist).put("duration", duration)
            .put("syncedLyrics", synced ?: JSONObject.NULL).put("plainLyrics", plain ?: JSONObject.NULL)
        val found = JSONArray(listOf(
            lyrics("Otra", "Queen", 200, "[00:01.00] other", null),
            lyrics("Canción", "Queen", 230, "[00:01.00] a live one", null),
            lyrics("Canción", "Queen", 200, null, "plain"),
            lyrics("CANCION (Remastered 2011)", "Queen & Bowie", 203, "[00:01.00] yes", "plain")
        ))
        assertEquals("[00:01.00] yes", LyricsSearch.pick(found, "Cancion", "queen", 201))
        assertNull(LyricsSearch.pick(found, "Cancion", "Abba", 201))
        assertEquals(listOf("Song", "Song", "Song", "Song (Live)", "(Official Video)"),
            listOf("Song (Official Video)", "Song - 2009 Remaster", "Song [feat. B]", "Song (Live)", "(Official Video)").map(LyricsSearch::cleanTitle))
    }

    @Test
    fun `the library is the same when it is read again`() {
        val store = MusicStore(null)
        val songs = (1..3).map { OnlineMusic.Song("$it", "Title $it", if (it == 2) null else "Artist", null, "https://a/$it") }
        store.set("webVisitor", "v")
        for (song in songs) store.setFavorite(song, true)
        store.setFavorite(songs[0], false)
        for (i in 0 until 250) store.addToHistory(OnlineMusic.Song("h${i % 210}", "H", null, null, null))
        val list = store.createPlaylist("Mine", listOf(songs[0], songs[0]))
        assertEquals(2, store.addToPlaylist(list.id, songs))
        assertEquals(0, store.addToPlaylist(list.id, songs))
        store.removeFromPlaylist(list.id, "2")
        store.renamePlaylist(list.id, "Ours")
        store.isLight = true

        val read = MusicStore(null).apply { read(JSONObject(store.toJson().toString())) }
        assertEquals(listOf("3", "2"), read.favorites().map { it.id })
        assertNull(read.favorites()[1].artist)
        assertEquals(200, read.history().size)
        assertEquals("h39", read.history()[0].id)
        assertEquals("Ours" to listOf("1", "3"), read.playlists().single().let { p -> p.name to p.songs.map { it.id } })
        assertEquals("v", read.get("webVisitor"))
        assertTrue(read.isLight && read.isEndless && read.isFavorite("3"))
        assertFalse(read.isFavorite("1"))
        // Another one does not take the place of one that there was.
        assertEquals(list.id + 1, read.createPlaylist("New", emptyList()).id)
    }

    @Test
    fun `every text is in every language`() {
        for (text in MusicTexts.entries) assertEquals(text.name, MusicTexts.LANGUAGES.size, text.count)
        assertEquals(YouTube.Filter.entries.size, 4)
        assertEquals("1:02:03", MusicAdapter.time(3723))
    }

    @Test
    fun `each tab remembers where it was`() {
        val nav = MusicScreen.Nav()
        val album = MusicScreen.Place.Open(Item(Item.Kind.ALBUM, "MPREb_1", "Disc", "", null))
        nav.push(album)
        nav.select(2)
        assertTrue(nav.select(0) === album)
        // Chosen again, to its start.
        assertTrue(nav.select(0) is MusicScreen.Place.Home)
        nav.select(1)
        assertTrue(nav.pop() is MusicScreen.Place.Home)
        assertNull(nav.pop())
    }

    private fun song(id: String, artist: String? = null) = OnlineMusic.Song(id, "Title $id", artist, null, null)

    @Test
    fun `the weight of a song is the same as adding up each time it was heard`() {
        val day = 86_400_000L
        val heard = Heard(song("a"))
        val times = listOf(0L to 1.0, 3 * day to 0.4, 10 * day to 1.0, 31 * day to 0.1)
        for ((at, part) in times) heard.add(part, at)
        val now = 40 * day
        val sum = times.sumOf { (at, part) -> ((part - 0.15) / 0.55).coerceIn(0.05, 1.0) * Math.exp((at - now) / (14.0 * day)) }
        assertEquals(sum, heard.weightAt(now), 1e-9)
    }

    @Test
    fun `what is heard whole comes before what is skipped, and the artist counts`() {
        val now = 1_000_000_000_000L
        val whole = Heard(song("whole", "Band, Guest")).apply { repeat(3) { add(1.0, now - 1000) } }
        val skipped = Heard(song("skipped", "Other")).apply { repeat(3) { add(0.02, now - 1000) } }
        val taste = Taste(listOf(whole, skipped), setOf("liked"), now)
        val scores = listOf(whole.song, song("same", "band"), song("liked"), song("new"), skipped.song).map { taste.score(it) }
        assertEquals(scores.sortedDescending(), scores)
        assertTrue(taste.score(song("x"), 0.9, 0) > taste.score(song("x"), 0.9, 40))
        assertTrue(scores.all { it in 0.0..1.0 })
    }

    @Test
    fun `the downloads fill the room with the best that fits`() {
        val scores = mapOf(song("a") to 0.9, song("b") to 0.8, song("c") to 0.7, song("d") to 0.1)
        val sizes = mapOf("a" to 60L, "b" to 50L, "c" to 30L, "d" to 10L)
        assertEquals(listOf("a", "c", "d"), Taste.choose(scores, 100) { sizes.getValue(it.id) }.map { it.id })
        assertEquals(emptyList<String>(), Taste.choose(scores, -5) { 1 }.map { it.id })
        // What is only heard always has a quarter.
        assertEquals(256L shl 20, MusicDownloads.room(1024, 5000L shl 20))
        assertEquals(1000L shl 20, MusicDownloads.room(1024, 24L shl 20))
    }

    @Test
    fun `what stays on the phone and what was heard are read again as they were`() {
        val store = MusicStore(null)
        store.addHeard(song("h", "Band"), 1.0, 5000)
        store.keep(listOf(song("mine"), song("both")), isAutomatic = false)
        store.keep(listOf(song("auto"), song("both")), isAutomatic = true)
        val read = MusicStore(null).apply { read(JSONObject(store.toJson().toString())) }
        assertEquals(listOf("mine" to false, "both" to false, "auto" to true), read.kept().map { it.first.id to it.second })
        assertTrue(read.isAsked("both"))
        assertFalse(read.isAsked("auto"))
        val heard = read.heard().single()
        assertEquals(listOf("h", "Band", 5000L, 1, 1.0), listOf(heard.song.id, heard.song.artist, heard.at, heard.count, heard.parts))
        read.unkeep(listOf("mine"))
        assertFalse(read.isKept("mine"))
    }

    @Test
    fun `a session is known by its cookie and signed as the web page does`() {
        assertNull(Account.secretOf("SID=a; HSID=b"))
        assertNull(Account.secretOf("SAPISID="))
        assertEquals("abc/d=", Account.secretOf("SID=a; __Secure-3PAPISID=abc/d="))
        assertEquals("one", Account.secretOf("__Secure-3PAPISID=two; SAPISID=one"))
        // printf '1700000000 one https://music.youtube.com' | sha1sum
        assertEquals("SAPISIDHASH 1700000000_da24a2c934790185633fc7b6b66bd84107f1999e", Account.authorization("one", "https://music.youtube.com", 1_700_000_000))
        assertEquals("channel", Account.channelOf("channel||user"))
        assertNull(Account.channelOf("user||"))
        assertNull(Account.channelOf(null))
    }

    @Test
    fun `the answers say whose they are`() {
        fun answer(value: String) = JSONObject("""{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"e","value":"1"}]},{"params":[{"key":"logged_in","value":"$value"}]}]}}""")
        assertEquals(true, YouTubeParser.isSignedIn(answer("1")))
        assertEquals(false, YouTubeParser.isSignedIn(answer("0")))
        assertNull(YouTubeParser.isSignedIn(JSONObject("{}")))
        assertEquals("Ana", YouTubeParser.accountName(JSONObject("""{"actions":[{"x":{"header":{"activeAccountHeaderRenderer":{"accountName":{"runs":[{"text":"Ana"}]}}}}}]}""")))
    }
}
