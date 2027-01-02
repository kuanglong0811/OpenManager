/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import me.zhanghai.android.files.viewer.audio.OnlineMusic
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Locale

/**
 * YouTube Music: the requests of its web page for the lists, and those of the YouTube app of
 * visionOS for the audio, whose addresses need nothing worked out. The home, the lists and the
 * radios are those of [account] when there is one; the searches and the audio never say whose they
 * are. Learnt from Prism (GPL-3.0, https://github.com/Yigder/Prism). All of it is off the main thread.
 */
internal class YouTube(private val memory: Memory, val account: Account = Account(memory)) {
    /** What is kept between sessions: who YouTube thinks is listening, and the versions to say. */
    interface Memory {
        fun get(key: String): String?
        fun set(key: String, value: String?)
    }

    class Failure(message: String, val code: Int = 0) : IOException(message)

    enum class Filter(val params: String) {
        SONGS("EgWKAQIIAWoMEA4QChADEAQQCRAF"),
        ALBUMS("EgWKAQIYAWoMEA4QChADEAQQCRAF"),
        ARTISTS("EgWKAQIgAWoMEA4QChADEAQQCRAF"),
        PLAYLISTS("EgeKAQQoAEABagwQDhAKEAMQBBAJEAU=")
    }

    private class Audio(val stream: OnlineMusic.Stream, val durationMs: Long, val expiresAt: Long)

