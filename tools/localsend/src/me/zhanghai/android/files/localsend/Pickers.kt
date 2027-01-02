/*
 * Copyright (c) 2027 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.localsend

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import androidx.activity.result.contract.ActivityResultContract
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import me.zhanghai.android.files.filelist.FilePickerActivity
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import java.io.File
import java.util.concurrent.Executors

/** Files of one of [types], chosen in the list of OpenManager: also of a server or inside a ZIP. */
internal class PickFiles(private vararg val types: String) : ActivityResultContract<Unit, List<Path>>() {
    override fun createIntent(context: Context, input: Unit): Intent = Intent(context, FilePickerActivity::class.java)
        .setAction(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(*types)).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)

    override fun parseResult(resultCode: Int, intent: Intent?): List<Path> =
        if (resultCode != Activity.RESULT_OK || intent == null) emptyList() else intent.extraPathList.ifEmpty { listOfNotNull(intent.extraPath) }
}

internal class PickFolder : ActivityResultContract<Unit, Path?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(context, FilePickerActivity::class.java).setAction(Intent.ACTION_OPEN_DOCUMENT_TREE)

    override fun parseResult(resultCode: Int, intent: Intent?): Path? = if (resultCode == Activity.RESULT_OK) intent?.extraPath else null
}

/** The apps that can be opened, to send one of them. */
internal class AppList(private val activity: Activity, private val views: Views, private val onChosen: (label: String, apks: List<File>) -> Unit) {
    private class App(val info: ApplicationInfo, val label: String)

    private val packages = activity.packageManager
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val icons = LruCache<String, Drawable>(60)
    private var all = emptyList<App>()
    private var shown = emptyList<App>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val app = shown[position]
            val row = old as? Views.AppRow ?: views.AppRow()
            row.show(app.label, app.info.packageName, icons[app.info.packageName])
            row.tag = app.info.packageName
            if (icons[app.info.packageName] == null) load(app, row)
            return row
        }
    }

    private fun load(app: App, row: Views.AppRow) {
        if (worker.isShutdown) return
        worker.execute {
            // It may have gone by while the others were read.
            if (row.tag != app.info.packageName) return@execute
            val icon = runCatching { app.info.loadIcon(packages) }.getOrNull() ?: return@execute
            main.post {
                icons.put(app.info.packageName, icon)
                if (row.tag == app.info.packageName) row.show(app.label, app.info.packageName, icon)
            }
        }
    }

    fun show() {
        val field = EditText(activity).apply {
            hint = Texts.FIND_APP.get()
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) = filter(s.toString().trim())
            })
        }
        val list = ListView(activity).apply {
            divider = null
            adapter = this@AppList.adapter
        }
        val content = views.column(field, list).apply { setPadding(views.dp(20), views.dp(8), views.dp(20), 0) }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(Texts.APP.get()).setView(content)
            .setNegativeButton(android.R.string.cancel, null).show()
        dialog.setOnDismissListener { worker.shutdownNow() }
        list.setOnItemClickListener { _, _, position, _ ->
            val app = shown[position]
            dialog.dismiss()
            onChosen(app.label, (listOf(app.info.sourceDir) + app.info.splitSourceDirs.orEmpty()).map { File(it) })
        }
        worker.execute {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packages.queryIntentActivities(launcher, 0).map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }
                .map { App(it, Device.clean(it.loadLabel(packages).toString(), 80)) }.sortedBy { it.label.lowercase() }
            main.post {
                all = apps
                filter(field.text.toString().trim())
            }
        }
    }

    private fun filter(text: String) {
        shown = if (text.isEmpty()) all else all.filter { it.label.contains(text, true) || it.info.packageName.contains(text, true) }
        adapter.notifyDataSetChanged()
    }
}
