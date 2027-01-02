/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan


import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Files
import java8.nio.file.Path
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.ScriptPreferencesDialogBinding
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.fileproperties.permission.MtPermissionsHelper
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.root.DeadManProtectionManager
import me.zhanghai.android.files.provider.root.ShellScriptAuditor
import me.zhanghai.android.files.terminal.ScriptExecutionManager
import me.zhanghai.android.files.terminal.TerminalActivity
import me.zhanghai.android.files.terminal.tracer.ScriptTracerPreferences
import me.zhanghai.android.files.terminal.OmSentinel
import me.zhanghai.android.files.terminal.RootSeatbelt
import me.zhanghai.android.files.terminal.TerminalExpansionManager
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.util.LineEndings
import me.zhanghai.android.files.util.escapeShellArg
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.viewer.hex.HexEditorActivity
import me.zhanghai.android.files.viewer.text.TextEditorActivity
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32

object ScriptRunnerHelper {

    private const val MAX_CODE_PREVIEW_LINES = 800
    /** A line of a self-extracting script can be as long as the file itself. */
    private const val MAX_SHOWN_LINE_CHARS = 1000
    private const val MAX_SHOWN_FINDINGS = 100
    private const val CRLF_CHECK_BYTES = 32 * 1024

    data class ScriptAuditReport(
        val deletions: List<String>,
        val rootCalls: List<String>,
        val networkCalls: List<String>,
        val systemPaths: List<String>,
        /** Deletions inside the user's storage: shown for information, not a risk. */
        val storageChanges: List<String> = emptyList()
    ) {
        val totalFindings: Int
            get() = deletions.size + rootCalls.size + networkCalls.size + systemPaths.size

        val riskLevel: String
            get() = when {
                deletions.isNotEmpty() ||
                    rootCalls.any { it.contains("insmod") || it.contains("setenforce") || it.contains("capset") } ||
                    systemPaths.any {
                        it.contains("/dev/block") || it.contains("chroot") ||
                            it.contains("RWX") || it.contains("init_module")
                    } -> "CRITICAL"
                rootCalls.isNotEmpty() || systemPaths.isNotEmpty() -> "HIGH"
                networkCalls.isNotEmpty() -> "MEDIUM"
                else -> "SAFE"
            }
    }

    /**
     * What the script does, read the way the shell reads it (see ShellScriptAuditor): a deletion
     * inside the storage or a word in an echo is not a risk, a change to the OS is.
     *
     * @param scriptPath where the script is: it runs in that folder.
     */
    fun auditScriptText(content: String, scriptPath: String? = null): ScriptAuditReport {
        val cwd = scriptPath?.substringBeforeLast('/', "")?.ifEmpty { null }
        val result = ShellScriptAuditor.audit(content, cwd, scriptPath)
        return ScriptAuditReport(
            deletions = result.lines(ShellScriptAuditor.Category.DELETION),
            rootCalls = result.lines(ShellScriptAuditor.Category.ROOT),
            networkCalls = result.lines(ShellScriptAuditor.Category.NETWORK),
            systemPaths = result.lines(ShellScriptAuditor.Category.SYSTEM),
            storageChanges = result.lines(ShellScriptAuditor.Category.STORAGE)
        )
    }

    private fun scriptPathString(path: Path): String =
        if (path.isLinuxPath) path.toFile().absolutePath else path.toString()

    /** What was found in the first bytes of a script. */
    internal class ScriptAnalysis(
        val shebang: String?,
        val hasCrlf: Boolean,
        val content: String,
        /** The script goes on after what was checked. */
        val truncated: Boolean,
        /** Null when it could not be checked, which is not the same as having nothing to report. */
        val report: ScriptAuditReport?
    )

    /** @param head null when the file could not be read. */
    internal fun analyzeScript(head: ScriptFileAccess.Head?, scriptPath: String?): ScriptAnalysis {
        if (head == null) return ScriptAnalysis(null, false, "", truncated = false, report = null)
        val text = String(head.bytes, StandardCharsets.UTF_8)
        val shebang = text.substringBefore('\n').take(MAX_SHOWN_LINE_CHARS).trim().takeIf { it.startsWith("#!") }
        val report = try {
            auditScriptText(text, scriptPath)
        } catch (_: Exception) {
            null
        } catch (_: StackOverflowError) {
            null
        }
        return ScriptAnalysis(shebang, LineEndings.hasCrlf(head.bytes), text, head.truncated, report)
    }

    /** Reads and checks the script. Not for the main thread. */
    internal fun analyzeScript(path: Path): ScriptAnalysis =
        analyzeScript(ScriptFileAccess.head(path), scriptPathString(path))

    fun buildElfSummaryText(elfReport: ElfAuditReport): String = buildString {
        appendLine("/* C/C++ COMPILED ELF BINARY AUDIT REPORT */")
        appendLine("Architecture: ${elfReport.machineArch}")
        appendLine("Bitness: ${if (elfReport.is64Bit) "64-bit" else "32-bit"}")
        appendLine("Endianness: ${if (elfReport.isLittleEndian) "Little-Endian (LSB)" else "Big-Endian (MSB)"}")
        appendLine("PIE (Position Independent): ${if (elfReport.isPie) "Yes (Android 5.0+ Compatible)" else "No (Fixed - May fail on Android)"}")
        appendLine("Linker / Interpreter: ${elfReport.interpreter ?: if (elfReport.isDynamic) "Dynamic" else "Static"}")
        appendLine("Stripped Symbols: ${if (elfReport.isStripped) "Yes" else "No"}")
        appendLine("RWX / Exec Stack Segment: ${if (elfReport.hasRwxSegment) "Detected (High Risk)" else "None"}")
        appendLine("Packed (UPX): ${if (elfReport.isPacked) "Yes" else "No"}")
        appendLine("Direct Syscall Instructions (svc/syscall): ${elfReport.directSyscallsCount}")
        if (elfReport.neededLibraries.isNotEmpty()) {
            appendLine("Libraries: ${elfReport.neededLibraries.joinToString(", ")}")
        }
        appendLine("ABI Compatibility: ${if (elfReport.isAbiCompatible) "Compatible with this device" else "Incompatible"}")
        appendLine()
        appendLine("/* DETECTED SYSCALLS & SYMBOLS (${elfReport.totalFindings}) */")
        for (f in elfReport.findings) {
            appendLine("- [${f.category.displayName}] ${f.symbol}: ${f.description} (Risk: ${f.risk.levelName})")
        }
    }

