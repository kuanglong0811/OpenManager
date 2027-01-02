/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import me.zhanghai.android.files.extensions.OmPluginCode
import kotlin.concurrent.thread

/** Starts the [OnlineWork] of the music plugin when Android says: see [OnlineStore.schedule]. */
class OnlineJob : JobService() {
    /** The one of now, by its job. */
    private val running = HashMap<Int, Stop>()

    private class Stop : OnlineWork.Stop {
        @Volatile
        var isAsked = false

        override fun isStopped(): Boolean = isAsked
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val stop = Stop()
        running[params.jobId] = stop
        thread(name = "OMMusicJob", priority = Thread.MIN_PRIORITY) {
            var isDone = true
            try {
                val work = OmPluginCode.loadMusicWork(applicationContext)
                if (work == null) OnlineStore.cancelJobs(applicationContext) else work.run(applicationContext, stop)
            } catch (e: Exception) {
                Log.w("OMMusic", "In the background", e)
                isDone = false
            }
            // Stopped, Android already knows.
            if (!stop.isAsked) jobFinished(params, !isDone)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.isAsked = true
        return true
    }
}
