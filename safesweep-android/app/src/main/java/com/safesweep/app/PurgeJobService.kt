package com.safesweep.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Environment
import com.safesweep.app.core.SafetyGuard
import com.safesweep.app.core.Trash
import kotlin.concurrent.thread

/**
 * Once a day, removes Recycle bin items that are past their 7 days, even if SafeSweep is never opened.
 * It does nothing else: it never scans and never cleans anything new.
 */
class PurgeJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "safesweep-purge") {
            runCatching { Trash(SafetyGuard(Environment.getExternalStorageDirectory())).purgeExpired() }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false // tomorrow's run picks up anything left

    companion object {
        private const val JOB_ID = 1

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            js.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(ctx, PurgeJobService::class.java))
                    .setPeriodic(24L * 3600 * 1000)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
