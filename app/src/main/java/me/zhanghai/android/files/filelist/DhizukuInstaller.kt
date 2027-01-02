/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.SplitApkInstallReceiver.Companion.InstallFailure
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.ui.isUiAlive
import me.zhanghai.android.files.ui.runWithProgressDialog
import me.zhanghai.android.files.ui.showSafeDialog
import me.zhanghai.android.files.util.showToast
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.util.zip.ZipFile

/**
 * Installs APKs as the device owner, which Android lets install without asking, through Dhizuku
 * (#49). Everything is the [PackageInstaller] of Android, in this process: Dhizuku only passes on
 * its calls to the system, which then sees them coming from the device owner. So the APK is written
 * straight to the session, and the result comes back to this app.
 */
object DhizukuInstaller {
    private const val TAG = "OMDhizuku"

    private const val PACKAGE_NAME = "com.rosan.dhizuku"

    /** Of a user in a UID: UserHandle.PER_USER_RANGE. */
    private const val PER_USER_RANGE = 100_000

    private const val PERMISSION_TIMEOUT_MILLIS = 30_000L

    private const val RESULT_TIMEOUT_MILLIS = 5 * 60_000L

    enum class Status(@StringRes val text: Int) {
        READY(R.string.om_dhizuku_ready),
        UNSUPPORTED(R.string.om_dhizuku_unsupported),
        NOT_INSTALLED(R.string.om_dhizuku_not_installed),
        NOT_ACTIVE(R.string.om_dhizuku_not_active),
        NOT_RESPONDING(R.string.om_dhizuku_not_responding),
        NOT_AUTHORIZED(R.string.om_dhizuku_not_authorized)
    }

    sealed class Result {
        object Installed : Result()

        /** With [asksFirst], the normal installer would most likely fail too. */
        class Failed(val reason: String, val asksFirst: Boolean) : Result()
    }

    /** [isAuthorized] is null when Dhizuku gave no answer. */
    internal fun statusOf(isInstalled: Boolean, isOwner: Boolean, isAuthorized: Boolean?): Status = when {
        isAuthorized == true -> Status.READY
        isAuthorized == false -> Status.NOT_AUTHORIZED
        isOwner -> Status.NOT_RESPONDING
        isInstalled -> Status.NOT_ACTIVE
        else -> Status.NOT_INSTALLED
    }

    /** Whether what is wrong is the APK or the device, and not Dhizuku. */
    internal fun isFailureOfApk(failure: InstallFailure): Boolean = when (failure) {
        InstallFailure.BLOCKED, InstallFailure.OTHER -> false
        else -> true
    }

