package com.safesweep.app.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.text.DateFormat
import java.util.Date

/** Asks Android why SafeSweep last closed by itself, so a problem can be reported and fixed. Android 11+. */
object LastExit {
    data class Problem(val summary: String, val details: String, val time: Long)

    fun find(ctx: Context, newerThan: Long): Problem? {
        if (Build.VERSION.SDK_INT < 30) return null
        val exits = ctx.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
        // Android 17 closes apps over a memory limit: reason 17 from 17 QPR2, "other" plus this text before that.
        fun overMemory(e: ApplicationExitInfo) = e.reason == 17 || e.description.orEmpty().contains("MemoryLimiter")
        val exit = exits.firstOrNull {
            it.timestamp > newerThan && (overMemory(it) || it.reason in setOf(
                ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ))
        } ?: return null
        val summary = if (overMemory(exit)) "it used too much memory" else when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> "it stopped responding"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "it was using too much power or memory"
            else -> "it hit an error"
        }
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        val trace = runCatching {
            exit.traceInputStream?.bufferedReader()?.useLines { lines ->
                // Only our own main thread: enough to find the cause.
                lines.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(40).joinToString("\n")
            }
        }.getOrNull().orEmpty()
        return Problem(
            summary,
            "SafeSweep $version, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                "Closed ${DateFormat.getDateTimeInstance().format(Date(exit.timestamp))}: $summary\n" +
                "${exit.description.orEmpty()}\n$trace",
            exit.timestamp,
        )
    }
}
