/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** One of the ways to install an APK that there are on this phone. */
class InstallerChoice(
    val installer: ApkInstallHelper.Installer,
    /** Of the app, when it is one. */
    val packageName: String,
    val label: String,
    val icon: Drawable?
) {
    companion object {
        /** Only those that can install [fileName] now. Not for the main thread. */
        fun find(context: Context, fileName: String): List<InstallerChoice> {
            val choices = mutableListOf<InstallerChoice>()
            fun add(installer: ApkInstallHelper.Installer, label: Int, icon: Int) {
                choices += InstallerChoice(
                    installer, "", context.getString(label), AppCompatResources.getDrawable(context, icon)
                )
            }
            add(ApkInstallHelper.Installer.SYSTEM, R.string.om_apk_installer_system, R.drawable.ic_apps_white_24dp)
            if (ApkInstallHelper.isShizukuAvailable()) {
                add(ApkInstallHelper.Installer.SHIZUKU, R.string.om_apk_install_shizuku, R.drawable.ic_shizuku)
            }
            if (ApkInstallHelper.isRootAvailable()) {
                add(ApkInstallHelper.Installer.ROOT, R.string.install_root, R.drawable.ic_root_generic)
            }
            if (DhizukuInstaller.status(context) == DhizukuInstaller.Status.READY) {
                choices += InstallerChoice(
                    ApkInstallHelper.Installer.DHIZUKU, "", "Dhizuku",
                    AppCompatResources.getDrawable(context, R.drawable.ic_root_generic)
                )
            }
            for (app in ApkInstallerApps.find(context)) {
                if (ApkInstallerApps.isSystemInstaller(app.packageName) ||
                    !ApkInstallerApps.canInstall(context, fileName, app.packageName)) {
                    continue
                }
                val icon = runCatching { context.packageManager.getApplicationIcon(app.packageName) }.getOrNull()
                choices += InstallerChoice(ApkInstallHelper.Installer.APP, app.packageName, app.label, icon)
            }
            return choices
        }

        fun show(context: Context, choices: List<InstallerChoice>, onChosen: (InstallerChoice) -> Unit) {
            val textColor = OpenManagerPalette.from(context).textPrimary
            val adapter = object : ArrayAdapter<InstallerChoice>(
                context, R.layout.item_dialog_action_with_icon, choices
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = convertView ?: LayoutInflater.from(context)
                        .inflate(R.layout.item_dialog_action_with_icon, parent, false)
                    val choice = choices[position]
                    row.findViewById<ImageView>(R.id.ivActionIcon).apply {
                        setImageDrawable(choice.icon)
                        // The icon of an app has its own colours.
                        if (choice.installer == ApkInstallHelper.Installer.APP) clearColorFilter() else setColorFilter(textColor)
                    }
                    row.findViewById<TextView>(R.id.tvActionTitle).apply {
                        text = choice.label
                        setTextColor(textColor)
                    }
                    return row
                }
            }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.settings_apk_installer_app_title)
                .setAdapter(adapter) { _, which -> onChosen(choices[which]) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
