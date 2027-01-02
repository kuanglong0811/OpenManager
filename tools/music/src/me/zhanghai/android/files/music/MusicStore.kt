/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.AtomicFile
import android.util.Log
import me.zhanghai.android.files.viewer.audio.OnlineMusic
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/**
 * The favorites, the lists, what was played and what stays on the phone, in one file of the app. From any thread: it is
 * all in memory, and what changes together is written once.
 */
internal class MusicStore(private val file: File?) : YouTube.Memory {
    class Playlist(val id: Long, val name: String, val songs: List<OnlineMusic.Song>)

    private val values = HashMap<String, String>()
    private val favorites = LinkedHashMap<String, OnlineMusic.Song>()
    private val history = LinkedHashMap<String, OnlineMusic.Song>()
    private val playlists = ArrayList<Playlist>()
    private val heard = HashMap<String, Heard>()

    /** The songs that stay on the phone, also those still to be downloaded: true if they were chosen here and not by the person. */
    private val kept = LinkedHashMap<String, Pair<OnlineMusic.Song, Boolean>>()
    private val writer: Handler? = file?.let { Handler(HandlerThread("OMMusicStore").apply { start() }.looper) }
    private val write = Runnable { write() }

    /** Goes up with each change of the library, for the screen that shows it. */
    @Volatile
    var changes = 0
        private set

    init {
        if (file != null) {
            try {
                read(JSONObject(String(AtomicFile(file).readFully())))
            } catch (e: java.io.FileNotFoundException) {
                // The first time.
            } catch (e: Exception) {
                Log.e("OMMusic", "Cannot read $file", e)
                file.renameTo(File(file.path + ".bad"))
            }
        }
    }

    @Synchronized
    override fun get(key: String): String? = values[key]

    @Synchronized
    override fun set(key: String, value: String?) {
        if ((if (value == null) values.remove(key) else values.put(key, value)) != value) save()
    }

    /** Plays the radio of the last song after it. */
    var isEndless: Boolean
        get() = get("endless") != "false"
        set(value) = set("endless", value.toString())

    var isLight: Boolean
        get() = get("light") == "true"
        set(value) = set("light", value.toString())

    /** The songs that are most likely to be heard are downloaded by themselves. */
    var isAutomatic: Boolean
        get() = get("automatic") == "true"
        set(value) = set("automatic", value.toString())

    /** Whether the person has said yes or no to that. */
    val isAutomaticAnswered: Boolean get() = get("automatic") != null

    var isAnyNetwork: Boolean
        get() = get("anyNetwork") == "true"
        set(value) = set("anyNetwork", value.toString())

    /** For what is downloaded by itself and for what is heard, in MB. */
    var spaceMb: Int
        get() = get("spaceMb")?.toIntOrNull() ?: 1024
        set(value) = set("spaceMb", value.toString())

    /** The last ones seen, for the start and for the automatic downloads. */
    fun quickPicks(): List<OnlineMusic.Song> = try {
        songs(JSONArray(get(QUICK) ?: "[]"))
    } catch (e: JSONException) {
        emptyList()
    }

    fun setQuickPicks(songs: List<OnlineMusic.Song>?) = set(QUICK, songs?.let { toJson(it).toString() })

    @Synchronized
    fun heard(): List<Heard> = heard.values.toList()

    @Synchronized
    fun addHeard(song: OnlineMusic.Song, part: Double, now: Long = System.currentTimeMillis()) {
        heard.getOrPut(song.id) { Heard(song) }.add(part, now)
        if (heard.size > MAX_HEARD) {
            for (h in heard.values.sortedBy { it.weightAt(now) }.take(MAX_HEARD / 10)) heard.remove(h.song.id)
        }
        save()
    }

    /** With whether they were chosen here. */
    @Synchronized
    fun kept(): List<Pair<OnlineMusic.Song, Boolean>> = kept.values.toList()

    @Synchronized
    fun isKept(id: String): Boolean = id in kept

    /** Chosen by the person. */
    @Synchronized
    fun isAsked(id: String): Boolean = kept[id]?.second == false

    /** What the person chooses stays chosen by them. */
    @Synchronized
    fun keep(songs: List<OnlineMusic.Song>, isAutomatic: Boolean) {
        for (song in songs) if (!isAutomatic || song.id !in kept) kept[song.id] = song to isAutomatic
        changed()
    }

    @Synchronized
    fun unkeep(ids: Collection<String>) {
        if (kept.keys.removeAll(ids.toSet())) changed()
    }

    // The newest first.
    @Synchronized
    fun favorites(): List<OnlineMusic.Song> = favorites.values.reversed()

    @Synchronized
    fun history(): List<OnlineMusic.Song> = history.values.reversed()

    @Synchronized
    fun playlists(): List<Playlist> = playlists.toList()

    @Synchronized
    fun playlist(id: Long): Playlist? = playlists.firstOrNull { it.id == id }

    @Synchronized
    fun isFavorite(id: String): Boolean = id in favorites

    @Synchronized
    fun setFavorite(song: OnlineMusic.Song, isFavorite: Boolean) {
        if (isFavorite == song.id in favorites) return
        if (isFavorite) favorites[song.id] = song else favorites.remove(song.id)
        changed()
    }

