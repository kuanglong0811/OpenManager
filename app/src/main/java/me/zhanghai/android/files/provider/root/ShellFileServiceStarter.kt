/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import android.annotation.SuppressLint
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.annotation.Keep
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.UserHandleCompat
import me.zhanghai.android.files.provider.remote.IRemoteFileService
import me.zhanghai.android.files.provider.remote.RemoteFileSystemException
import rikka.shizuku.ShizukuProcessFactory

/**
 * Starts the file service with a command of Shizuku instead of asking Shizuku for a user service.
 *
 * Shizuku hands the service it starts to its own app, which hands it to this one. Where the system
 * does not let the Shizuku app start in the background (MIUI, #51) it never arrives, even though
 * commands work. Here the process comes from a command and gives its binder to this app directly,
 * which is running as it is the one that asks.
 */
object ShellFileServiceStarter {
    internal const val AUTHORITY = BuildConfig.APPLICATION_ID + ".shell_file_service"
    internal const val METHOD_ATTACH = "attach"
    internal const val EXTRA_BINDER = "binder"

    private class Request {
        val latch = CountDownLatch(1)

        @Volatile
        var binder: IBinder? = null
    }

    private val lock = Any()
    private var request: Pair<String, Request>? = null

    /** The app's side of the process: it ends when this binder dies. */
    private val clientBinder = Binder()

    /** What a service started by [start] sent. Null when nobody waits for it: it ends then. */
    internal fun attach(token: String?, binder: IBinder?): IBinder? {
        if (token == null || binder == null) return null
        val request = synchronized(lock) { request?.takeIf { it.first == token }?.second } ?: return null
        request.binder = binder
        request.latch.countDown()
        return clientBinder
    }

    @Throws(RemoteFileSystemException::class)
    fun start(timeoutMillis: Long): IRemoteFileService {
        val token = UUID.randomUUID().toString()
        val request = Request()
        synchronized(lock) { this.request = token to request }
        val output = StringBuilder()
        var process: java.lang.Process? = null
        var successful = false
        try {
            process = try {
                ShizukuProcessFactory().newProcess(arrayOf("sh", "-c", command(token)), null, "/")
            } catch (e: Exception) {
                throw RemoteFileSystemException(e)
            }
            // Read until the end, or a full pipe would stop the process.
            val inputStream = process.inputStream
            Thread({
                runCatching {
                    inputStream.bufferedReader().forEachLine { line ->
                        synchronized(output) { if (output.length < MAX_OUTPUT) output.appendLine(line) }
                    }
                }
                // It ended without attaching: there is nothing to wait for.
                request.latch.countDown()
            }, "ShellFileServiceOutput").apply { isDaemon = true }.start()
            request.latch.await(timeoutMillis, TimeUnit.MILLISECONDS)
            val binder = request.binder ?: throw RemoteFileSystemException(
                "The file service did not start with a Shizuku command either: " +
                    synchronized(output) { output.toString().trim() }.ifEmpty { "no answer" }
            )
            successful = true
            return IRemoteFileService.Stub.asInterface(binder)
        } finally {
            synchronized(lock) { if (this.request?.first == token) this.request = null }
            if (!successful) runCatching { process?.destroy() }
        }
    }

    private fun command(token: String): String {
        val applicationInfo = application.applicationInfo
        val userId = Process.myUid() / UserHandleCompat.PER_USER_RANGE
        return "export CLASSPATH=${quote(applicationInfo.sourceDir)}; exec app_process /system/bin " +
            "--nice-name=${BuildConfig.APPLICATION_ID}:shell ${ShellFileServiceMain::class.java.name} " +
            "$token $userId 2>&1"
    }

    internal fun quote(argument: String): String = "'" + argument.replace("'", "'\\''") + "'"

    private const val MAX_OUTPUT = 4000
}

/**
 * Takes the binder of the service. Only who holds INTERACT_ACROSS_USERS_FULL (root, the shell, the
 * system) can call it, and the token is known only by the process that this app has just started.
 */
class ShellFileServiceProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != ShellFileServiceStarter.METHOD_ATTACH) return null
        val appId = UserHandleCompat.getAppId(Binder.getCallingUid())
        if (appId != Process.ROOT_UID && appId != Process.SHELL_UID) {
            throw SecurityException("Not root nor the shell: ${Binder.getCallingUid()}")
        }
        val client = ShellFileServiceStarter.attach(
            arg, extras?.getBinder(ShellFileServiceStarter.EXTRA_BINDER)
        ) ?: return null
        return Bundle().apply { putBinder(ShellFileServiceStarter.EXTRA_BINDER, client) }
    }

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?
    ): Int = 0
}

