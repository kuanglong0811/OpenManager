/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.FileIconStyles
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.viewer.audio.SongFiles.onlineCover

/**
 * The song playing, while looking at the files: it opens the player and has its main buttons. It
 * only listens to [MusicService], and does not start it: without music it costs nothing.
 */
internal class MusicBar(private val activity: AppCompatActivity, private val root: View) {
    private val cover = root.findViewById<ImageView>(R.id.ivMusicBarCover)
    private val title = root.findViewById<TextView>(R.id.tvMusicBarTitle)
    private val artist = root.findViewById<TextView>(R.id.tvMusicBarArtist)
    private val playPauseButton = root.findViewById<ImageButton>(R.id.btnMusicBarPlayPause)
    private val nextButton = root.findViewById<ImageButton>(R.id.btnMusicBarNext)
    private val closeButton = root.findViewById<ImageButton>(R.id.btnMusicBarClose)
    private val progress = root.findViewById<ProgressBar>(R.id.musicBarProgress)

    private var shownCover: Any? = null

    init {
        root.setOnClickListener { AudioPlayerActivity.startAttached(activity) }
        playPauseButton.setOnClickListener { togglePlayPause() }
        nextButton.setOnClickListener { MusicService.instance?.player?.seekToNextMediaItem() }
        closeButton.setOnClickListener { MusicService.instance?.stopPlayback() }
        progress.max = PROGRESS_MAX
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                MusicService.nowPlaying.collectLatest { show(it) }
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun togglePlayPause() {
        Util.handlePlayPauseButtonAction(MusicService.instance?.player)
    }

    fun applyPalette(palette: OpenManagerPalette) {
        root.setBackgroundColor(palette.bottomBarBg)
        title.setTextColor(palette.textPrimary)
        artist.setTextColor(palette.textSecondary)
        val iconTint = ColorStateList.valueOf(palette.iconTint)
        for (button in listOf(playPauseButton, nextButton, closeButton)) {
            ImageViewCompat.setImageTintList(button, iconTint)
        }
        progress.progressTintList = ColorStateList.valueOf(palette.accentColor)
    }

    /** Shows [song] and, while it plays, how far it is; until there is something new to show. */
    private suspend fun show(song: MusicService.NowPlaying?) {
        root.isVisible = song != null
        if (song == null) {
            shownCover = null
            cover.setImageDrawable(null)
            return
        }
        if (title.text.toString() != song.title.toString()) title.text = song.title
        artist.text = song.artist
        artist.isVisible = !song.artist.isNullOrBlank()
        playPauseButton.setImageResource(
            if (song.showsPlayButton) R.drawable.ic_play_arrow_24dp else R.drawable.ic_pause_24dp
        )
        playPauseButton.contentDescription = activity.getString(
            if (song.showsPlayButton) R.string.om_video_pip_play else R.string.om_video_pip_pause
        )
        nextButton.isEnabled = song.hasNext
        nextButton.alpha = if (song.hasNext) 1f else DISABLED_ALPHA
        showProgress()
        showCover(song)
        while (!song.showsPlayButton) {
            delay(PROGRESS_INTERVAL_MS)
            showProgress()
        }
    }

    private suspend fun showCover(song: MusicService.NowPlaying) {
        val artwork = song.metadata.artworkData
        val key = song.mediaItem.mediaId to (artwork?.size ?: 0)
        if (key == shownCover) return
        val sizePx = cover.layoutParams.width
        val bitmap: Bitmap? = withContext(Dispatchers.IO) {
            SongFiles.loadCover(artwork ?: song.metadata.onlineCover(activity), MusicService.sourceUriOf(song.mediaItem), sizePx)
        }
        shownCover = key
        if (bitmap != null) {
            cover.scaleType = ImageView.ScaleType.CENTER_CROP
            cover.setImageBitmap(bitmap)
        } else {
            cover.scaleType = ImageView.ScaleType.FIT_CENTER
            cover.setImageResource(FileIconStyles.styled(R.drawable.file_audio_icon))
        }
    }

    private fun showProgress() {
        val player = MusicService.instance?.player ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        progress.progress =
            if (duration != null) (player.currentPosition * PROGRESS_MAX / duration).toInt() else 0
    }

    companion object {
        private const val PROGRESS_MAX = 1000
        private const val PROGRESS_INTERVAL_MS = 1000L
        private const val DISABLED_ALPHA = 0.4f
    }
}