    fun showScriptAuditDetailsDialog(
        activity: Activity,
        path: Path,
        report: ScriptAuditReport,
        scriptContent: String,
        onExecuteDirect: (() -> Unit)? = null
    ) {
        val palette = OpenManagerPalette.from(activity)
        val density = activity.resources.displayMetrics.density
        val scroll = android.widget.ScrollView(activity)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val tvSummary = TextView(activity).apply {
            textSize = 15f
            setTextColor(palette.textPrimary)
            text = if (report.totalFindings == 0) {
                activity.getString(R.string.om_script_runner_audit_safe)
            } else {
                activity.getString(R.string.om_script_runner_audit_attention_format, report.totalFindings)
            }
        }
        container.addView(tvSummary)

        fun addSection(title: String, items: List<String>, colorHex: String) {
            if (items.isEmpty()) return
            val tvSectionTitle = TextView(activity).apply {
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor(colorHex))
                val topMargin = (14 * density).toInt()
                setPadding(0, topMargin, 0, (4 * density).toInt())
                text = title
            }
            container.addView(tvSectionTitle)

            val more = items.size - MAX_SHOWN_FINDINGS
            val shown = items.take(MAX_SHOWN_FINDINGS).map { it.take(MAX_SHOWN_LINE_CHARS) } +
                if (more > 0) listOf(activity.getString(R.string.om_audit_more_in_code_format, more)) else emptyList()
            for (item in shown) {
                val tvItem = TextView(activity).apply {
                    textSize = 12f
                    setTypeface(android.graphics.Typeface.MONOSPACE)
                    setTextColor(palette.filePrimaryText)
                    setBackgroundColor(palette.cardBg)
                    val p = (6 * density).toInt()
                    setPadding(p, p, p, p)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = (2 * density).toInt()
                    layoutParams = lp
                    text = item
                }
                container.addView(tvItem)
            }
        }

        val delColor = if (palette.isDark) "#FF8A80" else "#C62828"
        val rootColor = if (palette.isDark) "#FFD54F" else "#EF6C00"
        val netColor = if (palette.isDark) "#80D8FF" else "#0277BD"
        val sysColor = if (palette.isDark) "#B388FF" else "#6A1B9A"
        addSection(activity.getString(R.string.om_script_runner_section_deletions_format, report.deletions.size), report.deletions, delColor)
        addSection(activity.getString(R.string.om_script_runner_section_root_format, report.rootCalls.size), report.rootCalls, rootColor)
        addSection(activity.getString(R.string.om_script_runner_section_network_format, report.networkCalls.size), report.networkCalls, netColor)
        addSection(activity.getString(R.string.om_script_runner_section_system_format, report.systemPaths.size), report.systemPaths, sysColor)
        addSection(
            activity.getString(R.string.om_script_runner_section_storage_format, report.storageChanges.size),
            report.storageChanges,
            if (palette.isDark) "#A5D6A7" else "#2E7D32"
        )

        val btnViewCode = Button(activity).apply {
            text = activity.getString(R.string.om_script_runner_view_full_code)
            setTextColor(Color.parseColor("#64B5F6"))
            setBackgroundColor(Color.TRANSPARENT)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (14 * density).toInt()
            layoutParams = lp
            setOnClickListener {
                showFullCodeDialog(activity, path, scriptContent, report)
            }
        }
        container.addView(btnViewCode)

