/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.filelist.FileIconStyles
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.util.Haptics
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.viewer.audio.SongFiles.onlineCover
import me.zhanghai.android.files.viewer.video.formatSpeed
import me.zhanghai.android.files.viewer.video.formatTime
import java.util.Locale

/**
 * The music player: the cover or the lyrics of the song, the controls and the queue. The music
 * itself plays in [MusicService], so it goes on in the background (notification, lock screen, the bar
 * of the file list) when this is closed with Back, the arrow or a swipe down; ✕ stops it. The songs are the audio
 * files of the folder, as in MT's player (user request).
 */
class AudioPlayerActivity : AppActivity() {
    private lateinit var palette: OpenManagerPalette

    private lateinit var root: View
    private lateinit var titleText: TextView
    private lateinit var artistText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var elapsedText: TextView
    private lateinit var durationText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseButton: View
    private lateinit var playPauseIcon: ImageView
    private lateinit var repeatButton: ImageButton
    private lateinit var shuffleButton: ImageButton
    private lateinit var speedButton: TextView
    private lateinit var sleepIcon: ImageView
    private lateinit var sleepText: TextView
    private lateinit var lyricsButton: ImageButton
    private lateinit var favoriteButton: ImageButton
    private lateinit var favoriteSpace: View
    private lateinit var pager: ViewPager2
    private lateinit var coverView: CoverView
    private lateinit var lyricsPage: LyricsPage
    private lateinit var queueSheet: MusicQueueSheet
    private var swipeDown: SwipeDown? = null

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var openJob: Job? = null
    private var coverJob: Job? = null
    private var lyricsJob: Job? = null