    /** Talks to Dhizuku, and may start it: not for the main thread. */
    fun status(context: Context): Status {
        // Its library needs Android 7.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return Status.UNSUPPORTED
        }
        val isAuthorized = try {
            if (Dhizuku.init(context.applicationContext)) Dhizuku.isPermissionGranted() else null
        } catch (e: RuntimeException) {
            Log.w(TAG, "No answer", e)
            null
        }
        val isInstalled = runCatching { context.packageManager.getPackageInfo(PACKAGE_NAME, 0) }.isSuccess
        val isOwner = runCatching { Dhizuku.getOwnerComponent(context)?.packageName == PACKAGE_NAME }
            .getOrDefault(false)
        return statusOf(isInstalled, isOwner, isAuthorized)
    }

    /** Asks the person in Dhizuku if they have not authorized this app yet. */
    suspend fun authorize(context: Context): Status = withContext(Dispatchers.IO) {
        val status = status(context)
        if (status != Status.NOT_AUTHORIZED) {
            return@withContext status
        }
        val answer = CompletableDeferred<Unit>()
        try {
            Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                override fun onRequestPermission(grantResult: Int) {
                    answer.complete(Unit)
                }
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "Can't ask for the authorization", e)
            return@withContext status
        }
        withTimeoutOrNull(PERMISSION_TIMEOUT_MILLIS) { answer.await() }
        status(context)
    }

    fun describe(context: Context, status: Status): String =
        context.getString(R.string.om_dhizuku_status_format, context.getString(status.text))

    private class Part(val name: String, val label: String, val size: Long, val open: () -> InputStream)

    /** An APK, or an APKS, XAPK or APKM, wherever it is. Cancelling it discards what was written. */
    suspend fun install(
        context: Context,
        path: Path,
        onProgress: (String) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val status = status(appContext)
        if (status != Status.READY) {
            return@withContext Result.Failed(describe(context, status), false)
        }
        val name = path.fileName.toString()
        var stagedFile: File? = null
        try {
            val localFile = if (path.isLinuxPath) path.toFile().takeIf { it.canRead() } else null
            val isBundle = ApkInstallHelper.isSplitApkBundleName(name) ||
                (localFile != null && ApkInstallHelper.isSplitApkArchiveFile(localFile))
            if (!isBundle) {
                val part = Part("base.apk", name, localFile?.length() ?: -1L) {
                    localFile?.inputStream() ?: path.newInputStream()
                }
                return@withContext install(context, name, listOf(part), onProgress)
            }
            val bundle = localFile ?: File(appContext.cacheDir, "om_dhizuku_${System.nanoTime()}.zip").also {
                stagedFile = it
                path.newInputStream().use { input -> it.outputStream().use { output -> copy(input, output) } }
            }
            ZipFile(bundle).use { zip ->
                val parts = ApkInstallHelper.collectSplitApkEntries(zip).map { info ->
                    Part(info.sessionEntryName, info.displayName, info.uncompressedSize) {
                        zip.getInputStream(zip.getEntry(info.zipEntryName))
                    }
                }
                if (parts.isEmpty()) {
                    Result.Failed(context.getString(R.string.om_split_install_no_apks_found), true)
                } else {
                    install(context, name, parts, onProgress)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Can't install $name", e)
            val cause = (e as? InvocationTargetException)?.targetException ?: e
            Result.Failed("Dhizuku: ${cause.localizedMessage ?: cause.javaClass.simpleName}", false)
        } finally {
            stagedFile?.delete()
        }
    }

    /** Since Android 9 reflection doesn't find them without this; nothing else is opened. */
    private fun allowHiddenPackageInstaller() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/content/pm/PackageInstaller", "Landroid/content/pm/IPackageInstaller"
            )
        }
    }

    private suspend fun install(
        context: Context,
        name: String,
        parts: List<Part>,
        onProgress: (String) -> Unit
    ): Result {
        allowHiddenPackageInstaller()
        val installer = createPackageInstaller(context.applicationContext)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (parts.all { it.size > 0 }) {
            params.setSize(parts.sumOf { it.size })
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            params.setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val sessionId = installer.createSession(params)
        var isFinished = false
        try {
            return installer.openSession(sessionId).use { session ->
                callThroughDhizuku(session)
                parts.forEachIndexed { index, part ->
                    onProgress(
                        context.getString(
                            R.string.om_split_install_preparing_format, index + 1, parts.size, part.label
                        )
                    )
                    session.openWrite(part.name, 0L, if (part.size > 0) part.size else -1L).use { output ->
                        part.open().use { input -> copy(input, output) }
                        session.fsync(output)
                    }
                }
                onProgress(name)
                val answer = commit(context.applicationContext, session, sessionId)
                    ?: return@use Result.Failed(context.getString(R.string.om_dhizuku_no_result), true)
                val status = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val message = answer.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.i(TAG, "Session $sessionId: status $status, $message")
                // While it waits for the person, the session is still there: it is discarded below.
                isFinished = status != PackageInstaller.STATUS_PENDING_USER_ACTION
                when (status) {
                    PackageInstaller.STATUS_SUCCESS -> Result.Installed
                    PackageInstaller.STATUS_PENDING_USER_ACTION ->
                        Result.Failed(context.getString(R.string.om_dhizuku_not_silent), false)
                    else -> {
                        val reason = SplitApkInstallReceiver.formatPackageInstallerFailure(status, message) {
                            if (it == InstallFailure.OTHER) {
                                context.getString(it.text, status)
                            } else {
                                context.getString(it.text)
                            }
                        }
                        val failure = SplitApkInstallReceiver.classifyPackageInstallerFailure(status, message)
                        Result.Failed(reason, isFailureOfApk(failure))
                    }
                }
            }
        } finally {
            if (!isFinished) {
                runCatching { installer.abandonSession(sessionId) }
            }
        }
    }

    /** The answer of the system, or null if there was none. */
    private suspend fun commit(context: Context, session: PackageInstaller.Session, sessionId: Int): Intent? {
        val action = "${context.packageName}.action.DHIZUKU_INSTALL_STATUS_$sessionId"
        val answer = CompletableDeferred<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                answer.complete(intent)
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        try {
            // The system adds the result to the intent.
            val mutableFlag =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(
                context, sessionId, Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
            )
            session.commit(pendingIntent.intentSender)
            return withTimeoutOrNull(RESULT_TIMEOUT_MILLIS) { answer.await() }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private suspend fun copy(input: InputStream, output: OutputStream) {
        val coroutineContext = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val size = input.read(buffer)
            if (size == -1) {
                break
            }
            output.write(buffer, 0, size)
        }
    }

    /**
     * A [PackageInstaller] of the device owner. Its constructor is hidden, and has got other
     * parameters over the versions of Android: they are given by their types.
     */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    private fun createPackageInstaller(context: Context): PackageInstaller {
        val interfaceClass = Class.forName("android.content.pm.IPackageInstaller")
        val field = PackageInstaller::class.java.getDeclaredField("mInstaller").apply { isAccessible = true }
        val service = wrap(field.get(context.packageManager.packageInstaller) as IInterface, interfaceClass)
        val constructor = PackageInstaller::class.java.declaredConstructors
            .first { interfaceClass in it.parameterTypes }
            .apply { isAccessible = true }
        var stringCount = 0
        val arguments = constructor.parameterTypes.map { type ->
            when (type) {
                interfaceClass -> service
                // The package of the installer, and since Android 12 an attribution tag.
                String::class.java -> if (stringCount++ == 0) Dhizuku.getOwnerPackageName() else null
                Int::class.javaPrimitiveType -> Process.myUid() / PER_USER_RANGE
                Context::class.java -> context
                PackageManager::class.java -> context.packageManager
                else -> null
            }
        }
        return constructor.newInstance(*arguments.toTypedArray()) as PackageInstaller
    }

    /** The system only takes the calls of a session from the app that created it. */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    private fun callThroughDhizuku(session: PackageInstaller.Session) {
        val field = PackageInstaller.Session::class.java.getDeclaredField("mSession").apply { isAccessible = true }
        val interfaceClass = Class.forName("android.content.pm.IPackageInstallerSession")
        field.set(session, wrap(field.get(session) as IInterface, interfaceClass))
    }

    private fun wrap(service: IInterface, interfaceClass: Class<*>): Any =
        Class.forName("${interfaceClass.name}\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, Dhizuku.binderWrapper(service.asBinder()))!!
}

/** Installs with Dhizuku; if it can't, says why and goes on with [useNormalInstaller]. */
fun FragmentActivity.installWithDhizuku(path: Path, useNormalInstaller: () -> Unit) {
    ApkInstallHelper.confirmInstall(this, path.fileName.toString(), ApkInstallHelper.Installer.DHIZUKU) {
        installWithDhizukuNow(path, useNormalInstaller)
    }
}

private fun FragmentActivity.installWithDhizukuNow(path: Path, useNormalInstaller: () -> Unit) {
    runWithProgressDialog(
        title = getString(R.string.om_dhizuku_installing_title),
        initialMessage = getString(R.string.loading),
        cancelButton = true
    ) { updateMessage ->
        val result = DhizukuInstaller.install(this, path) { updateMessage(it) }
        if (!isUiAlive) return@runWithProgressDialog
        when {
            result !is DhizukuInstaller.Result.Failed ->
                showToast(getString(R.string.om_install_success), Toast.LENGTH_LONG)
            result.asksFirst -> showSafeDialog {
                setTitle(R.string.om_dhizuku_failed_title)
                setMessage(result.reason)
                setPositiveButton(R.string.om_dhizuku_use_normal) { _, _ -> useNormalInstaller() }
                setNegativeButton(android.R.string.cancel, null)
            }
            else -> {
                showToast(getString(R.string.om_dhizuku_fallback_format, result.reason), Toast.LENGTH_LONG)
                useNormalInstaller()
            }
        }
    }
}
