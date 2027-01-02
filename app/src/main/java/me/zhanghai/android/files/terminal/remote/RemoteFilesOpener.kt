/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import android.text.InputType
import android.util.Log
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.coroutines.launch
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R

/**
 * Connects to the server of an SSH profile over SFTP, with the same credentials as its terminal,
 * and hands its start folder to [onOpened]. An open SSH tab of the profile lends its connection
 * (no second login), and a password that is not saved is asked for.
 */
class RemoteFilesOpener(
    private val activity: AppCompatActivity,
    private val onOpened: (Path) -> Unit
) {
    private var isOpening = false

    fun open(profile: RemoteProfile, typedPassword: String? = null) {
        if (isOpening) return
        val shared = (ConnectionsActivity.liveTransport(profile.id) as? SshTransport)?.sharedClient()
        val auth = RemoteFilesLauncher.authentication(profile, typedPassword)
        if (auth == null && shared == null) {
            askPassword(profile)
            return
        }
        isOpening = true
        val message = activity.getString(R.string.om_remote_files_opening, profile.displayName)
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        activity.lifecycleScope.launch {
            val result = runCatching { RemoteFilesLauncher.resolveStartDirectory(profile, auth, null, shared) }
            isOpening = false
            if (activity.isFinishing || activity.isDestroyed) return@launch
            result.onSuccess { dir ->
                RemoteProfileStore.markUsed(activity, profile.id)
                if (BuildConfig.DEBUG) {
                    Log.i(TAG, "SFTP from card ${profile.displayName} shared=${shared != null} dir=$dir")
                }
                onOpened(dir)
            }.onFailure { e ->
                Log.w(TAG, "Opening the server files failed", e)
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.om_remote_files_error_title)
                    .setMessage(RemoteFilesLauncher.describeError(activity, profile, e))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun askPassword(profile: RemoteProfile) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            hint = activity.getString(R.string.om_remote_password_hint)
        }
        val box = FrameLayout(activity).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.om_remote_password_title, profile.endpoint))
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                input.text.toString().takeIf { it.isNotEmpty() }?.let { open(profile, it) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        input.requestFocus()
    }

    companion object {
        private const val TAG = "OMRemoteFiles"
    }
}