    private val audios = object : LinkedHashMap<String, Audio>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Audio>?): Boolean = size > 100
    }

    fun home(): Page = YouTubeParser.page(web("browse", JSONObject().put("browseId", "FEmusic_home"), isMine = true))

    /** The songs of the quick picks, of the account if there is one. They are not on the first page of [home]. */
    fun quickPicks(): List<Item> {
        var page = home()
        repeat(QUICK_PAGES) {
            page.shelves.firstOrNull { it.isQuick }?.let { return it.items }
            page = next("browse", page.next ?: return emptyList())
        }
        return page.shelves.firstOrNull { it.isQuick }?.items.orEmpty()
    }

    fun browse(id: String): Page = YouTubeParser.page(web("browse", JSONObject().put("browseId", id), isMine = true))

    fun search(query: String, filter: Filter): Page =
        YouTubeParser.page(web("search", JSONObject().put("query", query).put("params", filter.params)))

    /** The page after the one that gave [token]. */
    fun next(endpoint: String, token: String): Page {
        val value = URLEncoder.encode(token, "UTF-8")
        return YouTubeParser.page(web(endpoint, JSONObject().put("continuation", token), "&ctoken=$value&continuation=$value&type=next", endpoint == "browse"))
    }

    fun suggestions(query: String): List<String> =
        YouTubeParser.suggestions(web("music/get_search_suggestions", JSONObject().put("input", query)))

    /** The songs that YouTube Music would play after this one, which is the first. */
    fun radio(id: String): List<Item> = YouTubeParser.queue(
        web(
            "next", JSONObject().put("videoId", id).put("playlistId", "RDAMVM$id").put("isAudioOnly", true)
                .put("enablePersistentPlaylistPanel", true).put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL"), isMine = true
        )
    )

    /** Whether a song has the heart in the account too. */
    fun like(id: String, isLiked: Boolean) {
        web(if (isLiked) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", id)), isMine = true)
    }

    /** Tells the account that a song was heard: its recommendations come from that. */
    fun report(id: String) {
        val playback = JSONObject().put("html5Preference", "HTML5_PREF_WANTS")
        timestamp()?.let { playback.put("signatureTimestamp", it) }
        val answer = web(
            "player", JSONObject().put("videoId", id).put("racyCheckOk", true).put("contentCheckOk", true)
                .put("playbackContext", JSONObject().put("contentPlaybackContext", playback)), isMine = true
        )
        val url = answer.optJSONObject("playbackTracking")?.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl").orEmpty()
        val host = runCatching { URL(url) }.getOrNull()?.takeIf { it.protocol == "https" }?.host ?: throw Failure("YouTube: no address for the history")
        // The session goes with it.
        if (host != "youtube.com" && !host.endsWith(".youtube.com")) throw Failure("YouTube: $host")
        val nonce = (1..16).map { NONCE[SecureRandom().nextInt(NONCE.length)] }.joinToString("")
        val version = memory.get(WEB_VERSION) ?: DEFAULT_WEB_VERSION
        get("$url${if ('?' in url) "&" else "?"}ver=2&c=WEB_REMIX&cver=$version&cpn=$nonce", mapOf("User-Agent" to WEB_AGENT, "Referer" to "$WEB/") + account.headers(WEB))
    }

    /** The one of the player of the web page, which has to be said to get [report]'s address. It changes every few days. */
    private fun timestamp(): Int? {
        val now = System.currentTimeMillis()
        memory.get(TIMESTAMP)?.split(' ')?.let { (at, value) -> if (now - at.toLong() < 3 * 86_400_000L) return value.toInt() }
        val player = PLAYER_ID.find(get("$APP/iframe_api", mapOf("User-Agent" to WEB_AGENT)))?.groupValues?.get(1) ?: return null
        val script = get("$APP/s/player/$player/player_ias.vflset/en_US/base.js", mapOf("User-Agent" to WEB_AGENT))
        return PLAYER_TIMESTAMP.find(script)?.groupValues?.get(1)?.toInt()?.also { memory.set(TIMESTAMP, "$now $it") }
    }

    /** What the page says of a session: signed in with it, it is kept. */
    fun signIn(cookie: String) {
        val page = get("$WEB/", mapOf("User-Agent" to WEB_AGENT, "Cookie" to cookie))
        fun value(name: String) = Regex("\"$name\":\"([^\"]+)\"").find(page)?.groupValues?.get(1)
        account.start(cookie, value("VISITOR_DATA"), value("DATASYNC_ID"))
        // Without the name, it works the same.
        val name = runCatching { YouTubeParser.accountName(web("account/account_menu", JSONObject(), isMine = true)) }.getOrNull()
        account.name = name ?: "YouTube Music"
    }

    private fun web(endpoint: String, body: JSONObject, query: String = "", isMine: Boolean = false): JSONObject {
        val isSigned = isMine && account.isIn
        return try {
            webOnce(endpoint, body, query, isSigned)
        } catch (e: Failure) {
            if (isSigned && e.code == 401) account.isExpired = true
            if (e.code != 400 && e.code != 403) throw e
            // It no longer takes this version, or this visitor.
            if (isSigned) account.visitor = null else memory.set(WEB_VISITOR, null)
            updateClients()
            webOnce(endpoint, body, query, isSigned)
        }
    }

    private fun webOnce(endpoint: String, body: JSONObject, query: String, isSigned: Boolean): JSONObject {
        val visitor = if (isSigned) account.visitor else memory.get(WEB_VISITOR)
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", memory.get(WEB_VERSION) ?: DEFAULT_WEB_VERSION)
            .put("hl", language()).put("gl", country()).put("platform", "DESKTOP")
        if (visitor != null) client.put("visitorData", visitor)
        val headers = mutableMapOf(
            "User-Agent" to WEB_AGENT, "Origin" to WEB, "Referer" to "$WEB/", "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to client.getString("clientVersion")
        )
        if (visitor != null) headers["X-Goog-Visitor-Id"] = visitor
        val context = JSONObject().put("client", client)
        if (isSigned) {
            headers += account.headers(WEB)
            account.channel?.let { context.put("user", JSONObject().put("onBehalfOfUser", it)) }
        }
        val answer = post("$WEB/youtubei/v1/$endpoint?prettyPrint=false$query", context, body, headers)
        if (visitor == null) {
            // Without it every answer would be for somebody else.
            answer.optJSONObject("responseContext")?.optString("visitorData")?.ifEmpty { null }
                ?.let { if (isSigned) account.visitor = it else memory.set(WEB_VISITOR, it) }
        }
        // An old session is not refused: the answer is the one for nobody.
        if (isSigned) YouTubeParser.isSignedIn(answer)?.let { account.isExpired = !it }
        return answer
    }

    /**
     * Where the audio of a song is. With [isRetry], the address given before was refused. With
     * [length], it is the file of that size, if it is still there: a part of it is on the phone.
     */
    fun audio(id: String, isLight: Boolean, isRetry: Boolean, length: Long = 0): OnlineMusic.Stream {
        val key = "$id $isLight"
        synchronized(audios) {
            if (isRetry) audios.remove(key)
            audios[key]?.let {
                if (System.currentTimeMillis() < it.expiresAt && (length <= 0 || it.stream.length == length)) return it.stream
            }
        }
        // All the addresses of some visitors are refused, and none of the others'.
        if (isRetry) memory.set(APP_VISITOR, null)
        var answer = player(id)
        if (status(answer) == "LOGIN_REQUIRED") {
            memory.set(APP_VISITOR, null)
            answer = player(id)
        }
        val audio = readAudio(answer, isLight, length)
        synchronized(audios) { audios[key] = audio }
        return audio.stream
    }

    /** Of a song that was just asked for, or 0. */
    fun durationMs(id: String): Long = synchronized(audios) { (audios["$id true"] ?: audios["$id false"])?.durationMs ?: 0 }

    private fun player(id: String): JSONObject {
        val visitor = memory.get(APP_VISITOR) ?: app("visitor_id", JSONObject(), null).optJSONObject("responseContext")
            ?.optString("visitorData")?.ifEmpty { null }?.also { memory.set(APP_VISITOR, it) }
        return app("player", JSONObject().put("videoId", id).put("contentCheckOk", true).put("racyCheckOk", true), visitor)
    }

    private fun app(endpoint: String, body: JSONObject, visitor: String?): JSONObject {
        val version = memory.get(APP_VERSION) ?: DEFAULT_APP_VERSION
        val client = JSONObject().put("clientName", "VISIONOS").put("clientVersion", version).put("clientScreen", "WATCH")
            .put("platform", "MOBILE").put("deviceMake", "Apple").put("deviceModel", "RealityDevice14,1")
            .put("osName", "visionOS").put("osVersion", "25.6.0.23O471").put("hl", language()).put("gl", country()).put("utcOffsetMinutes", 0)
        if (visitor != null) client.put("visitorData", visitor)
        val headers = mutableMapOf(
            "User-Agent" to appAgent(version), "X-Goog-Api-Format-Version" to "2", "X-YouTube-Client-Name" to "101",
            "X-YouTube-Client-Version" to version
        )
        if (visitor != null) headers["X-Goog-Visitor-Id"] = visitor
        return post("$APP/youtubei/v1/$endpoint?prettyPrint=false", JSONObject().put("client", client), body, headers)
    }

    private fun appAgent(version: String) = "com.google.visionos.youtube/$version(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; ${country()})"

    private fun status(answer: JSONObject): String? = answer.optJSONObject("playabilityStatus")?.optString("status")

    private fun readAudio(answer: JSONObject, isLight: Boolean, known: Long): Audio {
        val formats = answer.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
        if (status(answer) != "OK" || formats == null) {
            throw Failure(answer.optJSONObject("playabilityStatus")?.optString("reason")?.ifEmpty { null } ?: "YouTube: ${status(answer)}")
        }
        val found = (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
            .filter { it.optString("mimeType").startsWith("audio/") && it.optString("url").startsWith("https://") }
            // Dubbed to other languages, the original is the one that it starts with.
            .let { all -> all.filter { it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") != false }.ifEmpty { all } }
            .ifEmpty { throw Failure("YouTube: no audio") }
        // What is heard for the same size: Opus does with 1 what AAC needs 1.3 for.
        fun worth(format: JSONObject) = format.optInt("bitrate") * if ("opus" in format.optString("mimeType")) 1.3 else 1.0
        val format = found.firstOrNull { known > 0 && it.optString("contentLength") == known.toString() }
            ?: if (isLight) found.minByOrNull { it.optInt("bitrate") }!! else found.maxByOrNull { worth(it) }!!
        val length = format.optString("contentLength").toLongOrNull() ?: 0
        val lasts = answer.optJSONObject("streamingData")?.optString("expiresInSeconds")?.toLongOrNull() ?: 0
        val headers = mapOf("User-Agent" to appAgent(memory.get(APP_VERSION) ?: DEFAULT_APP_VERSION))
        val url = format.getString("url")
        val stream = if (length > 0) OnlineMusic.Stream(url, headers, length, PIECE, byteArrayOf(0x78, 0)) else OnlineMusic.Stream(url, headers)
        return Audio(stream, format.optString("approxDurationMs").toLongOrNull() ?: 0, System.currentTimeMillis() + (lasts - 600).coerceAtLeast(0) * 1000)
    }

    /** The versions that YouTube takes today, from the page of the plugin: only numbers and dots. */
    private fun updateClients() {
        val now = System.currentTimeMillis()
        if (now - (memory.get(CHECKED)?.toLongOrNull() ?: 0) < 6 * 3_600_000L) return
        memory.set(CHECKED, now.toString())
        val versions = runCatching { JSONObject(get(VERSIONS_URL, emptyMap())) }.getOrNull() ?: return
        for ((key, name) in listOf(WEB_VERSION to "web", APP_VERSION to "app")) {
            versions.optString(name).takeIf { VERSION.matches(it) }?.let { memory.set(key, it) }
        }
    }

    companion object {
        const val QUICK_PAGES = 3
        private const val WEB = "https://music.youtube.com"
        private const val APP = "https://www.youtube.com"
        private const val WEB_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        private const val DEFAULT_WEB_VERSION = "1.20260928.13.00"
        private const val DEFAULT_APP_VERSION = "1.02"
        private const val VERSIONS_URL = "https://raw.githubusercontent.com/uamo11/OpenManager-Plugins/main/plugins/music/clients.json"
        private val VERSION = Regex("""[0-9.]{3,24}""")

        /** About a minute of music. A longer answer comes at the speed it is listened to. */
        private const val PIECE = 1L shl 20
        private const val MAX_ANSWER = 8 * 1024 * 1024

        private const val WEB_VISITOR = "webVisitor"
        private const val APP_VISITOR = "appVisitor"
        private const val WEB_VERSION = "webVersion"
        private const val APP_VERSION = "appVersion"
        private const val CHECKED = "versionsChecked"
        private const val TIMESTAMP = "playerTimestamp"
        private const val NONCE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val PLAYER_ID = Regex("""player\\?/([0-9a-fA-F]{8})\\?/""")
        private val PLAYER_TIMESTAMP = Regex("""(?:signatureTimestamp|sts)\s*:\s*(\d{5})""")

        private fun language() = Locale.getDefault().let { if (it.language == "zh") it.language + "-" + it.country.ifEmpty { "CN" } else it.language }
            .ifEmpty { "en" }.let { if (it == "in") "id" else it }

        /**
         * The countries that YouTube Music takes. With another one, such as China, it answers HTTP 400
         * to the lists and nothing to the radios, wherever the connection comes out.
         */
        private val COUNTRIES = ("AE AM AR AT AU AZ BA BD BE BG BH BO BR BY CA CH CL CO CR CY CZ DE DK DO DZ EC EE EG ES FI FR GB GE GH GR GT HK HN HR HU ID IE IL IN IQ IS IT JM JO JP KE KH KR KW KZ LA " +
            "LB LI LK LT LU LV LY MA MD ME MK MT MX MY NG NI NL NO NP NZ OM PA PE PG PH PK PL PR PT PY QA RO RS RU SA SE SG SI SK SN SV TH TN TR TW TZ UA UG US UY VE VN YE ZA ZW").split(' ').toSet()

        private fun country() = country(Locale.getDefault().country)

        /** The one of the phone is only that of its language. */
        fun country(ofPhone: String): String = if (ofPhone in COUNTRIES) ofPhone else "US"

        private fun post(url: String, context: JSONObject, body: JSONObject, headers: Map<String, String>): JSONObject {
            body.put("context", context)
            return JSONObject(request(url, headers + ("Content-Type" to "application/json"), body.toString().toByteArray()))
        }

        fun get(url: String, headers: Map<String, String>): String = request(url, headers, null)

        private fun request(url: String, headers: Map<String, String>, body: ByteArray?): String {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            // Read to the end and not disconnected: the next request goes by the same connection.
            if (code !in 200..299) {
                connection.errorStream?.use { it.readBytes() }
                throw Failure("${URL(url).host}: HTTP $code", code)
            }
            return connection.inputStream.use { input ->
                val bytes = input.readBytes()
                if (bytes.size > MAX_ANSWER) throw Failure("${URL(url).host}: ${bytes.size} bytes")
                String(bytes)
            }
        }
    }
}
