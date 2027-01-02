/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.extensions.PluginScreen
import me.zhanghai.android.files.music.MusicSource.Companion.toSong
import me.zhanghai.android.files.viewer.audio.AudioPlayerActivity
import me.zhanghai.android.files.viewer.audio.OnlineMusic
import me.zhanghai.android.files.viewer.audio.OnlinePlayback
import java.io.IOException
import java.util.concurrent.Executors

/** YouTube Music, with an account or without one, and the music of the phone, in the player of the app. */
class MusicScreen : PluginScreen {
    private lateinit var host: PluginScreen.Host
    private lateinit var activity: AppCompatActivity
    private lateinit var views: MusicViews
    private lateinit var store: MusicStore
    private lateinit var source: MusicSource
    private lateinit var downloads: MusicDownloads
    private lateinit var frame: FrameLayout
    private lateinit var root: View
    private lateinit var list: RecyclerView
    private var signIn: SignInView? = null
    private val onDownloads = { if (isOpen) show() }
    private lateinit var adapter: MusicAdapter
    private lateinit var tabs: MusicViews.Tabs
    private lateinit var field: EditText
    private lateinit var fieldRow: View
    private var isOpen = false
    private var shownChanges = 0

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = goBack()
    }

    private val place: Place get() = nav.current

    override fun open(host: PluginScreen.Host) {
        this.host = host
        activity = host.activity() as AppCompatActivity
        store = MusicStore.get(activity)
        source = MusicSource.get(activity)
        downloads = MusicDownloads.get(activity)
        downloads.onChange = onDownloads
        views = MusicViews(activity)
        isOpen = true
        build()
        activity.onBackPressedDispatcher.addCallback(activity, back)
        OnlinePlayback.observe(activity) { id ->
            adapter.playingId = id
            // What was played is in the library.
            if (place is Place.Library || place is Place.History) show()
            // And the one before may be whole on the phone now.
            WORKERS.execute { runCatching { downloads.refresh() } }
        }
        go(place)
        downloads.start()
    }

    override fun close() {
        isOpen = false
        if (downloads.onChange === onDownloads) downloads.onChange = null
        closeSignIn()
    }

    private fun build() {
        adapter = MusicAdapter(views, object : MusicAdapter.Listener {
            override fun onItem(item: Item, among: List<Item>) = open(item, among)
            override fun onMenu(item: Item) = menu(item)
            override fun onEnd() = more()
        })
        list = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = this@MusicScreen.adapter
            itemAnimator = null
            setHasFixedSize(true)
            clipToPadding = false
            setPadding(0, 0, 0, views.dp(16))
        }
        field = views.field(MusicTexts.HINT.get(), onType = ::type, onSearch = ::search)
        fieldRow = views.fieldRow(field) { search(field.text.toString()) }
        tabs = views.tabs(
            listOf(MusicIcon.HOME to MusicTexts.HOME, MusicIcon.SEARCH to MusicTexts.SEARCH, MusicIcon.LIBRARY to MusicTexts.LIBRARY)
        ) { index -> go(nav.select(index)) }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(views.palette.screenBg)
            addView(fieldRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(OnlinePlayback.createBar(activity))
            addView(tabs.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, views.dp(56)))
        }
        this.root = root
        frame = FrameLayout(activity).apply {
            setBackgroundColor(views.palette.bottomBarBg)
            addView(root)
        }
        activity.setContentView(frame)
        views.fitSystemBars(frame, root, tabs.view)
    }

    // Where the person is.

    private fun go(place: Place) {
        val isField = place is Place.Search
        fieldRow.visibility = if (isField) View.VISIBLE else View.GONE
        tabs.select(nav.tab)
        if (isField) {
            if (field.text.toString() != (place as Place.Search).query) {
                isTyping = false
                field.setText(place.query)
                field.setSelection(field.length())
                isTyping = true
            }
            if (place.query.isEmpty()) {
                field.requestFocus()
                field.post { keyboard()?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
            }
        } else {
            hideKeyboard()
        }
        start(place)
        show()
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(place.position, place.offset)
    }

    private fun enter(place: Place) {
        remember()
        nav.push(place)
        go(place)
    }

    private fun remember() {
        val layout = list.layoutManager as LinearLayoutManager
        place.position = layout.findFirstVisibleItemPosition().coerceAtLeast(0)
        place.offset = layout.findViewByPosition(place.position)?.top ?: 0
    }

    private fun goBack() {
        signIn?.let { page ->
            if (page.canGoBack()) page.goBack() else closeSignIn()
            return
        }
        val previous = nav.pop()
        if (previous == null) activity.finish() else go(previous)
    }

    private fun keyboard() = activity.getSystemService(InputMethodManager::class.java)

    private fun hideKeyboard() {
        keyboard()?.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }

    // What is asked for.

    /** What a place needs, the first time that it is seen, or if it could not be had. */
    private fun start(place: Place) {
        if (place.isLoading || place.pages.isNotEmpty() && !place.isOld()) return
        when (place) {
            is Place.Home -> {
                if (place.kept.isEmpty()) place.kept = store.quickPicks().map { it.toItem() }
                load(place, { source.youTube.home() }) {
                    place.replace(it)
                    // They are not on the first page.
                    findQuickPicks(place, YouTube.QUICK_PAGES)
                }
            }
            is Place.Open -> load(place, { source.youTube.browse(place.item.id) }) { place.replace(it) }
            is Place.Search -> if (place.isAsked) load(place, { source.youTube.search(place.query, place.filter) }) { place.replace(it) }
            is Place.Folders -> load(place, { MusicSource.folders(activity.applicationContext) }) { place.folders = it }
            else -> {}
        }
    }

    private fun findQuickPicks(place: Place.Home, pagesLeft: Int) {
        val quick = place.quick
        if (quick != null) {
            store.setQuickPicks(quick.items.map { it.toSong() })
        } else if (pagesLeft > 0) {
            next(place) { findQuickPicks(place, pagesLeft - 1) }
        }
    }

    private fun more() {
        if (place.error == null) next(place) {}
    }

    private fun next(place: Place, then: () -> Unit) {
        val token = place.pages.lastOrNull()?.next ?: return
        if (place.isLoading) return
        load(place, { source.youTube.next(if (place is Place.Search) "search" else "browse", token) }) {
            place.pages += it
            then()
            paged(place, it)
        }
    }

    private fun <T> load(place: Place, work: () -> T, done: (T) -> Unit) {
        place.isLoading = true
        place.error = null
        val request = ++place.request
        WORKERS.execute {
            val result = runCatching(work)
            MAIN.post {
                // Another thing was asked for meanwhile, like another search.
                if (request != place.request) return@post
                place.isLoading = false
                result.onSuccess(done).onFailure {
                    Log.w("OMMusic", "Loading", it)
                    // To play all, those that there are.
                    paged(place, null)
                    place.error = when (it) {
                        is YouTube.Failure -> it.message
                        is IOException -> MusicTexts.OFFLINE.get()
                        else -> it.toString()
                    }
                }
                if (isOpen && place === this.place) show()
            }
        }
    }

    // The search.

    private var isTyping = true

    private fun type(text: String) {
        val place = place as? Place.Search ?: return
        if (!isTyping || text == place.query) return
        place.query = text
        place.isAsked = false
        place.clear()
        MAIN.removeCallbacks(suggest)
        if (text.isBlank()) place.suggestions = emptyList() else MAIN.postDelayed(suggest, 250)
        show()
    }

    private val suggest = Runnable {
        val place = place as? Place.Search ?: return@Runnable
        val query = place.query
        if (!isOpen || place.isAsked || query.isBlank()) return@Runnable
        load(place, { source.youTube.suggestions(query) }) { place.suggestions = it }
    }

    private fun search(text: String) {
        val place = place as? Place.Search ?: return
        if (text.isBlank()) return
        MAIN.removeCallbacks(suggest)
        place.query = text.trim()
        place.isAsked = true
        place.clear()
        isTyping = false
        field.setText(place.query)
        field.setSelection(field.length())
        isTyping = true
        hideKeyboard()
        start(place)
        show()
        list.scrollToPosition(0)
    }

    private fun filter(filter: YouTube.Filter) {
        val place = place as? Place.Search ?: return
        if (filter == place.filter) return
        place.filter = filter
        place.clear()
        if (place.query.isNotBlank()) place.isAsked = true
        start(place)
        show()
    }

    // What is seen.

    private fun show() {
        shownChanges = store.changes
        val place = place
        val rows = ArrayList<Row>()
        when (place) {
            is Place.Home -> home(place, rows)
            is Place.Search -> results(place, rows)
            is Place.Library -> library(rows)
            is Place.Open -> opened(place, rows)
            is Place.Favorites -> songs(rows, MusicTexts.FAVORITES.get(), store.favorites(), true)
            is Place.Stored -> stored(rows)
            is Place.History -> songs(rows, MusicTexts.HISTORY.get(), store.history()) {
                rows += Row.Buttons(listOf(Button(MusicIcon.CLOSE, MusicTexts.CLEAR.get()) { store.clearHistory(); show() }))
            }
            is Place.Own -> own(place, rows)
            is Place.Folders -> folders(place, rows)
            is Place.Folder -> songs(rows, place.path.substringAfterLast('/'), place.songs)
        }
        place.error?.let { rows += Row.Message(it, Button(MusicIcon.REFRESH, MusicTexts.RETRY.get()) { retry() }) }
        if (place.isLoading) rows += Row.Loading
        adapter.submit(rows)
    }

    private fun retry() {
        val place = place
        place.error = null
        if (place.pages.isEmpty()) start(place) else next(place) {}
        show()
    }

    private fun home(place: Place.Home, rows: MutableList<Row>) {
        rows += Row.Title(MusicTexts.HOME.get(), Button(MusicIcon.REFRESH, MusicTexts.REFRESH.get()) {
            place.clear()
            start(place)
            show()
        }, Button(MusicIcon.OUT, MusicTexts.BACK.get()) { activity.finish() })
        val account = source.youTube.account
        if (!account.isIn) {
            rows += Row.Link(MusicIcon.PERSON, MusicTexts.SIGN_IN.get(), MusicTexts.SIGN_IN_D.get()) { askSignIn() }
        } else if (account.isExpired) {
            rows += Row.Message(MusicTexts.EXPIRED.get(), Button(MusicIcon.PERSON, MusicTexts.SIGN_IN.get()) { askSignIn() })
        }
        // Once something was heard: before, there is nothing to choose by.
        if (!store.isAutomaticAnswered && store.heard().isNotEmpty()) {
            rows += Row.Message(
                MusicTexts.AUTOMATIC_ASK.get(store.spaceMb), Button(MusicIcon.DOWNLOAD, MusicTexts.YES.get()) { setAutomatic(true) },
                Button(null, MusicTexts.NO.get()) { setAutomatic(false) }
            )
        }
        if (place.error != null && downloads.stored.isNotEmpty()) rows += storedLink()
        val quick = place.quick?.items ?: place.kept
        if (quick.isNotEmpty()) {
            rows += Row.Header(MusicTexts.QUICK_PICKS.get(), Button(MusicIcon.PLAY, MusicTexts.PLAY_ALL.get()) { play(quick, 0) })
            rows += Row.Columns.of(quick.map { entry(it, quick) })
        }
        for (shelf in place.shelves) if (shelf !== place.quick) shelf(shelf, rows, true)
    }

    /** The songs are one under the other, or [inColumns] at home, where there are many shelves. */
    private fun shelf(shelf: Shelf, rows: MutableList<Row>, inColumns: Boolean = false) {
        if (shelf.isSongs) {
            if (shelf.title.isNotEmpty()) rows += Row.Header(shelf.title, Button(MusicIcon.PLAY, MusicTexts.PLAY_ALL.get()) { play(shelf.items, 0) })
            val entries = shelf.items.map { entry(it, shelf.items) }
            rows += if (inColumns) Row.Columns.of(entries) else entries
        } else {
            if (shelf.title.isNotEmpty()) rows += Row.Header(shelf.title, null)
            rows += Row.Cards(shelf.items)
        }
    }

    private fun results(place: Place.Search, rows: MutableList<Row>) {
        if (!place.isAsked) {
            for (text in place.suggestions) rows += Row.Link(MusicIcon.SEARCH, text, "") { search(text) }
            return
        }
        rows += Row.Choices(
            listOf(MusicTexts.SONGS, MusicTexts.ALBUMS, MusicTexts.ARTISTS, MusicTexts.PLAYLISTS).map { it.get() }, place.filter.ordinal
        ) { filter(YouTube.Filter.entries[it]) }
        val items = place.shelves.flatMap { it.items }
        // A song found is played with its radio after it, not with the other results.
        for (item in items) rows += entry(item, if (item.kind == Item.Kind.SONG) listOf(item) else items)
        if (items.isEmpty() && !place.isLoading && place.error == null) rows += Row.Message(MusicTexts.NOT_FOUND.get(), null)
    }

    private fun library(rows: MutableList<Row>) {
        rows += Row.Title(MusicTexts.LIBRARY.get(), null)
        val account = source.youTube.account
        if (account.isIn) {
            rows += Row.Link(MusicIcon.PERSON, account.name.orEmpty(), MusicTexts.SIGN_OUT.get()) { askSignOut() }
            for ((icon, text, id) in listOf(
                Triple(MusicIcon.HEART, MusicTexts.LIKED, MusicSource.LIKED), Triple(MusicIcon.LIST, MusicTexts.YOUR_PLAYLISTS, "${ACCOUNT}liked_playlists"),
                Triple(MusicIcon.ALBUM, MusicTexts.YOUR_ALBUMS, "${ACCOUNT}liked_albums")
            )) rows += Row.Link(icon, text.get(), "") { enter(Place.Open(Item(Item.Kind.PLAYLIST, id, text.get(), "", null))) }
            rows += Row.Header(MusicTexts.ON_PHONE.get(), null)
        } else {
            rows += Row.Link(MusicIcon.PERSON, MusicTexts.SIGN_IN.get(), MusicTexts.SIGN_IN_D.get()) { askSignIn() }
        }
        rows += storedLink()
        rows += Row.Link(MusicIcon.HEART, MusicTexts.FAVORITES.get(), MusicTexts.COUNT.get(store.favorites().size)) { enter(Place.Favorites()) }
        rows += Row.Link(MusicIcon.HISTORY, MusicTexts.HISTORY.get(), MusicTexts.COUNT.get(store.history().size)) { enter(Place.History()) }
        rows += Row.Link(MusicIcon.PHONE, MusicTexts.ON_PHONE.get(), "") { enter(Place.Folders()) }
        rows += Row.Header(MusicTexts.MY_PLAYLISTS.get(), Button(MusicIcon.ADD, MusicTexts.NEW_PLAYLIST.get()) {
            askName(MusicTexts.NEW_PLAYLIST.get(), "") { store.createPlaylist(it, emptyList()); show() }
        })
        for (p in store.playlists()) rows += Row.Link(MusicIcon.LIST, p.name, MusicTexts.COUNT.get(p.songs.size)) { enter(Place.Own(p.id)) }
        rows += Row.Header(MusicTexts.OPTIONS.get(), null)
        rows += Row.Check(MusicTexts.ENDLESS.get(), "", store.isEndless) { store.isEndless = it }
        rows += Row.Check(MusicTexts.LIGHT.get(), MusicTexts.LIGHT_D.get(), store.isLight) { store.isLight = it }
        if (account.isIn) rows += Row.Check(MusicTexts.REPORT.get(), MusicTexts.REPORT_D.get(), account.isReporting) { account.isReporting = it }
        rows += Row.Message(MusicTexts.ABOUT.get(), null)
    }

    private fun opened(place: Place.Open, rows: MutableList<Row>) {
        val first = place.pages.firstOrNull()
        val songs = place.pages.flatMap { it.songs }
        val title = first?.title?.ifEmpty { null } ?: place.item.title
        val coverUrl = first?.coverUrl ?: place.item.coverUrl
        rows += if (coverUrl == null) Row.Title(title, null) else Row.Top(title, first?.subtitle?.ifEmpty { null } ?: place.item.subtitle, coverUrl)
        if (songs.isNotEmpty()) {
            rows += playButtons(songs) { shuffleAll(place) }
            // The page of an artist has some of their songs, and not a list.
            if (place.item.kind != Item.Kind.ARTIST) rows += keepAll(songs)
        }
        if (place.item.id.startsWith(ACCOUNT)) {
            val items = place.shelves.flatMap { it.items }
            for (item in items) rows += entry(item, items)
        } else for (page in place.pages) for (shelf in page.shelves) {
            if (shelf.isSongs) {
                if (shelf.title.isNotEmpty()) rows += Row.Header(shelf.title, null)
                for (item in shelf.items) rows += entry(item, songs)
            } else {
                shelf(shelf, rows)
            }
        }
        if (songs.isEmpty() && place.shelves.isEmpty() && !place.isLoading && place.error == null) rows += Row.Message(MusicTexts.NOTHING.get(), null)
    }

    private fun own(place: Place.Own, rows: MutableList<Row>) {
        val playlist = store.playlist(place.id) ?: return
        songs(rows, playlist.name, playlist.songs, true) {
            rows += Row.Buttons(listOf(
                Button(null, MusicTexts.RENAME.get()) { askName(MusicTexts.RENAME.get(), playlist.name) { store.renamePlaylist(place.id, it); show() } },
                Button(null, MusicTexts.DELETE.get()) {
                    MaterialAlertDialogBuilder(activity).setTitle(playlist.name).setMessage(MusicTexts.DELETE_ASK.get())
                        .setPositiveButton(MusicTexts.DELETE.get()) { _, _ -> store.deletePlaylist(place.id); goBack() }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            ))
        }
    }

    private fun folders(place: Place.Folders, rows: MutableList<Row>) {
        rows += Row.Title(MusicTexts.ON_PHONE.get(), null)
        val folders = place.folders ?: return
        if (folders.isEmpty()) rows += Row.Message(MusicTexts.NOTHING.get(), null)
        for ((path, songs) in folders) {
            rows += Row.Link(MusicIcon.FOLDER, path.substringAfterLast('/'), MusicTexts.COUNT.get(songs.size) + " · " + path) { enter(Place.Folder(path, songs)) }
        }
    }

    private fun songs(rows: MutableList<Row>, title: String, songs: List<OnlineMusic.Song>, canKeep: Boolean = false, extra: () -> Unit = {}) {
        val items = songs.map { it.toItem() }
        rows += Row.Title(title, null)
        if (items.isEmpty()) rows += Row.Message(MusicTexts.NOTHING.get(), null) else rows += playButtons(items)
        if (canKeep && items.any { MusicSource.pathOf(it.id) == null }) rows += keepAll(items)
        for (item in items) rows += entry(item, items)
        extra()
    }

    private fun entry(item: Item, among: List<Item>) = Row.Entry(item, among, item.id in downloads.stored)

    private fun storedLink(): Row {
        val stored = downloads.stored
        return Row.Link(MusicIcon.DOWNLOAD, MusicTexts.ON_HAND.get(), MusicTexts.ON_HAND_D.get(stored.size, stored.values.sum() / MB)) { enter(Place.Stored()) }
    }

    /** What can be heard without a connection, and how it gets there. */
    private fun stored(rows: MutableList<Row>) {
        rows += Row.Title(MusicTexts.ON_HAND.get(), null)
        rows += Row.Check(MusicTexts.AUTOMATIC.get(), MusicTexts.AUTOMATIC_D.get(), store.isAutomatic) { setAutomatic(it) }
        if (store.isAutomatic) rows += Row.Check(MusicTexts.ANY_NETWORK.get(), "", store.isAnyNetwork) { store.isAnyNetwork = it; downloads.start() }
        rows += Row.Header(MusicTexts.SPACE.get(), null)
        rows += Row.Choices(SPACES.map { if (it < 1024) "$it MB" else "${it / 1024} GB" }, SPACES.indexOf(store.spaceMb)) {
            store.spaceMb = SPACES[it]
            downloads.startOver()
            show()
        }
        val waiting = downloads.waiting()
        if (waiting > 0) rows += Row.Message(MusicTexts.WAITING.get(waiting), null)
        val stored = downloads.stored
        val all = LinkedHashMap<String, OnlineMusic.Song>()
        // First those that the person chose, and last those that are here only because they were heard.
        for ((song, _) in store.kept().sortedBy { it.second }) all[song.id] = song
        for (song in store.history() + store.heard().map { it.song }) if (song.id !in all) all[song.id] = song
        val items = all.values.filter { it.id in stored }.map { it.toItem() }
        if (items.isEmpty()) {
            rows += Row.Message(MusicTexts.NOTHING.get(), null)
            return
        }
        rows += Row.Header(MusicTexts.ON_HAND_D.get(stored.size, stored.values.sum() / MB), null)
        rows += playButtons(items)
        for (item in items) rows += entry(item, items)
        rows += Row.Buttons(listOf(Button(MusicIcon.CLOSE, MusicTexts.REMOVE_ALL.get()) {
            MaterialAlertDialogBuilder(activity).setTitle(MusicTexts.REMOVE_ALL.get()).setMessage(MusicTexts.REMOVE_ALL_ASK.get())
                .setPositiveButton(MusicTexts.DELETE.get()) { _, _ -> downloads.remove(downloads.stored.keys + store.kept().map { it.first.id }) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }))
    }

    private fun setAutomatic(isOn: Boolean) {
        store.isAutomatic = isOn
        if (isOn) downloads.startOver() else downloads.start()
        show()
    }

    /** To have a whole list on the phone. */
    private fun keepAll(items: List<Item>): Row {
        val songs = items.filter { MusicSource.pathOf(it.id) == null }
        val here = songs.count { it.id in downloads.stored }
        val place = place
        return Row.Check(MusicTexts.KEEP.get(), MusicTexts.KEEP_D.get(here, songs.size), songs.all { store.isAsked(it.id) }) { isOn ->
            if (isOn) {
                store.keep(songs.map { it.toSong() }, isAutomatic = false)
                if (place.pages.lastOrNull()?.next != null) withRest(place) { page ->
                    if (page != null) {
                        store.keep(page.songs.map { it.toSong() }, isAutomatic = false)
                        downloads.start()
                    }
                    true
                }
                downloads.start()
            } else {
                place.onPages.clear()
                downloads.remove(songs.map { it.id })
            }
            show()
        }
    }

    // The account.

    private fun askSignIn() {
        MaterialAlertDialogBuilder(activity).setTitle(MusicTexts.SIGN_IN.get()).setMessage(MusicTexts.SIGN_IN_ASK.get())
            .setPositiveButton(MusicTexts.CONTINUE.get()) { _, _ -> showSignIn() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showSignIn() {
        closeSignIn()
        val page = try {
            SignInView(activity) { cookie -> MAIN.post { signedIn(cookie) } }
        } catch (e: RuntimeException) {
            // There are phones without the component of Android that shows pages.
            Log.w("OMMusic", "Sign in", e)
            return host.toast(e.message ?: e.toString())
        }
        signIn = page
        // Covered, so a screen reader does not read it either.
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        frame.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(root.paddingLeft, root.paddingTop, root.paddingRight, 0)
        })
        page.requestFocus()
    }

    private fun closeSignIn() {
        val page = signIn ?: return
        signIn = null
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        frame.removeView(page)
        page.close()
    }

    private fun signedIn(cookie: String) {
        if (signIn == null) return
        hideKeyboard()
        closeSignIn()
        host.toast(MusicTexts.SIGNING_IN.get())
        WORKERS.execute {
            val result = runCatching { source.youTube.signIn(cookie) }
            MAIN.post {
                if (!isOpen) return@post
                result.onSuccess { host.toast(MusicTexts.SIGNED_IN.get(source.youTube.account.name.orEmpty())) }
                    .onFailure {
                        Log.w("OMMusic", "Sign in", it)
                        host.toast(if (it is IOException && it !is YouTube.Failure) MusicTexts.OFFLINE.get() else it.message ?: it.toString())
                    }
                renew()
            }
        }
    }

    private fun askSignOut() {
        MaterialAlertDialogBuilder(activity).setTitle(MusicTexts.SIGN_OUT.get()).setMessage(MusicTexts.SIGN_OUT_ASK.get())
            .setPositiveButton(MusicTexts.SIGN_OUT.get()) { _, _ ->
                source.youTube.account.end()
                renew()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** What was seen was for somebody else. */
    private fun renew() {
        store.setQuickPicks(null)
        nav.renew()
        go(place)
    }

    private fun playButtons(songs: List<Item>, shuffle: () -> Unit = { play(songs.shuffled(), 0) }) = Row.Buttons(listOf(
        Button(MusicIcon.PLAY, MusicTexts.PLAY_ALL.get()) { play(songs, 0) },
        Button(MusicIcon.SHUFFLE, MusicTexts.SHUFFLE.get(), shuffle)
    ))

    // What is done.

    private fun open(item: Item, among: List<Item>) {
        if (item.kind != Item.Kind.SONG) return enter(Place.Open(item))
        val songs = among.filter { it.kind == Item.Kind.SONG }
        play(songs, songs.indexOfFirst { it === item }.coerceAtLeast(0))
    }

    private fun play(songs: List<Item>, index: Int, isWhole: Boolean = false) {
        playing++
        OnlinePlayback.play(activity, source, songs.map { it.toSong() }, index)
        // It starts now with those that there are, and the rest of a long list goes after them.
        val place = place as? Place.Open ?: return
        if (isWhole || songs.size < 2 || place.pages.lastOrNull()?.next == null) return
        val mine = playing
        withRest(place) { page ->
            if (mine != playing) return@withRest false
            if (page != null) OnlinePlayback.enqueue(page.songs.map { it.toSong() }, false)
            true
        }
    }

    /** All of a long list has a chance, so it is asked for first. */
    private fun shuffleAll(place: Place.Open) {
        val mine = ++playing
        fun start() = play(place.pages.flatMap { it.songs }.shuffled(), 0, true)
        if (place.pages.lastOrNull()?.next == null) return start()
        withRest(place) { page ->
            if (mine != playing) return@withRest false
            if (page == null || page.next == null || place.pages.size >= MAX_PAGES) start()
            true
        }
        show()
    }

    /** Asks for the pages left, one after another, while [onPage] says so. Null: no more could be had. */
    private fun withRest(place: Place, onPage: (Page?) -> Boolean) {
        place.onPages += onPage
        next(place) {}
    }

    private fun paged(place: Place, page: Page?) {
        place.onPages.removeAll { onPage -> !onPage(page) }
        if (page?.next == null || place.pages.size >= MAX_PAGES) place.onPages.clear() else if (place.onPages.isNotEmpty()) next(place) {}
    }

    private fun menu(item: Item) {
        if (item.kind != Item.Kind.SONG) return
        val song = item.toSong()
        val isFavorite = store.isFavorite(song.id)
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (OnlinePlayback.currentId() != null) {
            actions += MusicTexts.PLAY_NEXT.get() to { enqueue(song, true) }
            actions += MusicTexts.ADD_TO_QUEUE.get() to { enqueue(song, false) }
        }
        if (MusicSource.pathOf(song.id) == null) actions += MusicTexts.RADIO.get() to { play(listOf(item), 0) }
        actions += (if (isFavorite) MusicTexts.REMOVE_FAVORITE else MusicTexts.ADD_FAVORITE).get() to { source.setFavorite(song, !isFavorite); refresh() }
        actions += MusicTexts.ADD_TO_PLAYLIST.get() to { choosePlaylist(song) }
        if (MusicSource.pathOf(song.id) == null) {
            val isAsked = store.isAsked(song.id)
            if (!isAsked) actions += MusicTexts.DOWNLOAD.get() to {
                store.keep(listOf(song), isAutomatic = false)
                downloads.start()
                if (song.id !in downloads.stored) host.toast(MusicTexts.WAITING.get(downloads.waiting()))
                refresh()
            }
            if (isAsked || song.id in downloads.stored) actions += MusicTexts.REMOVE_DOWNLOAD.get() to { downloads.remove(listOf(song.id)) }
        }
        (place as? Place.Own)?.let { own ->
            actions += MusicTexts.REMOVE_FROM_PLAYLIST.get() to { store.removeFromPlaylist(own.id, song.id); refresh() }
        }
        MaterialAlertDialogBuilder(activity).setTitle(item.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    /** Only if what is on the screen is of the library. */
    private fun refresh() {
        if (store.changes != shownChanges && place.isOfLibrary) {
            remember()
            show()
        }
    }

    private fun enqueue(song: OnlineMusic.Song, isNext: Boolean) {
        if (OnlinePlayback.enqueue(listOf(song), isNext)) host.toast(MusicTexts.ADDED.get(song.title))
    }

    private fun choosePlaylist(song: OnlineMusic.Song) {
        val playlists = store.playlists()
        val names = listOf("+ " + MusicTexts.NEW_PLAYLIST.get()) + playlists.map { it.name }
        MaterialAlertDialogBuilder(activity).setTitle(MusicTexts.ADD_TO_PLAYLIST.get()).setItems(names.toTypedArray()) { _, which ->
            if (which == 0) {
                askName(MusicTexts.NEW_PLAYLIST.get(), "") { name ->
                    store.createPlaylist(name, listOf(song))
                    host.toast(MusicTexts.ADDED.get(song.title))
                }
            } else {
                val count = store.addToPlaylist(playlists[which - 1].id, listOf(song))
                host.toast(if (count > 0) MusicTexts.ADDED.get(song.title) else MusicTexts.ALREADY.get())
            }
        }.show()
    }

    private fun askName(title: String, name: String, then: (String) -> Unit) {
        val input = EditText(activity).apply {
            setText(name)
            setSelection(name.length)
            hint = MusicTexts.NAME.get()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val frame = FrameLayout(activity).apply {
            setPadding(views.dp(24), views.dp(8), views.dp(24), 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(title).setView(frame)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) then(text)
            }
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    /** A place, with what was got for it: going back, or turning the phone, asks for nothing. */
    internal sealed class Place {
        val pages = ArrayList<Page>()
        var isLoading = false
        var error: String? = null
        var request = 0

        /** Told each page that comes, or null when it could not, while they want a whole list: until they say no. */
        val onPages = ArrayList<(Page?) -> Boolean>()
        var position = 0
        var offset = 0
        private var loadedAt = 0L

        val shelves: List<Shelf> get() = pages.flatMap { it.shelves }
        open val isOfLibrary: Boolean get() = false

        fun isOld() = System.currentTimeMillis() - loadedAt > 3_600_000

        fun replace(page: Page) {
            pages.clear()
            pages += page
            loadedAt = System.currentTimeMillis()
        }

        fun clear() {
            pages.clear()
            onPages.clear()
            error = null
            isLoading = false
            request++
        }

        class Home : Place() {
            /** The quick picks of the last time, until there are others. */
            var kept: List<Item> = emptyList()
            val quick: Shelf? get() = pages.firstNotNullOfOrNull { page -> page.shelves.firstOrNull { it.isQuick } }
        }

        class Search : Place() {
            var query = ""
            var filter = YouTube.Filter.SONGS
            /** What is written was searched for, and is not being written. */
            var isAsked = false
            var suggestions: List<String> = emptyList()
        }

        class Open(val item: Item) : Place()

        class Folders : Place() {
            var folders: Map<String, List<OnlineMusic.Song>>? = null
        }

        class Folder(val path: String, val songs: List<OnlineMusic.Song>) : Place()

        sealed class OfLibrary : Place() {
            override val isOfLibrary: Boolean get() = true
        }

        class Library : OfLibrary()
        class Favorites : OfLibrary()
        class History : OfLibrary()
        class Stored : OfLibrary()
        class Own(val id: Long) : OfLibrary()
    }

    /** Each tab with what was opened in it. */
    internal class Nav {
        private val stacks = listOf(arrayListOf<Place>(Place.Home()), arrayListOf<Place>(Place.Search()), arrayListOf<Place>(Place.Library()))
        var tab = 0
            private set

        val current: Place get() = stacks[tab].last()

        /** Chosen again, a tab goes back to its start. */
        fun select(index: Int): Place {
            if (index == tab) while (stacks[tab].size > 1) stacks[tab].removeAt(stacks[tab].size - 1)
            tab = index
            return current
        }

        /** Back to the start of each one, with nothing of what was got. */
        fun renew() {
            for (stack in stacks) {
                while (stack.size > 1) stack.removeAt(stack.size - 1)
                stack[0].clear()
                (stack[0] as? Place.Home)?.kept = emptyList()
            }
        }

        fun push(place: Place) {
            stacks[tab] += place
        }

        /** Null from the start of the first one: there is nowhere else to go back to. */
        fun pop(): Place? {
            if (stacks[tab].size > 1) {
                stacks[tab].removeAt(stacks[tab].size - 1)
            } else {
                if (tab == 0) return null
                tab = 0
            }
            return current
        }
    }

    companion object {
        /** How the pages of what is in the account start. */
        private const val ACCOUNT = "FEmusic_"
        private const val MB = 1024 * 1024L
        private val SPACES = listOf(256, 512, 1024, 2048, 5120, 10240, 20480)

        /** Of about 100 songs. */
        private const val MAX_PAGES = 50

        /** Goes up each time that something else is played. */
        private var playing = 0
        private val MAIN = Handler(Looper.getMainLooper())
        private val WORKERS = Executors.newFixedThreadPool(3) { Thread(it, "OMMusicPlugin").apply { isDaemon = true } }

        /** While the app lives, as the music. */
        private val nav = Nav()

        private fun OnlineMusic.Song.toItem() = Item(Item.Kind.SONG, id, title, artist.orEmpty(), coverUrl, artist, album)
    }
}
