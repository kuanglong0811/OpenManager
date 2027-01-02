/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Where the songs that are not files come from: a plugin brings it as code (see
 * {@link me.zhanghai.android.files.extensions.OmPluginCode}), and {@link MusicService} plays them
 * like the others. Built apart against this file, so a change here means a new version of the
 * plugin. It plays them with {@link OnlinePlayback}.
 */
public interface OnlineMusic {
    /** How the id of a song of the phone starts, before its path: the app reads it by itself. */
    String LOCAL = "file:";

    /** A song. All but the id and the title can be null. */
    final class Song {
        public final String id;
        public final String title;
        public final String artist;
        public final String album;
        public final String coverUrl;

        public Song(String id, String title, String artist, String album, String coverUrl) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.coverUrl = coverUrl;
        }
    }

    /**
     * Where the audio of a song can be read from now. With {@code pieceBytes}, it is asked for in
     * pieces of that size, which is faster with the servers that slow down longer answers: each one
     * with {@code &range=} in the address and with {@code body}. It needs {@code length}, the size
     * of the whole file. Otherwise, it is one normal request.
     */
    final class Stream {
        public final String url;
        public final Map<String, String> headers;
        public final long length;
        public final long pieceBytes;
        public final byte[] body;

        public Stream(String url, Map<String, String> headers) {
            this(url, headers, 0, 0, null);
        }

        public Stream(String url, Map<String, String> headers, long length, long pieceBytes, byte[] body) {
            this.url = url;
            this.headers = headers;
            this.length = length;
            this.pieceBytes = pieceBytes;
            this.body = body;
        }
    }

    /**
     * Off the main thread, like those that follow. With {@code isRetry}, the one given before did not
     * work: it has to be another. A part of the file may already be on the phone, and then {@code length}
     * is the size of the whole: it has to be the same file. Otherwise, 0.
     */
    Stream open(String id, boolean isRetry, long length) throws IOException;

    /** The text of an .lrc file, or without times; null if there are none. */
    String lyrics(Song song, long durationMs) throws IOException;

    /** What to go on with after {@code last}, or an empty list to end there. */
    List<Song> more(Song last) throws IOException;

    /** It is playing now. */
    void onPlaying(Song song);

    /** Another one follows, or none: {@code part} is how far it got, from 0 to 1. */
    void onPlayed(Song song, double part);

    /** Whether it has the heart of the player on. Any thread; it cannot take long. */
    boolean isFavorite(String id);

    void setFavorite(Song song, boolean isFavorite);

    /** Whether a song that is on the phone stays there. The others make room for each other. Any thread; it cannot take long. */
    boolean isKept(String id);

    /** What the songs that do not stay can take. Any thread; it cannot take long. */
    long roomBytes();
}
