/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.localsend

import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.Formatter
import android.widget.EditText
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.extensions.OmPluginScreenActivity
import me.zhanghai.android.files.extensions.OmPluginService
import me.zhanghai.android.files.extensions.PluginScreen
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.util.concurrent.Executors

/** Three pages, as in LocalSend: receiving; what is sent, and to whom; and the settings. */
class LocalSendScreen : PluginScreen {
    private lateinit var host: PluginScreen.Host
    private lateinit var activity: AppCompatActivity
    private lateinit var node: Node
    private lateinit var views: Views
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var isOpen = false
    private val observer = Observer<OmPluginService.Status> { show() }
    private val rows = HashMap<Transfer, Views.Progress>()

    private lateinit var tabs: Views.Tabs
    private lateinit var scroll: ScrollView
    private lateinit var pickFiles: ActivityResultLauncher<Unit>
    private lateinit var pickMedia: ActivityResultLauncher<Unit>
    private lateinit var pickFolder: ActivityResultLauncher<Unit>
    private lateinit var pickTarget: ActivityResultLauncher<Unit>

    override fun open(host: PluginScreen.Host) {
        this.host = host
        activity = host.activity() as AppCompatActivity
        node = Node.get(activity)
        views = Views(activity)
        isOpen = true
        current = this
        build()
        val files = OmPluginScreenActivity.chosenFiles
        if (files.isNotEmpty()) {
            OmPluginScreenActivity.chosenFiles = emptyList()
            tab = SEND
            chosen = null
            add { Chosen.Counter(files).count() }
        }
        host.busy(Texts.LOOKING.get())
        // Also when it comes back, and not while something else is in front.
        (activity as LifecycleOwner).lifecycle.addObserver(life)
    }