    private val handler = Handler(Looper.getMainLooper())
    private var isTracking = false
    private var shownSecond = -1L
    private var shownDuration = -1L
    /** What the cover and the lyrics on screen are of. */
    private var shownCover: Any? = null
    private var shownLyrics: Any? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!isUiAlive) return
            render()
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED
                ) && queueSheet.isShowing
            ) {
                queueSheet.update()
            }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            // The lyrics in the song are known only now.
            shownLyrics = null
            render()
        }

        override fun onPlayerError(error: PlaybackException) {
            // The service says it for the songs of a plugin, with the reason.
            val isOnline = controller?.currentMediaItem?.let { OnlinePlayback.idOf(it) } != null
            if (isUiAlive && !isOnline) showToast(getString(R.string.om_audio_open_error_format, error.errorCodeName))
        }
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            renderProgress()
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The music notification opens the window on what is playing, without a file.
        if (intent.extraPath == null && !intent.getBooleanExtra(EXTRA_ATTACH, false)) {
            finish()
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.audio_player_activity)
        palette = OpenManagerPalette.from(this)
        findViews()
        applyPalette()
        setListeners()
        swipeDown = SwipeDown(this, root, palette.screenBg, ::canSwipeDown) {
            leaveToIncomingFile()
            // It is already out of sight.
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        lyricsPage.setLyrics(null, 0)
        // Recreated (a rotation, another theme): what plays goes on, whatever this was opened with.
        connect(if (savedInstanceState == null) intent.extraPath else null)
        pager.setCurrentItem(savedInstanceState?.getInt(STATE_PAGE) ?: PAGE_COVER, false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        val path = intent.extraPath
        if (path == null && !intent.getBooleanExtra(EXTRA_ATTACH, false)) return
        setIntent(intent)
        if (path == null) return
        val controller = controller
        if (controller != null) {
            open(controller, path)
        } else {
            releaseController()
            connect(path)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (this::pager.isInitialized) outState.putInt(STATE_PAGE, pager.currentItem)
    }

    override fun onStart() {
        super.onStart()

        if (controller != null) {
            render()
            startProgress()
        }
    }

    override fun onStop() {
        super.onStop()

        handler.removeCallbacks(progressRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()

        if (this::queueSheet.isInitialized) queueSheet.dismiss()
        releaseController()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        swipeDown?.onTouch(event) { super.dispatchTouchEvent(it) } == true || super.dispatchTouchEvent(event)

    /** From the cover or anywhere above the seek bar. Not from the lyrics, that scroll. */
    private fun canSwipeDown(x: Float, y: Float): Boolean {
        val location = IntArray(2)
        pager.getLocationInWindow(location)
        val isOnPager = x >= location[0] && x < location[0] + pager.width &&
            y >= location[1] && y < location[1] + pager.height
        if (isOnPager) return pager.currentItem == PAGE_COVER
        seekBar.getLocationInWindow(location)
        return y < location[1]
    }

    private fun findViews() {
        root = findViewById(R.id.audioRoot)
        titleText = findViewById(R.id.tvAudioTitle)
        artistText = findViewById(R.id.tvAudioArtist)
        subtitleText = findViewById(R.id.tvAudioSubtitle)
        elapsedText = findViewById(R.id.tvAudioElapsed)
        durationText = findViewById(R.id.tvAudioDuration)
        seekBar = findViewById(R.id.seekBarAudio)
        playPauseButton = findViewById(R.id.btnAudioPlayPause)
        playPauseIcon = findViewById(R.id.ivAudioPlayPause)
        repeatButton = findViewById(R.id.btnAudioLoop)
        shuffleButton = findViewById(R.id.btnAudioShuffle)
        speedButton = findViewById(R.id.btnAudioSpeed)
        sleepIcon = findViewById(R.id.ivAudioSleep)
        sleepText = findViewById(R.id.tvAudioSleep)
        lyricsButton = findViewById(R.id.btnAudioLyrics)
        favoriteButton = findViewById(R.id.btnAudioFavorite)
        favoriteSpace = findViewById(R.id.spaceAudioFavorite)
        pager = findViewById(R.id.audioPager)
        root.applyEdgeToEdgeInsets(applyTop = true, applyBottom = true, applyHorizontal = true)
        // For the marquee.
        titleText.isSelected = true
        intent.extraPath?.let { titleText.text = it.fileName?.toString() }

        val coverPage = layoutInflater.inflate(R.layout.audio_cover_page, pager, false)
        coverView = coverPage.findViewById(R.id.ivAudioArt)
        coverView.setOnClickListener { pager.currentItem = PAGE_LYRICS }
        val lyricsRoot = layoutInflater.inflate(R.layout.audio_lyrics_page, pager, false)
        lyricsPage = LyricsPage(lyricsRoot, palette) { controller?.seekTo(it) }
        pager.adapter = PageAdapter(listOf(coverPage, lyricsRoot))
        // Both pages stay: there are only two.
        pager.offscreenPageLimit = 1
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = renderButton(lyricsButton, position == PAGE_LYRICS)
        })
        queueSheet = MusicQueueSheet(this, palette)
    }

    private fun applyPalette() {
        applyBackground(null)
        window.statusBarColor = Color.TRANSPARENT
        // Dark buttons on a light bar only exist since Android 8.
        val canBeLight = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || !palette.isLightStatusBar
        window.navigationBarColor = if (canBeLight) Color.TRANSPARENT else NAVIGATION_BAR_SCRIM
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.isLightStatusBar
            isAppearanceLightNavigationBars = palette.isLightStatusBar
        }
        val iconTint = ColorStateList.valueOf(palette.iconTint)
        for (id in intArrayOf(
            R.id.btnAudioMinimize, R.id.btnAudioClose, R.id.btnAudioPrevious, R.id.btnAudioNext,
            R.id.btnAudioQueue
        )) {
            ImageViewCompat.setImageTintList(findViewById(id), iconTint)
        }
        val accent = ColorStateList.valueOf(palette.accentColor)
        playPauseButton.backgroundTintList = accent
        ImageViewCompat.setImageTintList(playPauseIcon, ColorStateList.valueOf(palette.onAccentColor))
        seekBar.progressTintList = accent
        seekBar.thumbTintList = accent
        seekBar.progressBackgroundTintList = ColorStateList.valueOf(palette.textSecondary)
        titleText.setTextColor(palette.textPrimary)
        speedButton.setTextColor(palette.iconTint)
        sleepText.setTextColor(palette.accentColor)
        for (text in listOf(artistText, subtitleText, elapsedText, durationText)) {
            text.setTextColor(palette.textSecondary)
        }
        renderButton(lyricsButton, false)
        renderButton(sleepIcon, false)
    }

    /** The color of the cover, faint, going down into the color of the screen. */
    private fun applyBackground(cover: Bitmap?) {
        // Black stays black.
        val top = if (cover == null || palette.isAmoled) {
            palette.screenBg
        } else {
            val average = Bitmap.createScaledBitmap(cover, 1, 1, true).getPixel(0, 0)
            ColorUtils.blendARGB(palette.screenBg, ColorUtils.setAlphaComponent(average, 0xFF), COVER_COLOR_SHARE)
        }
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, palette.screenBg)
        )
    }

    @OptIn(UnstableApi::class)
    private fun setListeners() {
        findViewById<View>(R.id.btnAudioMinimize).setOnClickListener { leaveToIncomingFile() }
        findViewById<View>(R.id.btnAudioClose).setOnClickListener {
            openJob?.cancel()
            MusicService.instance?.stopPlayback()
            leaveToIncomingFile()
        }
        playPauseButton.setOnClickListener { Util.handlePlayPauseButtonAction(controller) }
        val previousButton = findViewById<View>(R.id.btnAudioPrevious)
        previousButton.setOnClickListener { controller?.seekToPrevious() }
        previousButton.setOnLongClickListener { seekBy(it, -LONG_CLICK_SEEK_MS) }
        val nextButton = findViewById<View>(R.id.btnAudioNext)
        nextButton.setOnClickListener { controller?.seekToNext() }
        nextButton.setOnLongClickListener { seekBy(it, LONG_CLICK_SEEK_MS) }
        repeatButton.setOnClickListener {
            val controller = controller ?: return@setOnClickListener
            controller.repeatMode = MusicQueue.nextRepeatMode(controller.repeatMode)
            showToast(repeatModeText(controller.repeatMode))
        }
        shuffleButton.setOnClickListener {
            val controller = controller ?: return@setOnClickListener
            controller.shuffleModeEnabled = !controller.shuffleModeEnabled
            showToast(
                if (controller.shuffleModeEnabled) R.string.om_audio_shuffle_on else R.string.om_audio_shuffle_off
            )
        }
        speedButton.setOnClickListener { showSpeedDialog() }
        findViewById<View>(R.id.btnAudioSleep).setOnClickListener { showSleepDialog() }
        lyricsButton.setOnClickListener {
            pager.currentItem = if (pager.currentItem == PAGE_LYRICS) PAGE_COVER else PAGE_LYRICS
        }
        favoriteButton.setOnClickListener {
            val song = controller?.currentMediaItem?.let { OnlinePlayback.songOf(it) } ?: return@setOnClickListener
            val source = OnlinePlayback.source ?: return@setOnClickListener
            source.setFavorite(song, !source.isFavorite(song.id))
            renderFavorite(song.id)
        }
        findViewById<View>(R.id.btnAudioQueue).setOnClickListener { queueSheet.show() }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) elapsedText.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isTracking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isTracking = false
                shownSecond = -1
                controller?.seekTo(seekBar.progress.toLong())
            }
        })
    }

    /** Holding Previous or Next moves in the song instead. */
    private fun seekBy(button: View, deltaMs: Long): Boolean {
        val controller = controller ?: return true
        val end = controller.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        controller.seekTo((controller.currentPosition + deltaMs).coerceIn(0, end.coerceAtLeast(0)))
        Haptics.longPress(button)
        return true
    }

    /** Joins the service, and plays [path] in it if there is one. */
    private fun connect(path: Path?) {
        val token = SessionToken(this, ComponentName(this, MusicService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (future !== controllerFuture) return@addListener
            val controller = runCatching { future.get() }.getOrNull()
            if (controller == null || !isUiAlive) {
                releaseController()
                if (isUiAlive) finish()
                return@addListener
            }
            this.controller = controller
            controller.addListener(listener)
            if (path != null) {
                open(controller, path)
            } else if (controller.mediaItemCount == 0) {
                finish()
                return@addListener
            }
            render()
            startProgress()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun open(controller: MediaController, path: Path) {
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            try {
                val (songs, index) = withContext(Dispatchers.IO) {
                    SongFiles.songsAround(applicationContext, path)
                }
                if (this@AudioPlayerActivity.controller === controller) {
                    MusicService.instance?.open(songs, index)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(getString(R.string.om_audio_open_error_format, e.message ?: ""))
                finish()
            }
        }
    }

    private fun startProgress() {
        handler.removeCallbacks(progressRunnable)
        handler.post(progressRunnable)
    }

    /** Only the window's link to the service: the music keeps playing. */
    private fun releaseController() {
        handler.removeCallbacksAndMessages(null)
        controller?.removeListener(listener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    @OptIn(UnstableApi::class)
    private fun render() {
        val controller = controller ?: return
        val mediaItem = controller.currentMediaItem ?: return
        val metadata = controller.mediaMetadata
        titleText.setTextIfChanged(MusicService.titleOf(metadata, mediaItem))
        val artist = listOfNotNull(metadata.artist ?: metadata.albumArtist, metadata.albumTitle)
            .filter { it.isNotBlank() }.joinToString(" — ")
        artistText.setTextIfChanged(artist)
        artistText.isVisible = artist.isNotEmpty()
        val subtitle = listOfNotNull(
            if (controller.mediaItemCount > 1) {
                getString(
                    R.string.om_audio_position_format, controller.currentMediaItemIndex + 1,
                    controller.mediaItemCount
                )
            } else {
                null
            },
            mediaItem.mediaId.substringAfterLast('/').substringAfterLast('.', "")
                .takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
        ).joinToString(" · ")
        subtitleText.setTextIfChanged(subtitle)

        val showsPlay = Util.shouldShowPlayButton(controller)
        playPauseIcon.setImageResource(if (showsPlay) R.drawable.ic_play_arrow_24dp else R.drawable.ic_pause_24dp)
        playPauseButton.contentDescription =
            getString(if (showsPlay) R.string.om_video_pip_play else R.string.om_video_pip_pause)
        repeatButton.setImageResource(
            if (controller.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one_24dp else R.drawable.ic_repeat_24dp
        )
        repeatButton.contentDescription = getString(repeatModeText(controller.repeatMode))
        renderButton(repeatButton, controller.repeatMode != Player.REPEAT_MODE_OFF)
        renderButton(shuffleButton, controller.shuffleModeEnabled)
        speedButton.setTextIfChanged(formatSpeed(controller.playbackParameters.speed))

        val artwork = metadata.artworkData
        val coverKey = mediaItem.mediaId to (artwork?.size ?: 0)
        if (coverKey != shownCover) {
            shownCover = coverKey
            loadCover(metadata, MusicService.sourceUriOf(mediaItem))
        }
        if (mediaItem.mediaId != shownLyrics) {
            shownLyrics = mediaItem.mediaId
            loadLyrics(mediaItem)
        }
        renderFavorite(OnlinePlayback.idOf(mediaItem))
        renderProgress()
    }

    /** Only for the songs of a plugin, which keeps the favorites. */
    private fun renderFavorite(id: String?) {
        favoriteButton.isVisible = id != null
        favoriteSpace.isVisible = id != null
        if (id == null) return
        val isFavorite = OnlinePlayback.source?.isFavorite(id) == true
        favoriteButton.setImageResource(if (isFavorite) R.drawable.ic_favorite_24dp else R.drawable.ic_favorite_border_24dp)
        renderButton(favoriteButton, isFavorite)
    }

    private fun TextView.setTextIfChanged(text: CharSequence) {
        // The same text again would restart the marquee.
        if (this.text.toString() != text.toString()) this.text = text
    }

    private fun repeatModeText(repeatMode: Int): Int = when (repeatMode) {
        Player.REPEAT_MODE_ALL -> R.string.om_audio_repeat_all
        Player.REPEAT_MODE_ONE -> R.string.om_audio_repeat_one
        else -> R.string.om_audio_repeat_off
    }

    private fun renderButton(button: ImageView, isOn: Boolean) {
        ImageViewCompat.setImageTintList(
            button, ColorStateList.valueOf(if (isOn) palette.accentColor else palette.textSecondary)
        )
        button.isSelected = isOn
    }

    /** Texts only change when the second does: rewritten 4 times a second they keep the UI busy. */
    private fun renderProgress() {
        val controller = controller ?: return
        val duration = controller.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        if (duration != shownDuration) {
            shownDuration = duration
            seekBar.max = duration.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            durationText.text = formatTime(duration)
        }
        val position = controller.currentPosition.coerceAtLeast(0)
        lyricsPage.setPosition(position)
        val second = position / 1000
        if (!isTracking && second != shownSecond) {
            shownSecond = second
            seekBar.progress = position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            elapsedText.text = formatTime(position)
        }
        renderSleepTimer()
    }

    private fun renderSleepTimer() {
        val timer = MusicService.instance?.sleepTimer
        val text = when {
            timer == null -> ""
            timer.endsAtMs == null -> getString(R.string.om_audio_sleep_end_of_song_short)
            else -> {
                // Up to the minute that is still going: "0" would look like it is over.
                val leftMs = (timer.endsAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0)
                getString(R.string.om_audio_sleep_left_format, ((leftMs + 59_999) / 60_000).toInt())
            }
        }
        if (sleepText.text.toString() == text) return
        sleepText.text = text
        sleepText.isVisible = timer != null
        renderButton(sleepIcon, timer != null)
    }

    private fun loadCover(metadata: MediaMetadata, sourceUri: String) {
        coverJob?.cancel()
        coverJob = lifecycleScope.launch {
            val sizePx = minOf(resources.displayMetrics.widthPixels, MAX_COVER_PX)
            val cover = withContext(Dispatchers.IO) {
                SongFiles.loadCover(metadata.artworkData ?: metadata.onlineCover(applicationContext), sourceUri, sizePx)
            }
            if (cover != null) {
                coverView.setPadding(0, 0, 0, 0)
                coverView.setBackgroundColor(Color.TRANSPARENT)
                coverView.scaleType = ImageView.ScaleType.CENTER_CROP
                coverView.setImageBitmap(cover)
            } else {
                // The icon of a song in the style chosen for the file list.
                coverView.setBackgroundColor(palette.cardBg)
                coverView.scaleType = ImageView.ScaleType.FIT_CENTER
                val padding = (NO_COVER_PADDING_DP * resources.displayMetrics.density).toInt()
                coverView.setPadding(padding, padding, padding, padding)
                coverView.setImageResource(FileIconStyles.styled(R.drawable.file_audio_icon))
            }
            applyBackground(cover)
        }
    }

    private fun loadLyrics(mediaItem: MediaItem) {
        val sourceUri = MusicService.sourceUriOf(mediaItem)
        val embedded = MusicService.instance?.embeddedLyrics()
        val song = OnlinePlayback.songOf(mediaItem)
        val durationMs = controller?.duration?.takeIf { it != C.TIME_UNSET } ?: 0
        lyricsJob?.cancel()
        // They take a while to come, and the ones of the song before are not these.
        if (song != null) lyricsPage.setLyrics(null, 0)
        // Their search needs to know how long the song is: it comes back when the tracks are known.
        if (song != null && durationMs == 0L) return
        lyricsJob = lifecycleScope.launch {
            val lyrics = withContext(Dispatchers.IO) {
                if (song != null) embedded?.invoke() ?: OnlinePlayback.loadLyrics(song, durationMs) else SongFiles.loadLyrics(sourceUri, embedded)
            }
            lyricsPage.setLyrics(lyrics, controller?.currentPosition ?: 0)
            Log.i(TAG, "Lyrics lines=${lyrics?.lines?.size ?: 0} synced=${lyrics?.isSynced ?: false}")
        }
    }

    private fun showSpeedDialog() {
        val controller = controller ?: return
        val speeds = SPEEDS
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_audio_speed)
            .setSingleChoiceItems(
                Array(speeds.size) { formatSpeed(speeds[it]) },
                speeds.indexOfFirst { it == controller.playbackParameters.speed }
            ) { dialog, which ->
                controller.setPlaybackSpeed(speeds[which])
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSleepDialog() {
        val service = MusicService.instance ?: return
        val choices = buildList {
            add(getString(R.string.om_audit2_off))
            add(getString(R.string.om_audio_sleep_end_of_song))
            SLEEP_MINUTES.forEach { add(getString(R.string.om_audio_sleep_minutes_format, it)) }
        }
        val timer = service.sleepTimer
        val checked = when {
            timer == null -> 0
            timer.endsAtMs == null -> 1
            // The time left is next to the button; none of these is it any more.
            else -> -1
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.om_audio_sleep_timer)
            .setSingleChoiceItems(choices.toTypedArray(), checked) { dialog, which ->
                when (which) {
                    0 -> service.cancelSleepTimer()
                    1 -> service.sleepAtEndOfSong()
                    else -> service.sleepAfter(SLEEP_MINUTES[which - 2])
                }
                renderSleepTimer()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The two pages, which are always there. */
    private class PageAdapter(private val pages: List<View>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount(): Int = pages.size

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(pages[viewType]) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    companion object {
        private const val TAG = "OMMusic"

        const val EXTRA_ATTACH = "me.zhanghai.android.files.extra.AUDIO_ATTACH"

        private const val STATE_PAGE = "page"
        private const val PAGE_COVER = 0
        private const val PAGE_LYRICS = 1

        private const val PROGRESS_INTERVAL_MS = 250L
        private const val LONG_CLICK_SEEK_MS = 10_000L
        private const val MAX_COVER_PX = 1080
        private const val NO_COVER_PADDING_DP = 56
        private const val COVER_COLOR_SHARE = 0.35f
        private const val NAVIGATION_BAR_SCRIM = 0x66000000

        private val SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f)
        private val SLEEP_MINUTES = intArrayOf(5, 10, 15, 30, 45, 60, 90)

        fun start(context: Context, path: Path) {
            context.startActivity(
                Intent(context, AudioPlayerActivity::class.java).apply { extraPath = path }
            )
        }

        /** The player on the song playing now. */
        fun startAttached(context: Context) {
            context.startActivity(
                Intent(context, AudioPlayerActivity::class.java).putExtra(EXTRA_ATTACH, true)
            )
        }
    }
}
