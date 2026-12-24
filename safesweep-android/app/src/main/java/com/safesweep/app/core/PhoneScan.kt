package com.safesweep.app.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.os.StatFs
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

/** Puts the scanner and cleaner together with what this phone knows. Used by the screen and the weekly tidy. */
object PhoneScan {
    /** The weekly tidy may only ever touch these, and all of them go to the Recycle bin. */
    val AUTO_CATEGORIES = setOf(
        Category.TEMP_FILES, Category.INCOMPLETE_DOWNLOADS, Category.CHAT_CACHE, Category.APK_FILES,
    )

    fun scan(
        ctx: Context, guard: SafetyGuard, checkPhotos: Boolean,
        progress: (Int, String) -> Unit, isCancelled: () -> Boolean,
    ): ScanResult {
        val st = StatFs(Environment.getDataDirectory().path)
        return JunkScanner(
            guard = guard,
            installedPackages = runCatching { AppAnalyzer.installedPackageNames(ctx) }.getOrNull(),
            config = JunkScanner.Config(
                preselectThumbnails = SpeedAdvisor.isLowOnSpace(st.totalBytes, st.availableBytes),
            ),
            photoCheck = if (checkPhotos) Photos::check else null,
            apkVerdict = { apkVerdict(ctx.packageManager, it) },
        ).scan(progress, isCancelled)
    }

    fun cleaner(ctx: Context, guard: SafetyGuard, trash: Trash): Cleaner {
        val installed = runCatching { AppAnalyzer.installedPackageNames(ctx) }.getOrDefault(emptySet())
            .mapTo(HashSet()) { it.lowercase() }
        // If the list can't be read, treat every app as installed so its folder is left alone.
        return Cleaner(guard, trash, isInstalled = { installed.isEmpty() || it.lowercase() in installed })
    }

    fun autoTidy(ctx: Context, guard: SafetyGuard, isCancelled: () -> Boolean): CleanReport {
        val items = scan(ctx, guard, checkPhotos = false, { _, _ -> }, isCancelled).items
            .filter { it.preselected && it.category in AUTO_CATEGORIES }
        return cleaner(ctx, guard, Trash(guard)).clean(if (isCancelled()) emptyList() else items)
    }

    /** Only an installer for an app you already have, at the same or a newer version, is redundant. */
    private fun apkVerdict(pm: PackageManager, f: File): JunkScanner.ApkVerdict {
        if (!f.name.endsWith(".apk", ignoreCase = true)) return JunkScanner.ApkVerdict("App bundle", false)
        val info = runCatching { pm.getPackageArchiveInfo(f.path, 0) }.getOrNull()
            ?: return JunkScanner.ApkVerdict("Can't be read, may be damaged", false)
        val current = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
            ?: return JunkScanner.ApkVerdict("App not installed", false)
        return if (PackageInfoCompat.getLongVersionCode(current) >= PackageInfoCompat.getLongVersionCode(info))
            JunkScanner.ApkVerdict("App already installed", true)
        else JunkScanner.ApkVerdict("Newer than the version you have", false)
    }
}
