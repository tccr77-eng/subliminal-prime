package com.safesweep.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Environment
import com.safesweep.app.core.PhoneScan
import com.safesweep.app.core.SafetyGuard
import com.safesweep.app.core.Trash
import kotlin.concurrent.thread

/**
 * Once a day, removes Recycle bin items that are past their 7 days, even if SafeSweep is never opened.
 * If (and only if) the user switched on the weekly tidy, it also moves clear junk to the Recycle bin,
 * limited to [PhoneScan.AUTO_CATEGORIES].
 */
class PurgeJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        thread(name = "safesweep-purge") {
            val guard = SafetyGuard(Environment.getExternalStorageDirectory())
            runCatching { Trash(guard).purgeExpired() }
            runCatching { tidyIfDue(guard) }
            jobFinished(params, false)
        }
        return true
    }

    private fun tidyIfDue(guard: SafetyGuard) {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!prefs.getBoolean(AUTO_TIDY, false) || now - prefs.getLong(LAST_TIDY, 0) < 7 * DAY) return
        val report = PhoneScan.autoTidy(this, guard) { stopped }
        if (!stopped) prefs.edit().putLong(LAST_TIDY, now).putInt(LAST_TIDY_ITEMS, report.itemsDone).apply()
    }

    @Volatile private var stopped = false

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return false // tomorrow's run picks up anything left
    }

    companion object {
        const val PREFS = "safesweep"
        const val AUTO_TIDY = "auto_tidy"
        const val LAST_TIDY = "last_tidy"
        const val LAST_TIDY_ITEMS = "last_tidy_items"
        private const val DAY = 24L * 3600 * 1000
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