/** The process of [ShellFileServiceStarter], run by app_process as the shell or root. */
@Keep
@SuppressLint("BlockedPrivateApi", "DiscouragedPrivateApi", "PrivateApi", "SoonBlockedPrivateApi")
object ShellFileServiceMain {
    private const val LOG_TAG = "ShellFileService"

    @Keep
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val (token, userId) = args
            if (Looper.getMainLooper() == null) {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            }
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val activityThread = activityThreadClass.getMethod("systemMain").invoke(null)
            val systemContext = activityThreadClass.getMethod("getSystemContext")
                .invoke(activityThread) as Context
            // Its class loader knows where the native libraries are; the one of app_process doesn't.
            val classLoader = systemContext.createPackageContext(
                BuildConfig.APPLICATION_ID,
                Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
            ).classLoader
            val service = classLoader.loadClass(ShizukuFileServiceInterface::class.java.name)
                .getConstructor().newInstance() as IBinder
            val client = attach(userId.toInt(), token, service)
            if (client == null) {
                println("OpenManager did not take the file service")
                exitProcess(1)
            }
            client.linkToDeath({ exitProcess(0) }, 0)
            Log.i(LOG_TAG, "Attached as ${Process.myUid()}")
        } catch (t: Throwable) {
            t.printStackTrace(System.out)
            exitProcess(1)
        }
        Looper.loop()
        exitProcess(0)
    }

    /**
     * Calls [ShellFileServiceProvider] as the command `content call` does: this process is not an
     * app for the system, so a ContentResolver would be refused.
     */
    private fun attach(userId: Int, token: String, service: IBinder): IBinder? {
        val authority = ShellFileServiceStarter.AUTHORITY
        val activityManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.ActivityManager::class.java.getMethod("getService").invoke(null)
        } else {
            Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null)
        }!!
        val getProvider = activityManager.javaClass.methods.first { it.name == "getContentProviderExternal" }
        val providerToken = Binder()
        // (name, userId, token) until Android 9, (name, userId, token, tag) since.
        val holder = getProvider.invoke(
            activityManager,
            *listOf(authority, userId, providerToken, LOG_TAG).take(getProvider.parameterTypes.size).toTypedArray()
        ) ?: throw IllegalStateException("There is no provider $authority")
        val provider = holder.javaClass.getField("provider").get(holder)
            ?: throw IllegalStateException("The provider $authority does not answer")
        val extras = Bundle().apply { putBinder(ShellFileServiceStarter.EXTRA_BINDER, service) }
        return try {
            call(provider, authority, token, extras)?.getBinder(ShellFileServiceStarter.EXTRA_BINDER)
        } finally {
            runCatching {
                activityManager.javaClass.methods.first { it.name == "removeContentProviderExternal" }
                    .invoke(activityManager, authority, providerToken)
            }
        }
    }

    /** `IContentProvider.call()`, whose parameters changed in Android 10, 11 and 12. */
    private fun call(provider: Any, authority: String, token: String, extras: Bundle): Bundle? {
        val packageName = if (Process.myUid() == Process.SHELL_UID) "com.android.shell" else null
        val method = ShellFileServiceStarter.METHOD_ATTACH
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val source = android.content.AttributionSource.Builder(Process.myUid())
                    .setPackageName(packageName).build()
                add(listOf(source, authority, method, token, extras))
            }
            add(listOf(packageName, null, authority, method, token, extras))
            add(listOf(packageName, authority, method, token, extras))
            add(listOf(packageName, method, token, extras))
        }
        val methods = Class.forName("android.content.IContentProvider").methods.filter { it.name == "call" }
        for (arguments in candidates) {
            val call = methods.firstOrNull { it.accepts(arguments) } ?: continue
            try {
                return call.invoke(provider, *arguments.toTypedArray()) as Bundle?
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
        throw NoSuchMethodException("IContentProvider.call() in ${methods.joinToString()}")
    }

    private fun java.lang.reflect.Method.accepts(arguments: List<Any?>): Boolean =
        parameterTypes.size == arguments.size && parameterTypes.zip(arguments).all { (type, argument) ->
            argument == null || type.isInstance(argument)
        }
}