    @Synchronized
    fun addToHistory(song: OnlineMusic.Song) {
        history.remove(song.id)
        history[song.id] = song
        if (history.size > MAX_HISTORY) history.remove(history.keys.first())
        changed()
    }

    @Synchronized
    fun clearHistory() {
        history.clear()
        changed()
    }

    @Synchronized
    fun createPlaylist(name: String, songs: List<OnlineMusic.Song>): Playlist {
        val playlist = Playlist((playlists.maxOfOrNull { it.id } ?: 0) + 1, name, songs.distinctBy { it.id })
        playlists += playlist
        changed()
        return playlist
    }

    /** How many of [songs] it did not have. */
    @Synchronized
    fun addToPlaylist(id: Long, songs: List<OnlineMusic.Song>): Int {
        val old = playlist(id) ?: return 0
        val had = old.songs.mapTo(HashSet()) { it.id }
        val added = songs.filter { had.add(it.id) }
        if (added.isNotEmpty()) replace(id, Playlist(id, old.name, old.songs + added))
        return added.size
    }

    @Synchronized
    fun removeFromPlaylist(id: Long, songId: String) {
        val old = playlist(id) ?: return
        replace(id, Playlist(id, old.name, old.songs.filter { it.id != songId }))
    }

    @Synchronized
    fun renamePlaylist(id: Long, name: String) {
        replace(id, Playlist(id, name, playlist(id)?.songs ?: return))
    }

    @Synchronized
    fun deletePlaylist(id: Long) {
        playlists.removeAll { it.id == id }
        changed()
    }

    private fun replace(id: Long, playlist: Playlist) {
        playlists[playlists.indexOfFirst { it.id == id }] = playlist
        changed()
    }

    private fun changed() {
        changes++
        save()
    }

    private fun save() {
        val writer = writer ?: return
        writer.removeCallbacks(write)
        writer.postDelayed(write, 500)
    }

    private fun write() {
        val target = AtomicFile(file!!)
        val stream = target.startWrite()
        try {
            stream.write(toJson().toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            Log.e("OMMusic", "Cannot write $file", e)
            target.failWrite(stream)
        }
    }

    @Synchronized
    fun toJson(): JSONObject = JSONObject()
        .put("values", JSONObject(values as Map<*, *>))
        .put("favorites", toJson(favorites.values))
        .put("history", toJson(history.values))
        .put("heard", JSONArray().also { all ->
            for (h in heard.values) {
                all.put(toJson(h.song).put(h.weight).put(h.at).put(h.parts).put(h.count))
            }
        })
        .put("kept", JSONArray().also { all -> for ((song, isAutomatic) in kept.values) all.put(toJson(song).put(isAutomatic)) })
        .put("playlists", JSONArray().also { all ->
            for (p in playlists) all.put(JSONObject().put("id", p.id).put("name", p.name).put("songs", toJson(p.songs)))
        })

    @Synchronized
    fun read(json: JSONObject) {
        json.optJSONObject("values")?.let { all -> for (key in all.keys()) values[key] = all.getString(key) }
        for (song in songs(json.optJSONArray("favorites"))) favorites[song.id] = song
        for (song in songs(json.optJSONArray("history"))) history[song.id] = song
        forEachSong(json.optJSONArray("heard")) { song, s -> heard[song.id] = Heard(song, s.optDouble(5, 0.0), s.optLong(6), s.optDouble(7, 0.0), s.optInt(8)) }
        forEachSong(json.optJSONArray("kept")) { song, s -> kept[song.id] = song to s.optBoolean(5) }
        val all = json.optJSONArray("playlists") ?: return
        for (i in 0 until all.length()) {
            val p = all.getJSONObject(i)
            playlists += Playlist(p.getLong("id"), p.getString("name"), songs(p.optJSONArray("songs")))
        }
    }

    companion object {
        const val FILE_NAME = "om_music.json"
        private const val QUICK = "quickPicks"
        private const val MAX_HISTORY = 200
        private const val MAX_HEARD = 2000

        private var instance: MusicStore? = null

        @Synchronized
        fun get(context: Context): MusicStore =
            instance ?: MusicStore(File(context.applicationContext.noBackupFilesDir, FILE_NAME)).also { instance = it }

        fun toJson(songs: Collection<OnlineMusic.Song>): JSONArray = JSONArray().also { all ->
            // As a list: there can be thousands, and the names of the fields would be most of the file.
            for (song in songs) all.put(toJson(song))
        }

        private fun toJson(s: OnlineMusic.Song): JSONArray =
            JSONArray().put(s.id).put(s.title).put(s.artist ?: "").put(s.album ?: "").put(s.coverUrl ?: "")

        fun songs(json: JSONArray?): List<OnlineMusic.Song> = ArrayList<OnlineMusic.Song>().also { all -> forEachSong(json) { song, _ -> all += song } }

        /** With its list, that can have more after the song. */
        private fun forEachSong(json: JSONArray?, onSong: (OnlineMusic.Song, JSONArray) -> Unit) {
            for (i in 0 until (json?.length() ?: 0)) {
                val s = json!!.optJSONArray(i) ?: continue
                fun text(at: Int) = s.optString(at).ifEmpty { null }
                onSong(OnlineMusic.Song(text(0) ?: continue, text(1) ?: continue, text(2), text(3), text(4)), s)
            }
        }
    }
}