        val btnTracerPolicy = Button(activity).apply {
            text = activity.getString(R.string.om_script_runner_tracer_policy)
            setTextColor(Color.parseColor("#FFB74D"))
            setBackgroundColor(Color.TRANSPARENT)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (4 * density).toInt()
            layoutParams = lp
            setOnClickListener {
                val scriptPathStr = if (path.isLinuxPath) path.toFile().absolutePath else path.toString()
                (activity as? androidx.fragment.app.FragmentActivity)?.let {
                    me.zhanghai.android.files.terminal.tracer.ScriptAuditDialogFragment.show(it, scriptPathStr)
                }
            }
        }
        container.addView(btnTracerPolicy)
        scroll.addView(container)

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_script_runner_audit_title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)

        if (onExecuteDirect != null) {
            builder.setNeutralButton(R.string.om_script_runner_run_script) { _, _ ->
                onExecuteDirect()
            }
        }

        builder.show()
    }

    fun showFullCodeDialog(
        activity: Activity,
        title: String,
        content: String,
        report: ScriptAuditReport? = null
    ) {
        val palette = OpenManagerPalette.from(activity)
        val density = activity.resources.displayMetrics.density
        val scroll = android.widget.ScrollView(activity)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (14 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val flaggedLines = mutableSetOf<Int>()
        report?.let { r ->
            val allFindings = r.deletions + r.rootCalls + r.networkCalls + r.systemPaths
            for (f in allFindings) {
                val match = Regex("""(?:Line|Línea)\s+(\d+)""").find(f)
                match?.groupValues?.get(1)?.toIntOrNull()?.let { flaggedLines.add(it) }
            }
        }

        val allLines = content.lines()
        val renderCount = minOf(allLines.size, MAX_CODE_PREVIEW_LINES)
        val ssb = SpannableStringBuilder()
        val flagFg = if (palette.isDark) Color.parseColor("#FFD54F") else Color.parseColor("#BF360C")
        val flagBg = if (palette.isDark) Color.parseColor("#3E2723") else Color.parseColor("#FFE0B2")
        for (idx in 0 until renderCount) {
            val line = allLines[idx].take(MAX_SHOWN_LINE_CHARS)
            val lineNum = idx + 1
            val isFlagged = lineNum in flaggedLines
            val prefix = if (isFlagged) String.format("%3d ⚠️ | ", lineNum) else String.format("%3d    | ", lineNum)
            val fullLine = prefix + line + "\n"
            val start = ssb.length
            ssb.append(fullLine)
            val end = ssb.length

            if (isFlagged) {
                ssb.setSpan(ForegroundColorSpan(flagFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(BackgroundColorSpan(flagBg), start, end - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                ssb.setSpan(ForegroundColorSpan(palette.textSecondary), start, start + prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(palette.filePrimaryText), start + prefix.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (allLines.size > MAX_CODE_PREVIEW_LINES) {
            val extra = "\n... (+${allLines.size - MAX_CODE_PREVIEW_LINES} lines)"
            val sStart = ssb.length
            ssb.append(extra)
            ssb.setSpan(ForegroundColorSpan(palette.textSecondary), sStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        val tvCode = TextView(activity).apply {
            textSize = 12f
            setTypeface(android.graphics.Typeface.MONOSPACE)
            text = ssb
        }
        container.addView(tvCode)

        val btnCopy = Button(activity).apply {
            text = activity.getString(R.string.om_script_runner_copy_code)
            setTextColor(Color.parseColor("#64B5F6"))
            setBackgroundColor(Color.TRANSPARENT)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (12 * density).toInt()
            layoutParams = lp
            setOnClickListener {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                // The clipboard refuses what does not fit in one Binder transaction.
                val message = try {
                    cm?.setPrimaryClip(ClipData.newPlainText("Script Content", content))
                    activity.getString(R.string.om_script_runner_code_copied)
                } catch (e: RuntimeException) {
                    activity.getString(R.string.om_error_format, e.message.orEmpty())
                }
                Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
            }
        }
        container.addView(btnCopy)
        scroll.addView(container)

        val displayTitle = title + if (flaggedLines.isNotEmpty()) activity.getString(R.string.om_script_runner_flagged_lines_suffix_format, flaggedLines.size) else ""
        MaterialAlertDialogBuilder(activity)
            .setTitle(displayTitle)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    fun showFullCodeDialog(
        activity: Activity,
        path: Path,
        content: String,
        report: ScriptAuditReport? = null
    ) {
        showFullCodeDialog(activity, path.fileName?.toString() ?: "Script", content, report)
    }

    fun showPreExecutionAuditWarningDialog(
        activity: Activity,
        path: Path,
        report: ScriptAuditReport,
        scriptContent: String,
        onProceed: () -> Unit
    ) {
        val summaryItems = mutableListOf<String>()
        if (report.deletions.isNotEmpty()) summaryItems.add(activity.getString(R.string.om_script_runner_pre_deletions_format, report.deletions.size))
        if (report.rootCalls.isNotEmpty()) summaryItems.add(activity.getString(R.string.om_script_runner_pre_root_format, report.rootCalls.size))
        if (report.networkCalls.isNotEmpty()) summaryItems.add(activity.getString(R.string.om_script_runner_pre_network_format, report.networkCalls.size))
        if (report.systemPaths.isNotEmpty()) summaryItems.add(activity.getString(R.string.om_script_runner_pre_system_format, report.systemPaths.size))

        val message = activity.getString(
            R.string.om_script_runner_pre_message_format,
            report.totalFindings,
            summaryItems.joinToString("\n")
        )

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_script_runner_pre_title)
            .setMessage(message)
            .setPositiveButton(R.string.om_script_runner_execute) { _, _ ->
                onProceed()
            }
            .setNegativeButton(R.string.om_script_runner_audit_lines) { _, _ ->
                showScriptAuditDetailsDialog(activity, path, report, scriptContent, onExecuteDirect = onProceed)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private const val PREFS_NAME = "script_exec_prefs"
    private const val KEY_EXEC_ENV = "exec_env"
    private const val KEY_EXEC_ROOT = "exec_root"

    private val NON_EXECUTABLE_EXTENSIONS = setOf(
        "txt", "text", "log", "md", "markdown", "json", "xml", "html", "htm", "css", "csv",
        "properties", "ini", "conf", "cfg", "yaml", "yml", "toml",
        "java", "kt", "kts", "smali", "c", "cpp", "h", "hpp", "cs", "dart", "swift", "go", "rs",
        "py", "js", "ts", "lua", "sql", "gradle", "groovy", "pdf", "doc", "docx",
        "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp",
        "mp3", "m4a", "wav", "flac", "ogg", "aac",
        "mp4", "mkv", "avi", "webm", "mov"
    )

    fun isNonExecutableDocument(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext.isNotEmpty() && ext in NON_EXECUTABLE_EXTENSIONS
    }

    /**
     * Checks if a file is an executable binary (ELF) or a shell script.
     * Guaranteed never to match .txt or regular document/media files,
     * and always returns false for files inside archives (virtual filesystems).
     */
    fun isExecutableOrScript(file: FileItem): Boolean {
        if (file.path.isArchivePath) {
            return false
        }
        val fileName = file.path.fileName?.toString() ?: file.name
        if (isNonExecutableDocument(fileName)) {
            return false
        }
        if (fileName.endsWith(".sh", ignoreCase = true) ||
            fileName.endsWith(".bash", ignoreCase = true) ||
            fileName.endsWith(".zsh", ignoreCase = true) ||
            fileName.endsWith(".bin", ignoreCase = true) ||
            fileName.endsWith(".run", ignoreCase = true)) {
            return true
        }

        return isElfOrShebang(file.path)
    }

    fun isExecutableOrScript(path: Path): Boolean {
        if (path.isArchivePath) {
            return false
        }
        val fileName = path.fileName?.toString() ?: ""
        if (isNonExecutableDocument(fileName)) {
            return false
        }
        if (fileName.endsWith(".sh", ignoreCase = true) ||
            fileName.endsWith(".bash", ignoreCase = true) ||
            fileName.endsWith(".zsh", ignoreCase = true) ||
            fileName.endsWith(".bin", ignoreCase = true) ||
            fileName.endsWith(".run", ignoreCase = true)) {
            return true
        }
        return isElfOrShebang(path)
    }

    fun isElfOrShebang(path: Path): Boolean {
        if (path.isArchivePath) {
            return false
        }
        return try {
            path.newInputStream().use { stream ->
                val b0 = stream.read()
                val b1 = stream.read()
                val b2 = stream.read()
                val b3 = stream.read()
                // ELF magic "\x7FELF"
                if (b0 == 0x7F && b1 == 'E'.code && b2 == 'L'.code && b3 == 'F'.code) {
                    return@use true
                }
                // Shebang "#!"
                if (b0 == '#'.code && b1 == '!'.code) {
                    return@use true
                }
                false
            }
        } catch (_: Throwable) {
            try {
                if (path.isLinuxPath) path.toFile().canExecute() else false
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun isElfBinary(path: Path): Boolean {
        return try {
            path.newInputStream().use { stream ->
                val b0 = stream.read()
                val b1 = stream.read()
                val b2 = stream.read()
                val b3 = stream.read()
                b0 == 0x7F && b1 == 'E'.code && b2 == 'L'.code && b3 == 'F'.code
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * The dialog to run a script: what it is, its permissions, "run as root" and Execute. Its other
     * details are in Properties. An ELF binary has its own launcher, and this one with every detail.
     *
     * @param fromProperties the user comes from Properties: nothing shown there is repeated.
     */
    fun showScriptActionDialog(activity: Activity, fileItem: FileItem, fromProperties: Boolean = false) {
        showScriptActionDialogInternal(activity, fileItem.path, fileItem, fromProperties)
    }

    fun showScriptActionDialog(activity: Activity, path: Path, fromProperties: Boolean = false) {
        showScriptActionDialogInternal(activity, path, null, fromProperties)
    }

    private fun showScriptActionDialogInternal(
        activity: Activity,
        path: Path,
        fileItem: FileItem?,
        fromProperties: Boolean
    ) {
        // Scripts or binaries inside virtual archive systems cannot be executed directly;
        // open directly in TextEditorActivity matching MT Manager behavior.
        if (path.isArchivePath) {
            try {
                val intent = Intent(activity, TextEditorActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    extraPath = path
                }
                activity.startActivity(intent)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
            return
        }

        // An ELF binary: the one-tap protected launcher (More options opens this full screen).
        if (path.isLinuxPath && isElfBinary(path)) {
            try {
                me.zhanghai.android.files.terminal.ProtectedRunUi.showLauncher(activity, path) {
                    showScriptActionDialogUi(activity, path, fileItem, fromProperties)
                }
                return
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }
        try {
            showScriptActionDialogUi(activity, path, fileItem, fromProperties)
        } catch (t: Throwable) {
            t.printStackTrace()
            try {
                val intent = Intent(activity, TextEditorActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    extraPath = path
                }
                activity.startActivity(intent)
            } catch (_: Throwable) {
                Toast.makeText(activity, activity.getString(R.string.om_error_format, t.localizedMessage.orEmpty()), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showScriptActionDialogUi(
        activity: Activity,
        path: Path,
        fileItem: FileItem?,
        fromProperties: Boolean
    ) {
        var currentAuditReport: ScriptAuditReport? = null
        var currentScriptText = ""
        var auditCompleted = false
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val palette = OpenManagerPalette.from(activity)
        val uiScope = (activity as? LifecycleOwner)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main.immediate)
        val activeJobs = mutableListOf<Job>()

        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_mt_file_properties, null)
        view.setBackgroundColor(palette.dialogBg)

        val ivIcon = view.findViewById<ImageView>(R.id.ivPropIcon)
        val tvTitle = view.findViewById<TextView>(R.id.tvPropTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvPropSubtitle)
        val table = view.findViewById<TableLayout>(R.id.tableProperties)

        val btnAction1 = view.findViewById<Button>(R.id.btnPropAction1)
        val btnAction2 = view.findViewById<Button>(R.id.btnPropAction2)
        val btnAction3 = view.findViewById<Button>(R.id.btnPropAction3)
        val btnAction4 = view.findViewById<Button>(R.id.btnPropAction4)

        val fileName = try { path.fileName?.toString() ?: path.toString() } catch (_: Throwable) { "script.sh" }
        val isElf = isElfBinary(path)

        ivIcon.setImageResource(R.drawable.file_sh_icon)
        tvTitle.text = fileName
        tvTitle.setTextColor(palette.textPrimary)
        tvSubtitle.text = activity.getString(if (isElf) R.string.om_script_runner_subtitle_elf else R.string.om_script_runner_subtitle_sh)
        tvSubtitle.setTextColor(palette.textSecondary)

        fun copyText(label: String, value: CharSequence?) {
            val str = value?.toString() ?: return
            if (str.isNotBlank() && str != "-") {
                val cb = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cb?.setPrimaryClip(ClipData.newPlainText(label, str))
                Toast.makeText(activity, activity.getString(R.string.om_script_runner_copied_label_format, label), Toast.LENGTH_SHORT).show()
            }
        }

        tvTitle.setOnClickListener { copyText(activity.getString(R.string.om_script_runner_label_name), tvTitle.text) }

        val density = activity.resources.displayMetrics.density
        fun addRow(
            label: String,
            initialValue: String,
            valueColor: Int = palette.filePrimaryText,
            boldValue: Boolean = false,
            singleLineMiddle: Boolean = false,
            onClick: ((TextView) -> Unit)? = null
        ): Pair<TableRow, TextView> {
            val row = TableRow(activity).apply {
                val vPad = (4 * density).toInt()
                setPadding(0, vPad, 0, vPad)
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvLabel = TextView(activity).apply {
                layoutParams = TableRow.LayoutParams((115 * density).toInt(), TableRow.LayoutParams.WRAP_CONTENT)
                text = label
                setTextColor(palette.textSecondary)
                textSize = 13f
            }
            val tvVal = TextView(activity).apply {
                layoutParams = TableRow.LayoutParams(0, TableRow.LayoutParams.WRAP_CONTENT, 1f)
                text = initialValue
                setTextColor(valueColor)
                textSize = 13f
                if (boldValue) {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                if (singleLineMiddle) {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }
            }
            if (onClick != null) {
                row.isClickable = true
                row.isFocusable = true
                val clickListener = View.OnClickListener { onClick(tvVal) }
                row.setOnClickListener(clickListener)
                tvVal.setOnClickListener(clickListener)
            } else {
                val copyListener = View.OnClickListener { copyText(label, tvVal.text) }
                row.setOnClickListener(copyListener)
                tvVal.setOnClickListener(copyListener)
            }
            row.addView(tvLabel)
            row.addView(tvVal)
            table.addView(row)
            return row to tvVal
        }

        val linkColor = if (palette.isDark) Color.parseColor("#64B5F6") else palette.accentColor
        val safeGreen = if (palette.isDark) Color.parseColor("#81C784") else Color.parseColor("#2E7D32")
        val warnOrange = if (palette.isDark) Color.parseColor("#FFB74D") else Color.parseColor("#EF6C00")
        val auditIdleBlue = if (palette.isDark) Color.parseColor("#90CAF9") else palette.accentColor

        fun sizeText(size: Long?): String =
            if (size != null) "${size.asFileSize().formatHumanReadable(activity)} ($size B)" else "-"

        // The screen of a binary is the detailed one: a script only shows what running it needs.
        val showFileRows = isElf || !fromProperties
        var tvPermissions: TextView? = null
        fun editPermissions() {
            MtPermissionsHelper.showPermissionsDialog(
                context = activity,
                path = path,
                fileItem = fileItem
            ) { updated ->
                tvPermissions?.text = "${updated.displayString}  ✎"
            }
        }
        if (showFileRows) {
            addRow(activity.getString(R.string.om_script_runner_label_path), scriptPathString(path), singleLineMiddle = true)

            val listedSize = fileItem?.attributes?.size()
            val (_, tvSize) = addRow(activity.getString(R.string.om_script_runner_label_size), sizeText(listedSize))
            if (listedSize == null) {
                activeJobs += uiScope.launch {
                    tvSize.text = sizeText(withContext(Dispatchers.IO) { ScriptFileAccess.size(path) })
                }
            }

            if (isElf) {
                val lastModMillis = runCatching {
                    fileItem?.attributes?.lastModifiedTime()?.toMillis() ?: Files.getLastModifiedTime(path).toMillis()
                }.getOrDefault(0L)
                val dateStr = if (lastModMillis > 0L) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(lastModMillis))
                } else {
                    "-"
                }
                addRow(activity.getString(R.string.om_script_runner_label_modified), dateStr)
            }

            // Interactive Permissions Row ("Permisos: 777 (rwxrwxrwx)")
            val permInfo = MtPermissionsHelper.getPermissions(activity, path, fileItem)
            tvPermissions = addRow(
                label = activity.getString(R.string.om_script_runner_label_permissions),
                initialValue = "${permInfo.displayString}  ✎",
                valueColor = linkColor,
                boldValue = true
            ) { editPermissions() }.second

            if (isElf && !permInfo.ownerDisplay.isNullOrBlank()) {
                val ownerGroup = if (!permInfo.groupDisplay.isNullOrBlank()) {
                    "${permInfo.ownerDisplay} / ${permInfo.groupDisplay}"
                } else {
                    permInfo.ownerDisplay
                }
                addRow(activity.getString(R.string.om_script_runner_label_owner), ownerGroup)
            }
        }

        val (rowAudit, tvAudit) = addRow(
            activity.getString(R.string.om_script_runner_label_audit),
            activity.getString(if (isElf) R.string.om_script_runner_audit_analyzing_elf else R.string.om_script_runner_audit_analyzing_script),
            valueColor = auditIdleBlue,
            boldValue = true
        )
        fun openAuditOnClick(report: ScriptAuditReport, content: String) {
            val auditClick = View.OnClickListener {
                showScriptAuditDetailsDialog(activity, path, report, content, onExecuteDirect = {
                    dialog?.dismiss()
                    executeScriptOrBinary(activity, path)
                })
            }
            rowAudit.setOnClickListener(auditClick)
            tvAudit.setOnClickListener(auditClick)
        }

        if (isElf) {
            val (_, tvInterpreter) = addRow(
                activity.getString(R.string.om_script_runner_label_interpreter),
                activity.getString(R.string.om_script_runner_interpreter_elf)
            )
            val (_, tvLines) = addRow(
                activity.getString(R.string.om_script_runner_label_content),
                activity.getString(R.string.om_script_runner_value_compiled_exec)
            )
            activeJobs += uiScope.launch {
                val (elfReport, scriptReport, summaryText) = withContext(Dispatchers.IO) {
                    val elf = ElfInspector.inspect(path)
                    Triple(elf, elf.toScriptAuditReport(), buildElfSummaryText(elf))
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                currentAuditReport = scriptReport
                currentScriptText = summaryText
                auditCompleted = true

                tvInterpreter.text = elfReport.interpreter ?: activity.getString(
                    if (elfReport.isDynamic) R.string.om_script_runner_elf_dynamic else R.string.om_script_runner_elf_static
                )
                tvSubtitle.text = activity.getString(R.string.om_script_runner_elf_subtitle_format, elfReport.machineArch)
                ivIcon.setImageResource(if (elfReport.is64Bit) R.drawable.ic_exec_elf_64 else R.drawable.ic_exec_elf_32)
                tvLines.text = "${elfReport.machineArch} · ${if (elfReport.isPie) "PIE ✓" else "Non-PIE ⚠️"}"

                if (elfReport.totalFindings == 0) {
                    tvAudit.text = activity.getString(R.string.om_script_runner_elf_safe)
                    tvAudit.setTextColor(safeGreen)
                } else {
                    tvAudit.text = activity.getString(R.string.om_script_runner_elf_risks_format, elfReport.totalFindings)
                    tvAudit.setTextColor(warnOrange)
                }

                openAuditOnClick(scriptReport, summaryText)
            }
        }

        // The first MB of the script: what it does, its interpreter and its line endings.
        if (!isElf) {
            activeJobs += uiScope.launch {
                val analysis = withContext(Dispatchers.IO) { analyzeScript(path) }
                if (activity.isFinishing || activity.isDestroyed) return@launch

                val report = analysis.report
                currentAuditReport = report
                currentScriptText = analysis.content
                auditCompleted = true

                if (analysis.shebang != null) {
                    tvSubtitle.text = "Script (${analysis.shebang.removePrefix("#!").trim()})"
                }
                tvAudit.text = when {
                    report == null -> activity.getString(R.string.om_script_runner_audit_unavailable)
                    analysis.truncated -> activity.getString(
                        R.string.om_script_runner_audit_partial_format,
                        ScriptFileAccess.MAX_HEAD_BYTES.toLong().asFileSize().formatHumanReadable(activity),
                        report.totalFindings
                    )
                    report.totalFindings == 0 -> activity.getString(R.string.om_script_runner_script_safe)
                    else -> activity.getString(R.string.om_script_runner_script_warnings_format, report.totalFindings)
                }
                if (report == null || report.totalFindings > 0) {
                    tvAudit.setTextColor(warnOrange)
                } else if (!analysis.truncated) {
                    tvAudit.setTextColor(safeGreen)
                }
                if (report != null) openAuditOnClick(report, analysis.content)

                if (analysis.hasCrlf) {
                    addRow(
                        activity.getString(R.string.om_script_runner_label_line_format),
                        activity.getString(R.string.om_script_runner_crlf_tap_convert),
                        valueColor = warnOrange
                    ) { tvLineEnding ->
                        activeJobs += uiScope.launch {
                            val error = withContext(Dispatchers.IO) {
                                runCatching { LineEndings.convertToLf(path) }.exceptionOrNull()
                            }
                            if (activity.isFinishing || activity.isDestroyed) return@launch
                            if (error == null) {
                                tvLineEnding.text = "LF (Unix)"
                                tvLineEnding.setTextColor(safeGreen)
                                Toast.makeText(activity, R.string.file_properties_script_convert_success, Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(activity, activity.getString(R.string.om_error_format, error.message.orEmpty()), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }

        // Where it runs (Android or the Linux extension) and tracing, one tap away.
        fun environmentText() =
            (if (executionEnvironment(activity) == "termex") "Linux · bash" else "/system/bin/sh") + "  ›"
        addRow(
            activity.getString(R.string.om_prun_more),
            environmentText(),
            valueColor = linkColor
        ) { tvEnvironment ->
            showPreferencesDialog(activity, path) { tvEnvironment.text = environmentText() }
        }

        // Remembered for the next script. Without root on the device there is nothing to choose.
        if (TerminalExpansionManager.isRootAvailable()) {
            val sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val scriptPath = scriptPathString(path)
            val needsRootByPath = me.zhanghai.android.files.terminal.TerminalExitDiagnosis.isRootOnlyPath(scriptPath) ||
                (path.isLinuxPath && !path.toFile().canRead())
            view.findViewById<CheckBox>(R.id.checkPropRoot).apply {
                visibility = View.VISIBLE
                setTextColor(palette.textPrimary)
                isChecked = sp.getBoolean(KEY_EXEC_ROOT, false) || needsRootByPath
                if (needsRootByPath && isChecked) {
                    sp.edit().putBoolean(KEY_EXEC_ROOT, true).apply()
                }
                setOnCheckedChangeListener { _, isChecked ->
                    sp.edit().putBoolean(KEY_EXEC_ROOT, isChecked).apply()
                }
            }
        }

        val createdDialog = MaterialAlertDialogBuilder(activity)
            .setView(view)
            .create()
        dialog = createdDialog
        createdDialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.dialogBg))
        createdDialog.setOnDismissListener {
            activeJobs.forEach { it.cancel() }
        }

        // Button 1: PERMISOS
        if (showFileRows) {
            btnAction1.visibility = View.VISIBLE
            btnAction1.text = activity.getString(R.string.file_properties_permission)
            btnAction1.setTextColor(palette.accentColor)
            btnAction1.setOnClickListener { editPermissions() }
        }

        // Button 2: HASH (MD5 / SHA-1 / SHA-256 / CRC32 inline). Those of a script are in Properties.
        var hashesCalculated = false
        btnAction2.visibility = if (isElf) View.VISIBLE else View.GONE
        btnAction2.text = "HASH"
        btnAction2.setTextColor(warnOrange)
        btnAction2.setOnClickListener {
            if (hashesCalculated) return@setOnClickListener
            hashesCalculated = true
            btnAction2.isEnabled = false
            btnAction2.alpha = 0.5f
            val (_, tvCrc) = addRow("CRC32", activity.getString(R.string.om_prop_calculating))
            val (_, tvMd5) = addRow("MD5", activity.getString(R.string.om_prop_calculating))
            val (_, tvSha1) = addRow("SHA-1", activity.getString(R.string.om_prop_calculating))
            val (_, tvSha256) = addRow("SHA-256", activity.getString(R.string.om_prop_calculating))

            activeJobs += uiScope.launch {
                try {
                    val (crcHex, md5Hex, sha1Hex, sha256Hex) = withContext(Dispatchers.IO) {
                        val crc = CRC32()
                        val md5 = MessageDigest.getInstance("MD5")
                        val sha1 = MessageDigest.getInstance("SHA-1")
                        val sha256 = MessageDigest.getInstance("SHA-256")
                        path.newInputStream().use { inp ->
                            val buf = ByteArray(16384)
                            var n: Int
                            while (inp.read(buf).also { n = it } != -1) {
                                crc.update(buf, 0, n)
                                md5.update(buf, 0, n)
                                sha1.update(buf, 0, n)
                                sha256.update(buf, 0, n)
                            }
                        }
                        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
                        listOf(
                            "%08x".format(crc.value),
                            md5.digest().toHex(),
                            sha1.digest().toHex(),
                            sha256.digest().toHex()
                        )
                    }
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    tvCrc.text = crcHex
                    tvMd5.text = md5Hex
                    tvSha1.text = sha1Hex
                    tvSha256.text = sha256Hex
                } catch (e: Exception) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        tvMd5.text = tvMd5.context.getString(R.string.om_error_format, e.message.orEmpty())
                    }
                }
            }
        }

        // Button 3: EDITAR
        btnAction3.visibility = View.VISIBLE
        btnAction3.text = activity.getString(R.string.script_action_edit)
        btnAction3.setTextColor(palette.textPrimary)
        btnAction3.setOnClickListener {
            dialog?.dismiss()
            editScriptOrBinary(activity, path)
        }

        // Button 4: EJECUTAR
        btnAction4.visibility = View.VISIBLE
        btnAction4.text = activity.getString(R.string.script_action_execute)
        btnAction4.setTextColor(if (palette.isDark) Color.parseColor("#4CAF50") else Color.parseColor("#2E7D32"))
        fun runWithAuditCheck(report: ScriptAuditReport?, content: String) {
            if (report == null && willRunAsRoot(activity)) {
                // Not checked is not safe: as root, the user decides.
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.om_script_runner_pre_title)
                    .setMessage(R.string.om_script_runner_audit_unavailable)
                    .setPositiveButton(R.string.om_script_runner_execute) { _, _ ->
                        dialog?.dismiss()
                        executeScriptOrBinary(activity, path)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return
            }
            // Without root Android already protects the system: no warning screens, just run it.
            if (report != null && report.totalFindings > 0 && willRunAsRoot(activity)) {
                showPreExecutionAuditWarningDialog(
                    activity = activity,
                    path = path,
                    report = report,
                    scriptContent = content
                ) {
                    dialog?.dismiss()
                    executeScriptOrBinary(activity, path)
                }
            } else {
                dialog?.dismiss()
                executeScriptOrBinary(activity, path)
            }
        }
        btnAction4.setOnClickListener {
            if (auditCompleted) {
                runWithAuditCheck(currentAuditReport, currentScriptText)
            } else {
                btnAction4.isEnabled = false
                activeJobs += uiScope.launch {
                    try {
                        val (report, text) = withContext(Dispatchers.IO) {
                            if (isElf) {
                                val elf = ElfInspector.inspect(path)
                                elf.toScriptAuditReport() to buildElfSummaryText(elf)
                            } else {
                                val analysis = analyzeScript(path)
                                analysis.report to analysis.content
                            }
                        }
                        if (activity.isFinishing || activity.isDestroyed) return@launch
                        currentAuditReport = report
                        currentScriptText = text
                        auditCompleted = true
                        btnAction4.isEnabled = true
                        runWithAuditCheck(report, text)
                    } catch (_: Throwable) {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            btnAction4.isEnabled = true
                        }
                    }
                }
            }
        }

        dialog?.show()
    }

    /** "termex" (the Linux extension, when it is installed) or "system", as the user chose. */
    private fun executionEnvironment(context: Context): String {
        if (!TerminalExpansionManager.isTermexInstalled(context)) return "system"
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getString(KEY_EXEC_ENV, "termex") ?: "termex"
    }

    /** Where scripts run, and whether this one is traced. "Run as root" is in the script's dialog. */
    fun showPreferencesDialog(activity: Activity, path: Path? = null, onSaved: () -> Unit = {}) {
        val sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val palette = OpenManagerPalette.from(activity)
        val savedEnv = executionEnvironment(activity)

        val scriptPath = path?.let { if (it.isLinuxPath) it.toFile().absolutePath else it.toString() }
        val binding = ScriptPreferencesDialogBinding.inflate(LayoutInflater.from(activity))
        binding.radioSystem.setTextColor(palette.textPrimary)
        binding.radioTermex.setTextColor(palette.textPrimary)
        binding.checkTracer.setTextColor(palette.textPrimary)
        binding.tvSystemEnvSummary.setTextColor(palette.textSecondary)
        binding.tvTracerSummary.setTextColor(palette.textSecondary)

        binding.checkTracer.isChecked = ScriptTracerPreferences.isTracerEnabled(activity, scriptPath)

        fun refreshExtensionStatus(selectIfInstalled: Boolean = false) {
            val installed = TerminalExpansionManager.isTermexInstalled(activity)
            if (installed) {
                val ver = TerminalExpansionManager.getTermexVersion(activity) ?: "3.10"
                binding.tvTermexEnvSummary.text =
                    activity.getString(R.string.script_pref_termex_installed_format, ver)
                binding.tvTermexEnvSummary.setTextColor(
                    if (palette.isDark) Color.parseColor("#81C784") else Color.parseColor("#2E7D32")
                )
                if (selectIfInstalled) {
                    binding.radioTermex.isChecked = true
                }
            } else {
                binding.tvTermexEnvSummary.text =
                    activity.getString(R.string.script_pref_termex_not_installed_summary)
                binding.tvTermexEnvSummary.setTextColor(palette.textSecondary)
                if (binding.radioTermex.isChecked) {
                    binding.radioSystem.isChecked = true
                }
            }
        }

        if (savedEnv == "termex") {
            binding.radioTermex.isChecked = true
        } else {
            binding.radioSystem.isChecked = true
        }
        refreshExtensionStatus()

        val onTermexPrompt = View.OnClickListener {
            if (!TerminalExpansionManager.isTermexInstalled(activity)) {
                binding.radioSystem.isChecked = true
                TerminalExpansionManager.showExpansionInstallerDialog(activity) {
                    refreshExtensionStatus(selectIfInstalled = true)
                }
            } else {
                refreshExtensionStatus(selectIfInstalled = true)
            }
        }
        binding.radioTermex.setOnClickListener(onTermexPrompt)
        binding.tvTermexEnvSummary.setOnClickListener(onTermexPrompt)

        val prefDialog = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val chosenEnv = if (binding.radioTermex.isChecked && TerminalExpansionManager.isTermexInstalled(activity)) {
                    "termex"
                } else {
                    "system"
                }
                sp.edit().putString(KEY_EXEC_ENV, chosenEnv).apply()
                ScriptTracerPreferences.setTracerEnabled(activity, scriptPath, binding.checkTracer.isChecked)
                onSaved()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        prefDialog.show()
    }

    private fun editScriptOrBinary(activity: Activity, path: Path) {
        if (isElfBinary(path)) {
            HexEditorActivity.start(activity, path)
        } else {
            val intent = Intent(activity, TextEditorActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                extraPath = path
            }
            activity.startActivity(intent)
        }
    }

    fun checkElfCompatibility(path: Path): Pair<Boolean, String> {
        return try {
            val report = ElfInspector.inspect(path)
            report.isAbiCompatible to report.machineArch
        } catch (_: Throwable) {
            true to "ELF"
        }
    }

    /** Turns a script with Windows line endings into LF. Whether it did. */
    private fun convertCrlf(path: Path): Boolean =
        try {
            val head = ScriptFileAccess.head(path, CRLF_CHECK_BYTES)
            val hasCrlf = head != null && LineEndings.hasCrlf(head.bytes)
            if (hasCrlf) LineEndings.convertToLf(path)
            hasCrlf
        } catch (_: Exception) {
            false
        }

    private sealed class LaunchCheck {
        object Empty : LaunchCheck()
        object RefusedByDfroot : LaunchCheck()
        class IncompatibleElf(val arch: String) : LaunchCheck()
        class Ready(val convertedCrlf: Boolean) : LaunchCheck()
    }

    /** Everything that reads the file before running it. Not for the main thread. */
    private fun checkBeforeRunning(context: Context, path: Path): LaunchCheck {
        if (ScriptFileAccess.isEmpty(path)) return LaunchCheck.Empty
        if (willRunAsRoot(context) && DeadManProtectionManager.isDfrootProtectionActive(context) &&
            dfrootRefusesBeforeRunning(path)
        ) {
            return LaunchCheck.RefusedByDfroot
        }
        if (isElfBinary(path)) {
            val (compatible, elfArch) = checkElfCompatibility(path)
            return if (compatible) LaunchCheck.Ready(false) else LaunchCheck.IncompatibleElf(elfArch)
        }
        return LaunchCheck.Ready(convertCrlf(path))
    }

    private fun executeScriptOrBinary(activity: Activity, path: Path) {
        if (path.isArchivePath) {
            Toast.makeText(activity, R.string.om_script_runner_archive_cannot_run, Toast.LENGTH_LONG).show()
            return
        }
        val uiScope = (activity as? LifecycleOwner)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main.immediate)
        uiScope.launch {
            val check = withContext(Dispatchers.IO) { checkBeforeRunning(activity, path) }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            when (check) {
                LaunchCheck.Empty ->
                    Toast.makeText(activity, R.string.script_exec_empty_file_error, Toast.LENGTH_LONG).show()
                LaunchCheck.RefusedByDfroot -> DeadManProtectionManager.showDirtyFlagProtectionDialog(activity)
                is LaunchCheck.IncompatibleElf ->
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.script_exec_incompatible_abi_title)
                        .setMessage(activity.getString(
                            R.string.script_exec_incompatible_abi_message,
                            check.arch,
                            Build.SUPPORTED_ABIS.joinToString(", ")
                        ))
                        .setPositiveButton(R.string.script_exec_incompatible_abi_proceed) { _, _ ->
                            checkConflictAndExecute(activity, path)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                is LaunchCheck.Ready -> {
                    if (check.convertedCrlf) {
                        Toast.makeText(activity, R.string.om_script_runner_crlf_auto_converted, Toast.LENGTH_SHORT).show()
                    }
                    checkConflictAndExecute(activity, path)
                }
            }
        }
    }

    /**
     * DFRoot, before a root run: the file itself is an OS/boot file, or the script's text would
     * really write partitions or OS files. A script that only works in the storage never stops here.
     */
    fun dfrootRefusesBeforeRunning(path: Path): Boolean {
        if (DeadManProtectionManager.isProtectedFromModification(path)) return true
        if (isElfBinary(path)) return false
        val head = ScriptFileAccess.head(path) ?: return false
        return runCatching {
            val text = String(head.bytes, StandardCharsets.UTF_8)
            val scriptPath = scriptPathString(path)
            ShellScriptAuditor.audit(text, scriptPath.substringBeforeLast('/', "/"), scriptPath).dangerousForDfroot
        }.getOrDefault(false)
    }

    /**
     * What the terminal is given to run a script as root. With Dead Man / DFRoot: the guard (asks
     * about the script's commands), the seatbelt (partitions hidden, OS read-only) and om-sentinel
     * (refuses the real syscalls, whatever the script hides).
     */
    fun rootScriptCommand(
        context: Context,
        scriptPath: String,
        shell: String,
        deadMan: Boolean,
        dfroot: Boolean,
        rule: ScriptTracerPreferences.DeletionPolicy? = ScriptTracerPreferences.scriptRule(context, scriptPath)
    ): String {
        val prep = "chmod 777 ${scriptPath.escapeShellArg()} 2>/dev/null"
        val inner = "$shell -c '. \"\$OM_GUARD_RC\" 2>/dev/null; . \"\$0\"' ${scriptPath.escapeShellArg()}"
        return if (deadMan || dfroot) {
            "$prep; ${RootSeatbelt.wrap(context, inner, required = false, deadMan = deadMan, dfroot = dfroot, rule = rule)}"
        } else if (OmSentinel.userPolicy(rule) != null) {
            // Only the script's own deletion rule: om-sentinel enforces it on whatever it runs.
            "$prep; ${OmSentinel.wrap(context, inner, rule)}"
        } else {
            "$prep; $shell ${scriptPath.escapeShellArg()}"
        }
    }

    /** The next run will use root (root available and "run as root" chosen). */
    fun willRunAsRoot(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_EXEC_ROOT, false) && TerminalExpansionManager.isRootAvailable()
    }

    fun setRunAsRoot(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EXEC_ROOT, enabled)
            .apply()
    }

    private fun checkConflictAndExecute(activity: Activity, path: Path) {
        if (ScriptExecutionManager.isRunning()) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.script_exec_conflict_title)
                .setMessage(activity.getString(
                    R.string.script_exec_conflict_message,
                    ScriptExecutionManager.activeScriptName,
                    ScriptExecutionManager.activePid
                ))
                // Several scripts can run at once: running alongside is the default choice.
                .setPositiveButton(R.string.script_exec_conflict_run_parallel) { _, _ ->
                    performExecuteScriptOrBinary(activity, path)
                }
                .setNeutralButton(R.string.script_exec_conflict_view_existing) { _, _ ->
                    val intent = Intent(activity, TerminalActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    }
                    activity.startActivity(intent)
                }
                .setNegativeButton(R.string.script_exec_conflict_kill_and_run) { _, _ ->
                    ScriptExecutionManager.terminateShell(activity)
                    performExecuteScriptOrBinary(activity, path)
                }
                .show()
            return
        }

        performExecuteScriptOrBinary(activity, path)
    }

    internal fun performExecuteScriptOrBinary(activity: Activity, path: Path) {
        val sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val defaultEnv = if (TerminalExpansionManager.isTermexInstalled(activity)) "termex" else "system"
        val env = sp.getString(KEY_EXEC_ENV, defaultEnv) ?: defaultEnv
        val isRoot = TerminalExpansionManager.isRootAvailable()
        val withRoot = isRoot && sp.getBoolean(KEY_EXEC_ROOT, false)

        val scriptPath = if (path.isLinuxPath) path.toFile().absolutePath else path.toString()
        val parentDir = if (path.isLinuxPath) path.toFile().parent ?: "/storage/emulated/0" else "/storage/emulated/0"

        val execCmd: String
        val isElf = isElfBinary(path)

        val isTermex = (env == "termex")
        val isBashUsable = isTermex && TerminalExpansionManager.isBashAvailable(activity)
        if (isTermex && !isBashUsable) {
            Toast.makeText(activity, R.string.om_script_runner_termex_unavailable, Toast.LENGTH_SHORT).show()
        }

        val deadMan = DeadManProtectionManager.isDeadManProtectionActive(activity)
        val dfroot = DeadManProtectionManager.isDfrootProtectionActive(activity)
        // Ask / Block for this script: enforced on every process it starts (/system/bin/rm, static
        // binaries...) by om-sentinel, with or without root.
        val rule = ScriptTracerPreferences.scriptRule(activity, scriptPath)
        if (isElf) {
            val binName = File(scriptPath).name
            execCmd = if (withRoot) {
                val elf = runCatching { ElfInspector.inspect(path) }.getOrNull()
                val plan = RootSeatbelt.planForElf(
                    elf?.findings?.map { it.symbol }?.toSet().orEmpty(),
                    elf?.systemCalls.orEmpty(),
                    deadMan, dfroot
                )
                if (plan.refuse) {
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.om_guard_elf_refused_title)
                        .setMessage(R.string.om_guard_elf_refused_kernel)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                    return
                }
                val (prep, target) = if (scriptPath.startsWith("/storage/") || scriptPath.startsWith("/sdcard/")) {
                    val tmpPath = "/data/local/tmp/$binName"
                    "cp -f ${scriptPath.escapeShellArg()} ${tmpPath.escapeShellArg()} 2>/dev/null && chmod 755 ${tmpPath.escapeShellArg()} 2>/dev/null" to tmpPath
                } else {
                    "chmod 755 ${scriptPath.escapeShellArg()} 2>/dev/null" to scriptPath
                }
                // Dead Man / DFRoot: the binary runs with partitions hidden and the OS read-only.
                val run = if (plan.isolate) {
                    RootSeatbelt.wrap(activity, target.escapeShellArg(), plan.isolationRequired, deadMan, dfroot, rule)
                } else {
                    OmSentinel.wrap(activity, target.escapeShellArg(), rule)
                }
                "$prep; $run"
            } else if (isBashUsable) {
                val termexDir = File(activity.filesDir, "termex")
                val termexTmp = File(termexDir, "tmp").apply { mkdirs() }
                val target = File(termexTmp, binName)
                try {
                    File(scriptPath).copyTo(target, overwrite = true)
                    target.setExecutable(true, false)
                    OmSentinel.wrap(activity, target.absolutePath.escapeShellArg(), rule, root = false)
                } catch (e: Exception) {
                    scriptPath.escapeShellArg()
                }
            } else {
                if (scriptPath.startsWith("/storage/") || scriptPath.startsWith("/sdcard/")) {
                    val execDir = File(activity.cacheDir, "bin_exec").apply { mkdirs() }
                    val target = File(execDir, binName)
                    try {
                        File(scriptPath).copyTo(target, overwrite = true)
                        target.setExecutable(true, false)
                        val elfInfo = ElfInspector.inspect(path)
                        val run = if (!elfInfo.isDynamic) {
                            target.absolutePath.escapeShellArg()
                        } else if (elfInfo.is64Bit && File("/system/bin/linker64").exists()) {
                            "/system/bin/linker64 ${target.absolutePath.escapeShellArg()}"
                        } else if (!elfInfo.is64Bit && File("/system/bin/linker").exists()) {
                            "/system/bin/linker ${target.absolutePath.escapeShellArg()}"
                        } else {
                            target.absolutePath.escapeShellArg()
                        }
                        OmSentinel.wrap(activity, run, rule, root = false)
                    } catch (e: Exception) {
                        scriptPath.escapeShellArg()
                    }
                } else {
                    scriptPath.escapeShellArg()
                }
            }
        } else {
            val shell = if (isBashUsable) "bash" else "sh"
            execCmd = if (withRoot) {
                val rootShell = if (isBashUsable) TerminalExpansionManager.rootBash(activity) ?: "sh" else "sh"
                rootScriptCommand(activity, scriptPath, rootShell, deadMan, dfroot, rule)
            } else {
                if (OmSentinel.userPolicy(rule, root = false) != null) {
                    // The guard loads first (one question per command); the sentinel sees the rest.
                    OmSentinel.wrap(
                        activity,
                        "$shell -c '. \"\$OM_GUARD_RC\" 2>/dev/null; . \"\$0\"' ${scriptPath.escapeShellArg()}",
                        rule,
                        root = false
                    )
                } else {
                    "$shell ${scriptPath.escapeShellArg()}"
                }
            }
        }

        val intent = TerminalActivity.createIntent(
            activity,
            path = parentDir,
            command = execCmd,
            forceRoot = withRoot,
            forceTermex = isBashUsable,
            activeScriptPath = scriptPath
        )
        activity.startActivity(intent)
    }
}
