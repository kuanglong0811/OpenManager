/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import me.zhanghai.android.files.viewer.audio.OnlineMusic
import kotlin.math.exp
import kotlin.math.ln

/**
 * How much a song was heard. The weight of each time halves every ten days or so, and as that is
 * the same for all of them, their sum is one number that is brought up to date: there is no list
 * of times to keep nor to go over.
 */
internal class Heard(val song: OnlineMusic.Song, var weight: Double = 0.0, var at: Long = 0, var parts: Double = 0.0, var count: Int = 0) {
    fun weightAt(now: Long): Double = if (now <= at) weight else weight * exp((at - now) / LIFE_MS)

    /** It got to [part] of the song, from 0 to 1: one that is skipped hardly counts. */
    fun add(part: Double, now: Long) {
        weight = weightAt(now) + ((part - 0.15) / 0.55).coerceIn(0.05, 1.0)
        at = now
        parts += part
        count++
    }

    companion object {
        private const val LIFE_MS = 14 * 86_400_000.0
    }
}

/**
 * How likely each song is to be heard soon, from 0 to 1, by what was heard on this phone, which
 * is not told to anybody. The model is the one of the smart downloads of Prism (GPL-3.0,
 * https://github.com/Yigder/Prism).
 */
internal class Taste(heard: Collection<Heard>, private val liked: Set<String>, private val now: Long) {
    private val bySong = heard.associateBy { it.song.id }
    private val artists = HashMap<String, Double>()
    private val mostOfArtist: Double

    init {
        for (h in heard) h.song.artist?.let { artist -> artists[nameOf(artist)] = (artists[nameOf(artist)] ?: 0.0) + h.weightAt(now) }
        mostOfArtist = artists.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    }

    /** [from] is the score of the song that recommends it, as the one number [rank] of its radio. */
    fun score(song: OnlineMusic.Song, from: Double = 0.0, rank: Int = 0): Double {
        var z = -2.6
        bySong[song.id]?.let { h ->
            z += 1.5 * ln(1 + h.weightAt(now)) + 2.2 * (h.parts / h.count.coerceAtLeast(1) - 0.55)
            if (now - h.at > 60 * 86_400_000L) z -= 0.8
        }
        if (song.id in liked) z += 1.1
        song.artist?.let { z += 1.7 * (artists[nameOf(it)] ?: 0.0) / mostOfArtist }
        z += 1.4 * from * (1 - (rank / 60.0).coerceAtMost(0.8))
        return 1 / (1 + exp(-z))
    }

    /** Of several, the first one. */
    private fun nameOf(artist: String) = artist.substringBefore(',').trim().lowercase()

    companion object {
        /** The best ones that fit in [bytes], the best first. */
        fun choose(scores: Map<OnlineMusic.Song, Double>, bytes: Long, sizeOf: (OnlineMusic.Song) -> Long): List<OnlineMusic.Song> {
            var left = bytes
            return scores.entries.sortedByDescending { it.value }.map { it.key }.filter { song ->
                val size = sizeOf(song)
                (size <= left).also { if (it) left -= size }
            }
        }
    }
}
