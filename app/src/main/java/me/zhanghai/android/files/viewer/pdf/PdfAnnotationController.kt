/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.PdfAnnotateBarBinding
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.ui.runWithProgressDialog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.hypot

/** The annotations not saved yet: they outlive the screen being made again. */
class PdfViewerViewModel : ViewModel() {
    val edits = PdfMarkupEdits()

    /** The size of the document they are for: with another one they mean nothing. */
    var editedSize = 0L
}

/**
 * The annotations of the PDF viewer: shows those of the document, makes and deletes the ones of
 * the user, and saves them in the document or in a copy.
 */
class PdfAnnotationController(
    private val activity: AppCompatActivity,
    private val bar: PdfAnnotateBarBinding,
    private val list: PdfZoomRecyclerView,
    private val viewModel: PdfViewerViewModel,
    private val host: Host
) {
    interface Host {
        /** Where the document is: a path, or an address given by another app. */
        val documentPath: Path?
        val documentUri: Uri?

        fun onMarksChanged(page: Int)

        /** The bar was opened or closed. */
        fun onAnnotatingChanged()

        /** False when the document has to stay as it is, once the user knows why. */
        fun canModifyDocument(): Boolean

        /** Asks for a place for a copy, and gives it to [saveCopy]. */
        fun chooseCopy()

        /** [file] is the document now; in [path], if it was saved as a copy. */
        suspend fun onDocumentSaved(file: File, isTemporary: Boolean, copy: Path?)
    }

    private enum class Tool(@StringRes val hintRes: Int, val group: Int) {
        HIGHLIGHT(R.string.om_pdf_hint_text, 0),
        UNDERLINE(R.string.om_pdf_hint_text, 1),
        INK(R.string.om_pdf_hint_ink, 1),
        NOTE(R.string.om_pdf_hint_note, 0),
        ERASE(R.string.om_pdf_hint_erase, 0)
    }

    var isOpen = false
        private set

    private var engine: PdfDocumentEngine? = null
    private var source: PdfDescriptorSource? = null
    private var structure: PdfFileStructure? = null
    private var problem: PdfStructureException.Reason? = null
    private var loadJob: Job? = null
    /** The structure keeps what it read last: one thread at a time. */
    private val structureMutex = Mutex()

    /** The annotations in the file, by page, once read. */
    private val saved = HashMap<Int, List<PdfMarkup>>()
    private val requested = HashSet<Int>()
    private val marks = HashMap<Int, List<PdfPageMark>>()

    private var tool: Tool? = null
    /** The color chosen for each group of tools: the ones that cover, and the ones that draw lines. */
    private val colors = intArrayOf(0, 4)
    private var isSaving = false
    private var copyWhenLoaded: Path? = null

    private val buttons = mapOf(
        Tool.HIGHLIGHT to bar.pdfToolHighlight,
        Tool.UNDERLINE to bar.pdfToolUnderline,
        Tool.INK to bar.pdfToolInk,
        Tool.NOTE to bar.pdfToolNote,
        Tool.ERASE to bar.pdfToolErase
    )

    init {
        for ((tool, button) in buttons) {
            button.setOnClickListener { choose(if (this.tool == tool) null else tool) }
        }
        bar.pdfToolColor.setOnClickListener {
            val group = tool?.group ?: 0
            colors[group] = (colors[group] + 1) % COLORS.size
            updateBar()
        }
        bar.pdfUndo.setOnClickListener {
            val page = viewModel.edits.undo()
            if (page >= 0) onEdited(page)
        }
        bar.pdfSave.setOnClickListener { save() }
        bar.pdfAnnotateClose.setOnClickListener { close() }
    }

    // --- The document ---

    /** Reads the structure of the document in the background. */
    fun load(engine: PdfDocumentEngine) {
        this.engine = engine
        loadJob?.cancel()
        structure = null
        problem = null
        closeSource()
        saved.clear()
        marks.clear()
        requested.clear()
        loadJob = activity.lifecycleScope.launch {
            try {
                val opened = engine.openSource()
                source = opened
                val read = withContext(Dispatchers.IO) { PdfFileStructure.open(opened) }
                if (read.pages.size != engine.pageCount) {
                    throw PdfStructureException.unsupported("${read.pages.size} pages, not ${engine.pageCount}")
                }
                structure = read
                if (viewModel.editedSize != read.size) viewModel.edits.clear()
                viewModel.editedSize = read.size
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = (e as? PdfStructureException)?.reason ?: PdfStructureException.Reason.UNSUPPORTED
                viewModel.edits.clear()
                if (BuildConfig.DEBUG) android.util.Log.i("OMPdf", "annotations refused: $problem ${e.message}")
            }
            if (structure == null) return@launch
            // Also asks for the annotations of the pages on screen.
            host.onMarksChanged(ALL_PAGES)
            if (!viewModel.edits.isEmpty && !isOpen) open()
            copyWhenLoaded?.let {
                copyWhenLoaded = null
                saveCopy(it)
            }
        }
    }

    fun release() {
        loadJob?.cancel()
        list.strokeListener = null
        // A save that is still going reads from it.
        if (!isSaving) closeSource()
    }

    private fun closeSource() {
        source?.let { runCatching { it.close() } }
        source = null
    }

    /** What goes over [page]; the ones in the file come later, if they have not been read yet. */
    fun marksOn(page: Int): List<PdfPageMark> {
        val structure = structure ?: return emptyList()
        val geometry = structure.pages.getOrNull(page)?.geometry ?: return emptyList()
        if (page !in saved) request(structure, page)
        return marks.getOrPut(page) { markupsOn(page).map { PdfPageMark.of(it, geometry) } }
    }

    private fun markupsOn(page: Int): List<PdfMarkup> = viewModel.edits.apply(page, saved[page] ?: emptyList())

    private fun request(structure: PdfFileStructure, page: Int) {
        if (!requested.add(page)) return
        activity.lifecycleScope.launch {
            val read = withContext(Dispatchers.IO) {
                structureMutex.withLock {
                    runCatching { PdfAnnotations.read(structure, page) }.getOrDefault(emptyList())
                }
            }
            if (this@PdfAnnotationController.structure !== structure) return@launch
            saved[page] = read
            if (BuildConfig.DEBUG && read.isNotEmpty()) {
                android.util.Log.i("OMPdf", "annotations page=${page + 1} read=" + read.joinToString(",") { it.kind.name })
            }
            if (read.isNotEmpty()) changed(page)
        }
    }

    private fun changed(page: Int) {
        marks.remove(page)
        host.onMarksChanged(page)
    }

    private fun onEdited(page: Int) {
        changed(page)
        updateBar()
        if (BuildConfig.DEBUG) {
            val count = viewModel.edits.changes().sumOf { it.added.size + it.removed.size }
            android.util.Log.i("OMPdf", "annotations edited page=${page + 1} here=${markupsOn(page).size} unsaved=$count")
        }
    }

    // --- The bar ---

    /** Opens the bar, or says why this document cannot be annotated. */
    fun open() {
        if (isOpen) return
        activity.lifecycleScope.launch {
            loadJob?.join()
            if (!activity.isUiAlive || isOpen) return@launch
            if (structure == null) {
                val message = if (problem == PdfStructureException.Reason.ENCRYPTED) {
                    R.string.om_pdf_annot_encrypted
                } else {
                    R.string.om_pdf_annot_unsupported
                }
                MaterialAlertDialogBuilder(activity)
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            isOpen = true
            bar.root.visibility = View.VISIBLE
            choose(Tool.HIGHLIGHT)
            host.onAnnotatingChanged()
        }
    }

    /** Closes the bar; first asks what to do with what is not saved. [then] is done once closed. */
    fun close(then: () -> Unit = {}) {
        if (!isOpen) {
            then()
            return
        }
        if (isSaving) return
        if (!viewModel.edits.isModified) {
            viewModel.edits.clear()
            hide()
            then()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.om_pdf_annot_unsaved)
            .setPositiveButton(R.string.save) { _, _ ->
                save {
                    hide()
                    then()
                }
            }
            .setNegativeButton(R.string.discard) { _, _ ->
                viewModel.edits.clear()
                marks.clear()
                host.onMarksChanged(ALL_PAGES)
                hide()
                then()
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun hide() {
        isOpen = false
        choose(null)
        bar.root.visibility = View.GONE
        host.onAnnotatingChanged()
    }

    private fun choose(tool: Tool?) {
        this.tool = tool
        list.strokeListener = if (tool != null) strokes else null
        updateBar()
    }

    private fun updateBar() {
        for ((tool, button) in buttons) {
            val isChosen = tool == this.tool
            button.isSelected = isChosen
            button.setColorFilter(if (isChosen) CHOSEN_TINT else TINT)
        }
        bar.pdfToolColor.setColorFilter(color() or 0xFF000000.toInt())
        bar.pdfToolHint.setText(tool?.hintRes ?: R.string.om_pdf_hint_none)
        enable(bar.pdfUndo, !viewModel.edits.isEmpty)
        enable(bar.pdfSave, viewModel.edits.isModified)
    }

    private fun enable(button: ImageButton, isEnabled: Boolean) {
        button.isEnabled = isEnabled
        button.alpha = if (isEnabled) 1f else 0.4f
    }

    private fun color(): Int = COLORS[colors[tool?.group ?: 0]]

    private fun toast(@StringRes message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    // --- Making them ---

    /** A stroke being made on a page, in the coordinates of the PDF. */
    private inner class Stroke(
        val tool: Tool, val page: Int, val geometry: PdfPageGeometry, val color: Int, val start: FloatArray
    ) {
        val points = ArrayList<Float>().apply { add(start[0]); add(start[1]) }
        var end = start
        var isMoved = false

        val marksText get() = tool == Tool.HIGHLIGHT || tool == Tool.UNDERLINE

        /** The text of the page, read while the finger moves. */
        var text: PdfPageText? = null
        var isTextRead = !marksText
        val reading: Job? = if (!marksText) null else activity.lifecycleScope.launch {
            text = runCatching { engine?.placedPage(page)?.text }.getOrNull()?.takeIf { it.text.isNotBlank() }
            isTextRead = true
        }

        fun moveTo(x: Float, y: Float) {
            val point = placeOn(page, geometry, x, y) ?: return
            end = point
            if (hypot(point[0] - start[0], point[1] - start[1]) > MOVE_POINTS) isMoved = true
            points.add(point[0])
            points.add(point[1])
        }

        /** What it makes, or null when it is nothing. */
        fun markup(): PdfMarkup? = when (tool) {
            Tool.HIGHLIGHT, Tool.UNDERLINE -> {
                val kind = if (tool == Tool.HIGHLIGHT) PdfMarkup.Kind.HIGHLIGHT else PdfMarkup.Kind.UNDERLINE
                areas().takeIf { it.isNotEmpty() }?.let { PdfMarkup(kind, color, areas = it, name = newName()) }
            }
            Tool.INK -> PdfMarkup(
                PdfMarkup.Kind.INK, color,
                strokes = listOf(PdfMarkup.simplified(points.toFloatArray(), INK_TOLERANCE)),
                strokeWidth = INK_WIDTH, name = newName()
            )
            else -> null
        }

        private fun areas(): List<FloatArray> {
            val text = text
            val from = text?.nearest(start[0], start[1], TEXT_REACH) ?: -1
            if (text != null && from >= 0) {
                if (!isMoved) return text.wordAt(from).let { text.quads(it.first, it.last + 1) }
                val to = text.nearest(end[0], end[1], Float.MAX_VALUE)
                return text.quads(minOf(from, to), maxOf(from, to) + 1)
            }
            // An image, such as a scanned page: the area itself, straight as the page is seen.
            if (!isMoved) return emptyList()
            val corners = geometry.toPage(floatArrayOf(start[0], start[1], end[0], end[1]))
            val left = minOf(corners[0], corners[2])
            val right = maxOf(corners[0], corners[2])
            val top = minOf(corners[1], corners[3])
            val bottom = maxOf(corners[1], corners[3])
            if ((right - left) * geometry.width < MOVE_POINTS || (bottom - top) * geometry.height < MOVE_POINTS) {
                return emptyList()
            }
            return listOf(geometry.toPdf(floatArrayOf(left, top, right, top, left, bottom, right, bottom)))
        }
    }

    /** The point of the list ([x], [y]) in the coordinates of [page], or null if it is not on screen. */
    private fun placeOn(page: Int, geometry: PdfPageGeometry, x: Float, y: Float): FloatArray? {
        val view = list.findViewHolderForAdapterPosition(page)?.itemView ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        return geometry.toPdf(
            floatArrayOf(
                ((x - view.left) / view.width).coerceIn(0f, 1f), ((y - view.top) / view.height).coerceIn(0f, 1f)
            )
        )
    }

    /** The page at a point of the list, if annotations can be placed on it. */
    private fun pageAt(x: Float, y: Float): Pair<Int, PdfPageGeometry>? {
        val view = list.findChildViewUnder(x, y) ?: return null
        val page = list.getChildAdapterPosition(view)
        val geometry = structure?.pages?.getOrNull(page)?.geometry ?: return null
        // Seen in another way than it is understood here: anything would end in another place.
        val drawn = engine?.knownPageDimension(page) ?: return null
        return if (geometry.matches(drawn.width, drawn.height)) page to geometry else null
    }

    private val strokes = object : PdfZoomRecyclerView.StrokeListener {
        private var stroke: Stroke? = null

        override fun onStrokeStart(x: Float, y: Float): Boolean {
            val tool = tool ?: return false
            if (isSaving) return false
            val (page, geometry) = pageAt(x, y) ?: return false
            val start = placeOn(page, geometry, x, y) ?: return false
            stroke = Stroke(tool, page, geometry, color(), start)
            return true
        }

        override fun onStrokeMove(x: Float, y: Float) {
            val stroke = stroke ?: return
            stroke.moveTo(x, y)
            val markup = when (stroke.tool) {
                Tool.INK -> PdfMarkup(
                    PdfMarkup.Kind.INK, stroke.color, strokes = listOf(stroke.points.toFloatArray()), strokeWidth = INK_WIDTH
                )
                Tool.HIGHLIGHT, Tool.UNDERLINE ->
                    if (stroke.isTextRead) stroke.markup() else null
                else -> null
            }
            overlay(stroke.page)?.setPreview(markup?.let { PdfPageMark.of(it, stroke.geometry) })
        }

        override fun onStrokeEnd() {
            val stroke = stroke ?: return
            this.stroke = null
            when (stroke.tool) {
                Tool.NOTE -> {
                    overlay(stroke.page)?.setPreview(null)
                    if (!stroke.isMoved) writeNote(stroke)
                }
                Tool.ERASE -> erase(stroke)
                else -> activity.lifecycleScope.launch {
                    stroke.reading?.join()
                    val markup = stroke.markup()
                    overlay(stroke.page)?.setPreview(null)
                    if (markup == null || !isOpen || isSaving) return@launch
                    viewModel.edits.add(stroke.page, markup)
                    onEdited(stroke.page)
                }
            }
        }

        override fun onStrokeCancel() {
            stroke?.let {
                it.reading?.cancel()
                overlay(it.page)?.setPreview(null)
            }
            stroke = null
        }
    }

    private fun overlay(page: Int): PdfPageOverlayView? =
        (list.findViewHolderForAdapterPosition(page) as? PdfPageAdapter.PageViewHolder)?.binding?.pageOverlay

    private fun writeNote(stroke: Stroke) {
        if (showNote(stroke.page, stroke.start)) return
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 8
            setHint(R.string.om_pdf_note_text)
        }
        val margin = (20 * activity.resources.displayMetrics.density).toInt()
        val frame = FrameLayout(activity).apply {
            setPadding(margin, margin / 2, margin, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_pdf_tool_note)
            .setView(frame)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty() || !isOpen || isSaving) return@setPositiveButton
                viewModel.edits.add(
                    stroke.page,
                    PdfMarkup(
                        PdfMarkup.Kind.NOTE, stroke.color, icon = iconAt(stroke.start, stroke.geometry), text = text,
                        name = newName()
                    )
                )
                onEdited(stroke.page)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        input.requestFocus()
    }

    /** A square around [point], all of it inside the page. */
    private fun iconAt(point: FloatArray, geometry: PdfPageGeometry): FloatArray {
        val half = NOTE_SIZE / 2
        val x = point[0].coerceIn(geometry.left + half, maxOf(geometry.left + half, geometry.right - half))
        val y = point[1].coerceIn(geometry.bottom + half, maxOf(geometry.bottom + half, geometry.top - half))
        return floatArrayOf(x - half, y - half, x + half, y + half)
    }

    /** Shows the text of the note at a place of the list touched while reading. */
    fun showNoteAt(x: Float, y: Float): Boolean {
        val (page, geometry) = pageAt(x, y) ?: return false
        return showNote(page, placeOn(page, geometry, x, y) ?: return false)
    }

    private fun showNote(page: Int, point: FloatArray): Boolean {
        val note = markupsOn(page).lastOrNull {
            it.kind == PdfMarkup.Kind.NOTE && it.isAt(point[0], point[1], touchReach())
        } ?: return false
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_pdf_tool_note)
            .setMessage(note.text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        return true
    }

    private fun erase(stroke: Stroke) {
        val touched = markupsOn(stroke.page).filter { it.isAt(stroke.end[0], stroke.end[1], touchReach()) }
        // Without its own object there is nothing to take away from the page.
        val markup = touched.lastOrNull { it.isOwn }
        if (markup != null) {
            viewModel.edits.remove(stroke.page, markup)
            onEdited(stroke.page)
        } else if (touched.isNotEmpty()) {
            toast(R.string.om_pdf_annot_other_app)
        }
    }

    /** How far from an annotation a finger can touch, in points: less when the page is larger. */
    private fun touchReach(): Float = 8f / list.scale

    private fun newName(): String = PdfMarkup.NAME_PREFIX + UUID.randomUUID()

    // --- Saving ---

    fun save(then: () -> Unit = {}) {
        val structure = structure ?: return
        if (isSaving || !viewModel.edits.isModified || !host.canModifyDocument()) return
        if (!structure.isSigned) {
            write(null, then)
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.om_pdf_annot_signed)
            .setPositiveButton(R.string.save) { _, _ -> write(null, then) }
            .setNeutralButton(R.string.om_pdf_save_copy) { _, _ -> host.chooseCopy() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun saveCopy(target: Path) {
        if (structure == null) {
            // The screen was made again while the place was being chosen.
            if (problem == null) copyWhenLoaded = target
            return
        }
        if (target == host.documentPath) save() else write(target) {}
    }

    private fun write(copy: Path?, then: () -> Unit) {
        val structure = structure ?: return
        val source = source ?: return
        val changes = viewModel.edits.changes()
        if (isSaving || changes.isEmpty()) return
        isSaving = true
        activity.runWithProgressDialog(
            activity.getString(R.string.om_pdf_annotate), activity.getString(R.string.om_pdf_annot_saving)
        ) { _ ->
            try {
                // To the end, even if the screen is closed meanwhile: it is short, and it is one step.
                val (file, isTemporary) = withContext(NonCancellable + Dispatchers.IO) {
                    structureMutex.withLock { writeNow(structure, source, changes, copy) }
                }
                isSaving = false
                if (!activity.isUiAlive) {
                    closeSource()
                    if (isTemporary) file.delete()
                    return@runWithProgressDialog
                }
                viewModel.edits.clear()
                if (BuildConfig.DEBUG) android.util.Log.i("OMPdf", "annotations saved size=${file.length()} was=${structure.size}")
                host.onDocumentSaved(file, isTemporary, copy)
                updateBar()
                toast(R.string.om_pdf_annot_saved)
                then()
            } catch (e: CancellationException) {
                isSaving = false
                closeSource()
                throw e
            } catch (e: Exception) {
                isSaving = false
                e.printStackTrace()
                if (activity.isUiAlive) showFailure(e)
            }
        }
    }

    /** The new document, and whether it is a temporary file of the viewer and not the document itself. */
    private fun writeNow(
        structure: PdfFileStructure, source: PdfDescriptorSource, changes: List<PdfPageChange>, copy: Path?
    ): Pair<File, Boolean> {
        val date = SimpleDateFormat("'D:'yyyyMMddHHmmss'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val lastByte = source.bytes(source.size - 1, 1).single().toInt()
        val update = PdfAnnotations.update(structure, changes, date, lastByte == 10 || lastByte == 13)
        val check = { file: File ->
            PdfDescriptorSource.open(file).use { PdfAnnotations.check(PdfFileStructure.open(it), structure, changes) }
            // And for Android it is the same document too.
            PdfDocumentEngine.open(file).getOrThrow().use {
                if (it.pageCount != structure.pages.size) throw PdfStructureException.unsupported("${it.pageCount} pages")
            }
        }
        val path = copy ?: host.documentPath
        val uri = host.documentUri
        if (path != null && PdfDocumentSaver.isReplaceableFile(path)) {
            return PdfDocumentSaver.saveToFile(source, update, path.toFile(), copy == null, check) to false
        }
        if (path == null && uri?.scheme == "file") {
            val file = File(uri.path ?: throw PdfDocumentSaver.NotWritableException())
            return PdfDocumentSaver.saveToFile(source, update, file, true, check) to false
        }
        val temp = File(activity.cacheDir, "pdf_view_${System.currentTimeMillis()}.pdf")
        try {
            if (path != null) {
                PdfDocumentSaver.saveToPath(source, update, path, copy == null, temp, check)
            } else {
                PdfDocumentSaver.saveToUri(
                    activity, source, update, uri ?: throw PdfDocumentSaver.NotWritableException(), temp, check
                )
            }
            return temp to true
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun showFailure(e: Exception) {
        val message = when (e) {
            is PdfDocumentSaver.ChangedException -> activity.getString(R.string.om_pdf_annot_changed)
            is PdfDocumentSaver.NotWritableException -> activity.getString(R.string.om_pdf_annot_not_writable)
            is PdfDocumentSaver.LeftApartException -> activity.getString(R.string.om_pdf_annot_left_apart, e.name)
            else -> activity.getString(R.string.om_pdf_annot_save_failed, e.message ?: e.javaClass.simpleName)
        }
        MaterialAlertDialogBuilder(activity)
            .setMessage(message)
            .setPositiveButton(R.string.om_pdf_save_copy) { _, _ -> host.chooseCopy() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        const val ALL_PAGES = -1

        /** Yellow, green, blue, pink, red and black. */
        private val COLORS = intArrayOf(0xFFEB3B, 0x66BB6A, 0x42A5F5, 0xF06292, 0xE53935, 0x212121)

        private const val TINT = 0xFFE0E0E6.toInt()
        private const val CHOSEN_TINT = 0xFF9D90FF.toInt()

        // In points of the page.
        private const val INK_WIDTH = 2.5f
        private const val INK_TOLERANCE = 0.25f
        private const val NOTE_SIZE = 22f
        private const val MOVE_POINTS = 4f
        /** Farther than this from any letter, the finger marks an area and not text. */
        private const val TEXT_REACH = 24f
    }
}
