package com.safesweep.app.core

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.WallpaperManager
import android.app.admin.DevicePolicyManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.os.storage.StorageManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import androidx.core.app.NotificationManagerCompat

data class AppInfo(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val appBytes: Long,
    val dataBytes: Long,
    val cacheBytes: Long,
    /** 0 = no usage recorded in the period Android keeps. */
    val lastUsed: Long,
    val installedAt: Long,
    /** Time spent running a foreground service (working without being on screen) in the last 7 days. */
    val backgroundMs: Long = 0,
    /** Keyboards, launchers, accessibility tools etc. work without ever being "opened". */
    val worksUnopened: Boolean = false,
    val hasLauncherEntry: Boolean = true,
) {
    fun isUnused(now: Long, days: Int = 30): Boolean {
        val cutoff = now - days * 24L * 3600 * 1000
        return !isSystem && !worksUnopened && installedAt in 1 until cutoff && lastUsed < cutoff
    }

    val isBusyInBackground: Boolean get() = !isSystem && backgroundMs >= 3600_000L
}

/** Read-only look at installed apps. It never changes anything itself. */
object AppAnalyzer {

    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Everything Android still knows about, including archived apps and apps removed with their data
     * kept, because those can come back and expect their files to be there.
     */
    fun installedPackageNames(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val apps = if (Build.VERSION.SDK_INT >= 35) {
            pm.getInstalledApplications(
                PackageManager.ApplicationInfoFlags.of(
                    PackageManager.MATCH_ARCHIVED_PACKAGES or PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong()
                )
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }
        return apps.map { it.packageName }.toSet()
    }

    /** Apps that do their job without being opened, so "last used" says nothing about them. */
    private fun worksUnopened(ctx: Context): Set<String> {
        val pkgs = HashSet<String>()
        runCatching {
            ctx.getSystemService(InputMethodManager::class.java).enabledInputMethodList.mapTo(pkgs) { it.packageName }
        }
        runCatching { accessibilityServices(ctx).mapTo(pkgs) { it.resolveInfo.serviceInfo.packageName } }
        runCatching {
            ctx.getSystemService(DevicePolicyManager::class.java).activeAdmins?.mapTo(pkgs) { it.packageName }
        }
        runCatching { WallpaperManager.getInstance(ctx).wallpaperInfo?.let { pkgs += it.packageName } }
        runCatching { pkgs += NotificationManagerCompat.getEnabledListenerPackages(ctx) }
        runCatching {
            ctx.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
            )?.let { pkgs += it.activityInfo.packageName }
        }
        return pkgs
    }

    private fun accessibilityServices(ctx: Context): List<AccessibilityServiceInfo> =
        ctx.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)

    /** [apps] is null when usage access is off or they aren't loaded yet. */
    fun phoneState(ctx: Context, apps: List<AppInfo>?): PhoneState {
        val st = StatFs(Environment.getDataDirectory().path)
        val mem = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
        val power = ctx.getSystemService(PowerManager::class.java)
        val now = System.currentTimeMillis()
        return PhoneState(
            totalBytes = st.totalBytes,
            freeBytes = st.availableBytes,
            uptimeMs = SystemClock.elapsedRealtime(),
            lowMemory = mem.lowMemory,
            powerSaver = power.isPowerSaveMode,
            overheating = Build.VERSION.SDK_INT >= 29 && runCatching {
                power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
            }.getOrDefault(false),
            accessibilityServices = runCatching {
                accessibilityServices(ctx).map { it.resolveInfo.loadLabel(ctx.packageManager).toString() }.distinct()
            }.getOrDefault(emptyList()),
            unusedApps = apps?.count { it.isUnused(now) },
            busyBackgroundApps = if (Build.VERSION.SDK_INT >= 29) apps?.count { it.isBusyInBackground } else null,
        )
    }

    fun loadApps(ctx: Context): List<AppInfo> {
        val pm = ctx.packageManager
        val usage = hasUsageAccess(ctx)
        val now = System.currentTimeMillis()

        val lastUsedMap: Map<String, Long> = if (usage) {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            runCatching {
                usm.queryAndAggregateUsageStats(now - 365L * 24 * 3600 * 1000, now)
                    .mapValues { it.value.lastTimeUsed }
            }.getOrDefault(emptyMap())
        } else emptyMap()

        val backgroundMap: Map<String, Long> = if (usage && Build.VERSION.SDK_INT >= 29) {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            runCatching {
                // Daily figures only: the aggregate query can mix in longer periods and overstate the week.
                usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 7L * 24 * 3600 * 1000, now)
                    .groupBy { it.packageName }
                    .mapValues { (_, days) -> days.sumOf { it.totalTimeForegroundServiceUsed } }
            }.getOrDefault(emptyMap())
        } else emptyMap()
        val unopened = worksUnopened(ctx)

        val ssm = ctx.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
        val user = Process.myUserHandle()

        @Suppress("DEPRECATION")
        val apps = pm.getInstalledApplications(0)
        return apps.filter { it.packageName != ctx.packageName }.map { ai ->
            val stats = if (usage) runCatching {
                ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, user)
            }.getOrNull() else null
            val launcher = hasLauncherEntry(pm, ai.packageName)
            val installedAt = runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(ai.packageName, 0).firstInstallTime
            }.getOrDefault(0L)
            AppInfo(
                packageName = ai.packageName,
                label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName),
                isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                appBytes = stats?.appBytes ?: 0,
                dataBytes = stats?.dataBytes ?: 0,
                cacheBytes = stats?.cacheBytes ?: 0,
                lastUsed = lastUsedMap[ai.packageName] ?: 0L,
                installedAt = installedAt,
                backgroundMs = backgroundMap[ai.packageName] ?: 0L,
                worksUnopened = ai.packageName in unopened || !launcher,
                hasLauncherEntry = launcher,
            )
        }
    }

    private fun hasLauncherEntry(pm: PackageManager, pkg: String): Boolean =
        pm.getLaunchIntentForPackage(pkg) != null
}
