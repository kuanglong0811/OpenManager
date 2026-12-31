/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.content.Context
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * The entries of the side bar that can be hidden (#57). [key] is what the setting stores: the name
 * of the view, the same as the one [NavigationTitles] uses.
 */
enum class DrawerItems(
    val key: String,
    @IdRes val viewId: Int,
    @StringRes private val titleRes: Int,
    val isLocal: Boolean
) {
    ROOT("drawerItemRoot", R.id.drawerItemRoot, R.string.om_nav_root_title, true),
    INTERNAL("drawerItemInternal", R.id.drawerItemInternal, R.string.om_nav_internal_storage, true),
    DOWNLOADS("drawerItemDownloads", R.id.drawerItemDownloads, R.string.om_nav_downloads, true),
    ANDROID_DATA("drawerItemAndroidData", R.id.drawerItemAndroidData, R.string.om_nav_android_data_title, true),
    ADD_STORAGE("drawerItemAddStorage", R.id.drawerItemAddStorage, R.string.om_nav_add_storage, true),
    APKTOOL("drawerItemApktool", R.id.drawerItemApktool, R.string.om_nav_apktool_tools, false),
    APPS("drawerItemInstalledApps", R.id.drawerItemInstalledApps, R.string.navigation_installed_apps, false),
    RUNNING_APPS("drawerItemRunningApps", R.id.drawerItemRunningApps, R.string.navigation_running_apps, false),
    DISK_ANALYSIS("drawerItemDiskAnalysis", R.id.drawerItemDiskAnalysis, R.string.om_disk_analysis_title, false),
    TEXT_EDITOR("drawerItemTextEditor", R.id.drawerItemTextEditor, R.string.om_nav_text_editor, false),
    TERMINAL("drawerItemTerminal", R.id.drawerItemTerminal, R.string.om_nav_terminal, false),
    CONNECTIONS("drawerItemConnections", R.id.drawerItemConnections, R.string.om_connections_title, false),
    STORE("drawerItemStore", R.id.drawerItemStore, R.string.om_ext_store_title, false),
    RECYCLE_BIN("drawerItemRecycleBin", R.id.drawerItemRecycleBin, R.string.drawer_item_recycle_bin_title, false);

    /** The name the user gave it, if any. */
    private fun title(context: Context): String = NavigationTitles.get(key) ?: context.getString(titleRes)

    companion object {
        /** What is stored after leaving [shown] of [listed] checked; what was not listed is kept. */
        fun hiddenAfter(hidden: Set<String>, listed: List<String>, shown: Set<String>): Set<String> =
            (hidden - listed.toSet()) + (listed - shown)

        fun showDialog(context: Context) {
            // The recycle bin has no row while it is turned off.
            val items = entries.filter { it != RECYCLE_BIN || Settings.isRecycleBinActive }
            val hidden = Settings.DRAWER_HIDDEN_ITEMS.valueCompat
            val checked = BooleanArray(items.size) { items[it].key !in hidden }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.om_drawer_items_title)
                .setMultiChoiceItems(
                    items.map { it.title(context) }.toTypedArray(), checked
                ) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val shown = items.filterIndexed { index, _ -> checked[index] }.map { it.key }.toSet()
                    Settings.DRAWER_HIDDEN_ITEMS.putValue(
                        hiddenAfter(Settings.DRAWER_HIDDEN_ITEMS.valueCompat, items.map { it.key }, shown)
                    )
                }
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.om_drawer_items_show_all) { _, _ ->
                    Settings.DRAWER_HIDDEN_ITEMS.putValue(emptySet())
                }
                .show()
        }
    }
}
