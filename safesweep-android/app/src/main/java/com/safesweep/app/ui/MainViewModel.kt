package com.safesweep.app.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.safesweep.app.core.AppAnalyzer
import com.safesweep.app.core.AppInfo
import com.safesweep.app.core.CleanReport
import com.safesweep.app.core.Cleaner
import com.safesweep.app.core.JunkItem
import com.safesweep.app.core.JunkScanner
import com.safesweep.app.core.SafetyGuard
import com.safesweep.app.core.ScanResult
import com.safesweep.app.core.SpeedAdvisor
import com.safesweep.app.core.SpeedTip
import com.safesweep.app.core.Trash
import com.safesweep.app.core.TrashEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StorageInfo(val total: Long, val free: Long, val ramTotal: Long, val ramAvail: Long)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context get() = getApplication()
    private val guard = SafetyGuard(Environment.getExternalStorageDirectory())
    private val trash = Trash(guard)

    var storageAccess by mutableStateOf(false); private set
    var usageAccess by mutableStateOf(false); private set
    var storage by mutableStateOf<StorageInfo?>(null); private set

    // scan / clean
    var scanning by mutableStateOf(false); private set
    val scanProgress = MutableStateFlow(0 to "")
    var result by mutableStateOf<ScanResult?>(null); private set
    val selected = mutableStateMapOf<String, Boolean>()
    var cleaning by mutableStateOf(false); private set
    var report by mutableStateOf<CleanReport?>(null)
    private var scanJob: Job? = null

    // speed check
    var tips by mutableStateOf<List<SpeedTip>>(emptyList()); private set

    // apps
    var apps by mutableStateOf<List<AppInfo>?>(null); private set
    var appsLoading by mutableStateOf(false); private set

    // recycle bin
    var trashEntries by mutableStateOf<List<TrashEntry>>(emptyList()); private set
    var message by mutableStateOf<String?>(null)

    fun refreshPermissionsAndStats() {
        storageAccess = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        usageAccess = AppAnalyzer.hasUsageAccess(ctx)
        val st = StatFs(Environment.getDataDirectory().path)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        storage = StorageInfo(st.totalBytes, st.availableBytes, mi.totalMem, mi.availMem)
        // Coming back from an uninstall or App info screen: the app list may have changed.
        if (apps != null) loadApps() else refreshTips()
        if (storageAccess) viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { trash.purgeExpired() } }
            loadTrash()
        }
    }

    private fun refreshTips() {
        val known = apps.takeIf { usageAccess }
        viewModelScope.launch {
            tips = withContext(Dispatchers.IO) {
                runCatching { SpeedAdvisor.evaluate(AppAnalyzer.phoneState(ctx, known)) }.getOrDefault(emptyList())
            }
        }
    }

    fun scan() {
        if (scanning || cleaning || !storageAccess) return
        report = null
        scanning = true
        scanJob = viewModelScope.launch {
            val r = try { withContext(Dispatchers.IO) {
                val pm = ctx.packageManager
                val installed = runCatching { AppAnalyzer.installedPackageNames(ctx) }.getOrNull()
                val job = coroutineContext
                val st = StatFs(Environment.getDataDirectory().path)
                JunkScanner(
                    guard = guard,
                    installedPackages = installed,
                    config = JunkScanner.Config(
                        preselectThumbnails = SpeedAdvisor.isLowOnSpace(st.totalBytes, st.availableBytes),
                    ),
                    apkVerdict = { f -> apkVerdict(pm, f) },
                ).scan(
                    progress = { n, cur -> scanProgress.value = n to cur },
                    isCancelled = { !job.isActive },
                )
            } } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                scanning = false
                message = "The scan stopped early (${e.javaClass.simpleName}). Nothing was changed."
                return@launch
            }
            result = r
            selected.clear()
            r.items.forEach { selected[it.path] = it.preselected }
            scanning = false
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanning = false
    }

    /** Only an installer for an app you already have, at the same or a newer version, is redundant. */
    private fun apkVerdict(pm: PackageManager, f: java.io.File): JunkScanner.ApkVerdict {
        if (!f.name.endsWith(".apk", ignoreCase = true)) return JunkScanner.ApkVerdict("App bundle", false)
        val info = runCatching { pm.getPackageArchiveInfo(f.path, 0) }.getOrNull()
            ?: return JunkScanner.ApkVerdict("Can't be read, may be damaged", false)
        val current = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
            ?: return JunkScanner.ApkVerdict("App not installed", false)
        return if (PackageInfoCompat.getLongVersionCode(current) >= PackageInfoCompat.getLongVersionCode(info))
            JunkScanner.ApkVerdict("App already installed", true)
        else JunkScanner.ApkVerdict("Newer than the version you have", false)
    }

    fun selectedItems(): List<JunkItem> = result?.items?.filter { selected[it.path] == true }.orEmpty()

    fun clean() {
        val items = selectedItems()
        if (items.isEmpty() || cleaning || scanning) return
        cleaning = true
        viewModelScope.launch {
            val rep = withContext(Dispatchers.IO) {
                val installed = runCatching { AppAnalyzer.installedPackageNames(ctx) }.getOrDefault(emptySet())
                    .mapTo(HashSet()) { it.lowercase() }
                // If the list can't be read, treat every app as installed so its folder is left alone.
                Cleaner(guard, trash, isInstalled = { installed.isEmpty() || it.lowercase() in installed }).clean(items)
            }
            val failedPaths = rep.failures.map { it.first.path }.toSet()
            result = result?.let { r ->
                r.copy(items = r.items.filter { it.path in failedPaths || selected[it.path] != true })
            }
            items.forEach { if (it.path !in failedPaths) selected.remove(it.path) }
            report = rep
            cleaning = false
            refreshPermissionsAndStats()
        }
    }

    fun loadApps() {
        if (appsLoading) return
        appsLoading = true
        viewModelScope.launch {
            apps = withContext(Dispatchers.IO) { runCatching { AppAnalyzer.loadApps(ctx) }.getOrDefault(emptyList()) }
            appsLoading = false
            refreshTips()
        }
    }

    fun loadTrash() {
        viewModelScope.launch { trashEntries = withContext(Dispatchers.IO) { trash.list() } }
    }

    fun restore(e: TrashEntry) = viewModelScope.launch {
        val err = withContext(Dispatchers.IO) { trash.restore(e) }
        message = err?.let { "Could not restore: $it" } ?: "Restored to ${e.originalPath}"
        loadTrash()
    }

    fun deleteForever(e: TrashEntry) = viewModelScope.launch {
        withContext(Dispatchers.IO) { trash.delete(e) }
        loadTrash(); refreshPermissionsAndStats()
    }

    fun emptyTrash() = viewModelScope.launch {
        val left = withContext(Dispatchers.IO) { trash.list().count { !trash.delete(it) } }
        message = if (left == 0) "Recycle bin emptied" else "$left item(s) could not be removed"
        report = null
        loadTrash(); refreshPermissionsAndStats()
    }
}