    /** The bar goes below what the app draws, and takes from it the place of the bar of the system. */
    private fun build() {
        val page = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as LinearLayout
        scroll = page.getChildAt(1) as ScrollView
        tabs = views.Tabs(
            listOf(Views.Icon.WIFI to Texts.RECEIVE.get(), Views.Icon.SEND to Texts.SEND.get(), Views.Icon.SETTINGS to Texts.SETTINGS.get())
        ) { go(it) }
        page.addView(tabs.view)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, 0, bars.right, 0)
            tabs.view.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(scroll)
        // What is chosen also comes when Android closed this screen meanwhile: they have a name.
        val results = activity.activityResultRegistry
        pickFiles = results.register("localsend_files", PickFiles("*/*")) { addPaths(it) }
        pickMedia = results.register("localsend_media", PickFiles("image/*", "video/*")) { addPaths(it) }
        pickFolder = results.register("localsend_folder", PickFolder()) { if (it != null) addPaths(listOf(it)) }
        pickTarget = results.register("localsend_target", PickFolder()) { if (it != null) setFolder(it) }
    }

    private fun go(index: Int) {
        if (index == tab) return
        tab = index
        show()
        scroll.scrollTo(0, 0)
    }

    private val life = object : LifecycleEventObserver {
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event == Lifecycle.Event.ON_START) start() else if (event == Lifecycle.Event.ON_STOP) stop()
        }
    }
    @Volatile
    private var isStarted = false
    // One after the other: what was started is always let go.
    private val order = Executors.newSingleThreadExecutor()

    private fun start() {
        isStarted = true
        order.execute {
            val error = runCatching { node.use(this) }.exceptionOrNull()
            main.post {
                if (!isStarted) return@post
                // What is there can be the wait, or the error of another time.
                shown = null
                if (error != null) {
                    host.clear()
                    host.card(PluginScreen.BAD, "LocalSend", error.message ?: error.toString())
                    return@post
                }
                node.onChange = ::showSoon
                OmPluginService.status.observeForever(observer)
                node.look(false)
            }
        }
    }

    private fun stop() {
        isStarted = false
        // Not what counts the files, which goes on.
        main.removeCallbacks(showLater)
        main.removeCallbacks(tick)
        node.onChange = null
        OmPluginService.status.removeObserver(observer)
        order.execute { node.release(this) }
    }

    override fun close() {
        isOpen = false
        if (current === this) current = null
        for (launcher in listOf(pickFiles, pickMedia, pickFolder, pickTarget)) launcher.unregister()
        (activity as LifecycleOwner).lifecycle.removeObserver(life)
        if (isStarted) stop()
        order.shutdown()
    }

    private fun addPaths(paths: List<Path>) {
        val new = paths.filter { chosen?.has(it) != true }
        if (new.isNotEmpty()) add { Chosen.Counter(new).count() }
    }

    /** What [find] brings, which can take long, goes with the rest. It stays when the phone is turned. */
    private fun add(find: () -> Chosen?) {
        ++counting
        show()
        Thread({
            val result = runCatching(find)
            main.post {
                --counting
                val new = result.getOrNull()
                if (new != null) chosen = chosen?.plus(new) ?: new
                val screen = current ?: return@post
                if (new == null) screen.host.toast(result.exceptionOrNull()?.let { it.message ?: it.toString() } ?: Texts.EMPTY_CLIPBOARD.get())
                screen.show()
            }
        }, "om-localsend-count").start()
    }

    private val showLater = Runnable { show() }

    /** Many changes at once are shown once. */
    private fun showSoon() {
        main.removeCallbacks(showLater)
        main.postDelayed(showLater, 120)
    }

    /** What is on the screen now. */
    private var shown: List<Any?>? = null

    /**
     * Only what is new is drawn again: a finger that is on a row when it is taken away touches
     * nothing, and while something is sent this is called each second.
     */
    private fun show() {
        if (!isOpen) return
        val store = node.store
        val status = OmPluginService.status.value!!
        // What starts to come in is shown, unless something is being sent.
        val running = node.transfers.filter { !it.isOver }
        val incoming = running.firstOrNull { !it.isSending }
        if (incoming != null && incoming !== followed) {
            followed = incoming
            if (running.none { it.isSending }) tab = RECEIVE
        }
        val state = listOf(
            tab, counting, chosen, node.devices, node.transfers.map { it to it.state }, node.lastReceived, node.isReceiving, status.pluginId,
            status.error, store.alias, store.folder, store.pin, Discovery.ownAddresses()
        )
        if (state == shown) return
        shown = state
        host.clear()
        rows.clear()
        main.removeCallbacks(tick)
        tabs.select(tab)
        when (tab) {
            RECEIVE -> showReceive()
            SEND -> showSend()
            SETTINGS -> showSettings()
        }
    }

    private fun showSend() {
        host.heading(Texts.SELECTION.get())
        host.view(views.tiles(
            views.tile(Views.Icon.FILE, Texts.FILE.get()) { pickFiles.launch(Unit) },
            views.tile(Views.Icon.MEDIA, Texts.MEDIA.get()) { pickMedia.launch(Unit) },
            views.tile(Views.Icon.PASTE, Texts.PASTE.get()) { paste() }
        ))
        host.view(views.tiles(
            views.tile(Views.Icon.TEXT, Texts.ONE_TEXT.get()) { writeText() },
            views.tile(Views.Icon.FILES, Texts.ONE_FOLDER.get()) { pickFolder.launch(Unit) },
            views.tile(Views.Icon.APPS, Texts.APP.get()) {
                AppList(activity, views) { label, apks -> add { Chosen.app(label, apks) } }.show()
            }
        ))
        val chosen = chosen
        host.view(when {
            counting > 0 -> views.card(views.row(Views.Icon.FILES, Texts.COUNTING.get(), null))
            chosen == null -> views.text(Texts.HOW.get(), 12.5f).apply { setPadding(views.dp(4), 0, views.dp(4), 0) }
            else -> views.card(views.row(
                if (chosen.text != null) Views.Icon.EDIT else Views.Icon.FILES, chosen.title,
                listOfNotNull(
                    if (chosen.text == null) Texts.FILES.get(chosen.items.size, size(chosen.items.sumOf { it.size })) else null,
                    if (chosen.failed > 0) Texts.NOT_READ.get(chosen.failed) else null
                ).joinToString("\n"),
                views.iconButton(Views.Icon.CLOSE, Texts.CLEAR.get()) {
                    Companion.chosen = null
                    show()
                }
            ))
        })

        host.view(views.heading(
            Texts.DEVICES.get(),
            views.iconButton(Views.Icon.REFRESH, Texts.SEARCH.get()) { node.look(true) },
            views.iconButton(Views.Icon.TARGET, Texts.ADDRESS.get()) { askAddress() }
        ))
        val devices = node.devices
        val list = if (devices.isEmpty()) listOf(views.row(Views.Icon.WIFI, "", Texts.LOOKING.get())) else devices.map { device ->
            val isPhone = device.type == "mobile"
            val detail = listOf(device.model, device.address?.hostAddress.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
            views.row(if (isPhone) Views.Icon.PHONE else Views.Icon.COMPUTER, device.alias, if (device.isHttps) detail else detail + "\n" + Texts.PLAIN.get()) { send(device, null) }
        }
        host.view(views.card(*list.toTypedArray()))
        showTransfers(true)
    }

    private fun showSettings() {
        val store = node.store
        host.heading(Texts.RECEIVE.get())
        host.view(views.card(
            views.switch(Views.Icon.LOCK, Texts.ASKS_PIN.get(), store.pin.ifEmpty { Texts.NO_PIN.get() }, store.pin.isNotEmpty()) { isOn ->
                if (isOn) ask(Texts.PIN.get(), "", onClosed = { redraw() }) { store.setPin(it) } else {
                    store.setPin("")
                    changed()
                }
            },
            views.row(Views.Icon.FILES, Texts.FOLDER.get(), store.folder.path) { pickTarget.launch(Unit) }
        ))
        host.heading(Texts.NETWORK.get())
        host.view(views.card(
            views.row(Views.Icon.PHONE, Texts.NAME.get(), store.alias) { ask(Texts.NAME.get(), store.alias) { store.setAlias(it); changed() } }
        ))
    }

    /** Also if nothing changed: a switch that was touched goes back. */
    private fun redraw() {
        shown = null
        show()
    }

    private fun changed() {
        show()
        // The others see the new name.
        node.look(false)
        node.service?.showStatus()
    }

    private fun showReceive() {
        val status = OmPluginService.status.value!!
        val other = status.pluginId?.takeIf { it != LocalSendService.PLUGIN_ID }
        val isOn = node.isReceiving && status.pluginId == LocalSendService.PLUGIN_ID
        val detail = when {
            isOn -> Texts.LISTENING.get(node.store.alias)
            other != null -> Texts.OTHER_ON.get(OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == other }?.manifest?.name ?: other)
            else -> status.error ?: Texts.RECEIVE_OFF.get()
        }
        host.view(views.self(node.store.alias, Discovery.ownAddresses().joinToString("\n") { it.hostAddress.orEmpty() }, isOn))
        host.view(views.card(views.switch(Views.Icon.DOWN, Texts.RECEIVE.get(), detail, isOn) { turn(it) }))
        showTransfers(false)
    }

    private fun turn(isOn: Boolean) {
        val current = OmPluginService.status.value?.pluginId
        if (isOn && current != null && current != LocalSendService.PLUGIN_ID) {
            return redraw()
        }
        node.isReceiving = isOn
        if (isOn) {
            // Without them nobody could be asked with the screen closed.
            if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) activity.requestPermissions(arrayOf(NOTIFICATIONS), 1)
            if (current == null) OmPluginService.start(activity, LocalSendService.PLUGIN_ID) else changed()
        } else if (!node.isBusy) OmPluginService.stop(activity, LocalSendService.PLUGIN_ID) else changed()
    }

    private fun showTransfers(isSending: Boolean) {
        val transfers = node.transfers.filter { it.isSending == isSending }
        if (transfers.isEmpty()) return
        host.heading(Texts.TRANSFERS.get())
        val list = transfers.take(8).map { transfer ->
            val who = (if (transfer.isSending) Texts.TO else Texts.FROM).get(transfer.device.alias)
            val row = views.Progress(if (transfer.isSending) Views.Icon.UP else Views.Icon.DOWN, who, if (transfer.isOver) null else ({ node.cancel(transfer) }))
            rows[transfer] = row
            update(transfer, row)
            row.view
        }
        val last = if (isSending) null else node.lastReceived.firstOrNull()
        host.view(views.card(*list.toTypedArray()))
        if (transfers.any { it.isOver }) host.view(views.buttons(
            *listOfNotNull(
                last?.let { views.button(Views.Icon.FILE, Texts.OPEN_LAST.get(it.name.take(40))) { host.show(it) } },
                views.button(Views.Icon.CLOSE, Texts.CLEAR.get()) { node.clearTransfers(isSending) }
            ).toTypedArray()
        ))
        if (transfers.any { !it.isOver }) main.postDelayed(tick, 500)
    }

    /** Only with something under way, and only if it can be seen. */
    private val tick = object : Runnable {
        override fun run() {
            if (!isStarted) return
            for ((transfer, row) in rows) update(transfer, row)
            if (rows.keys.any { !it.isOver }) main.postDelayed(this, 500) else showSoon()
        }
    }

    private fun update(transfer: Transfer, row: Views.Progress) {
        val count = "${transfer.filesDone}/${transfer.fileCount} · ${size(transfer.moved.get())}"
        val text = when (transfer.state) {
            Transfer.State.WAITING -> Texts.WAITING.get()
            Transfer.State.RUNNING -> "$count / ${size(transfer.totalSize)}" + transfer.currentName?.let { "\n" + it.take(80) }.orEmpty()
            Transfer.State.DONE -> Texts.DONE.get(count)
            Transfer.State.REFUSED -> Texts.REFUSED.get()
            Transfer.State.CANCELLED -> Texts.CANCELLED.get(count)
            Transfer.State.FAILED -> Texts.FAILED.get(count) + transfer.error?.let { "\n" + it.take(200) }.orEmpty()
        }
        row.show(text, if (transfer.state == Transfer.State.WAITING) null else if (transfer.totalSize == 0L) 1f else transfer.moved.get() / transfer.totalSize.toFloat())
    }

    private fun size(bytes: Long): String = Formatter.formatFileSize(activity, bytes)

    private fun send(device: Device, pin: String?) {
        val chosen = chosen
        if (chosen == null || chosen.items.isEmpty()) return host.toast(Texts.CHOOSE_FIRST.get())
        node.send(device, chosen.items, pin) { isWrong ->
            if (isOpen) ask((if (isWrong) Texts.WRONG_PIN.get() + "\n" else "") + Texts.ASK_PIN.get(device.alias), "") { if (it.isNotEmpty()) send(device, it) }
        }
    }

    private fun writeText() = ask(Texts.TEXT.get(), chosen?.text.orEmpty(), isLong = true) {
        if (it.isNotBlank()) chosen = Chosen.text(it)
        show()
    }

    /** A text, or the files that another app copied. */
    private fun paste() {
        val clip = (activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val items = if (clip == null) emptyList() else (0 until clip.itemCount).map { clip.getItemAt(it) }
        val uris = items.mapNotNull { it.uri }
        val text = items.mapNotNull { it.text }.joinToString("\n")
        when {
            uris.isNotEmpty() -> add { Chosen.uris(activity.contentResolver, uris) }
            text.isNotBlank() -> {
                chosen = Chosen.text(text)
                show()
            }
            else -> host.toast(Texts.EMPTY_CLIPBOARD.get())
        }
    }

    private fun askAddress() = ask(Texts.ADDRESS.get(), Discovery.ownAddresses().firstOrNull()?.hostAddress?.substringBeforeLast('.')?.plus(".").orEmpty()) { address ->
        node.find(address) { why -> if (isOpen) host.toast((Texts.NOBODY.get(address) + "\n" + why.take(120)).trim()) }
    }

    private fun setFolder(path: Path) {
        val folder = File(path.toString())
        // It is made only if it is going to be used: what can be known now is whether it is possible.
        val existing = generateSequence(folder) { it.parentFile }.firstOrNull { it.exists() }
        if (!path.isLinuxPath || !folder.isAbsolute || existing?.isDirectory != true || !existing.canWrite()) return host.toast(Texts.BAD_FOLDER.get())
        node.store.setFolder(folder.path)
        show()
    }

    private fun ask(title: String, value: String, isLong: Boolean = false, onClosed: () -> Unit = {}, onDone: (String) -> Unit) {
        val edit = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or if (isLong) InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            if (isLong) maxLines = 8
            setText(value)
            setSelection(text.length)
        }
        val frame = FrameLayout(activity).apply {
            setPadding(views.dp(24), views.dp(8), views.dp(24), 0)
            addView(edit)
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(title).setView(frame)
            .setPositiveButton(android.R.string.ok) { _, _ -> if (isOpen) onDone(if (isLong) edit.text.toString() else edit.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null).show()
        dialog.setOnDismissListener { if (isOpen) onClosed() }
        edit.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private companion object {
        const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
        const val RECEIVE = 0
        const val SEND = 1
        const val SETTINGS = 2

        // What stays when the phone is turned.
        var current: LocalSendScreen? = null
        var chosen: Chosen? = null
        var counting = 0
        var tab = RECEIVE
        /** The last one that came in and was shown. */
        var followed: Transfer? = null
    }
}
