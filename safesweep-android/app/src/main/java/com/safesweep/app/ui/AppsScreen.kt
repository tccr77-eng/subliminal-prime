package com.safesweep.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.safesweep.app.core.AppInfo
import com.safesweep.app.core.formatBytes

private const val DAY = 24L * 3600 * 1000
const val FILTER_CACHES = 0
const val FILTER_UNUSED = 1
const val FILTER_BACKGROUND = 2
const val FILTER_BIGGEST = 3
private val FILTERS = listOf("Biggest caches", "Unused 30+ days", "Busy in background", "Biggest apps", "Pre-installed")

@Composable
fun AppsScreen(vm: MainViewModel, modifier: Modifier, filter: Int, onFilter: (Int) -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(vm.usageAccess) { vm.loadApps() }
    val now = System.currentTimeMillis()

    val apps = vm.apps.orEmpty()
    val shown: List<AppInfo> = when (filter) {
        FILTER_CACHES -> apps.filter { it.cacheBytes > 0 }.sortedByDescending { it.cacheBytes }
        // Without usage access every app would look unused, so show none.
        FILTER_UNUSED -> if (!vm.usageAccess) emptyList() else apps.filter { it.isUnused(now) }
            .sortedByDescending { it.appBytes + it.dataBytes + it.cacheBytes }
        FILTER_BACKGROUND -> apps.filter { it.isBusyInBackground }.sortedByDescending { it.backgroundMs }
        FILTER_BIGGEST -> apps.filter { !it.isSystem }.sortedByDescending { it.appBytes + it.dataBytes + it.cacheBytes }
        else -> apps.filter { it.isSystem && it.hasLauncherEntry }
            .sortedBy { it.label.lowercase() }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!vm.usageAccess) item {
            InfoCard(
                title = "Allow Usage access",
                body = "Lets SafeSweep READ each app's cache size and when you last used it. " +
                    "It's read-only: it can't change or stop any app.",
                button = "Open Usage access settings",
            ) { ctx.openUsageAccess() }
        }

        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                FILTERS.forEachIndexed { i, label ->
                    FilterChip(selected = filter == i, onClick = { onFilter(i) }, label = { Text(label) })
                }
            }
        }

        item {
            Text(
                when (filter) {
                    FILTER_CACHES -> "Total app cache: ${formatBytes(apps.sumOf { it.cacheBytes })}. Android doesn't let any app " +
                        "wipe another app's cache directly — use \"Clear all apps' caches\" on the Clean tab, " +
                        "or tap an app and choose Storage → Clear cache. (Never \"Clear storage\" unless you " +
                        "want to reset that app.)"
                    FILTER_UNUSED -> "Apps you installed but haven't opened in 30+ days. Uninstalling always goes through " +
                        "Android's own confirmation. System apps, keyboards and other apps " +
                        "that work without being opened aren't listed. Uninstalling also removes that app's data."
                    FILTER_BACKGROUND -> "Apps that kept working off-screen for over an hour in the last 7 days. " +
                        "Fine for music, maps or fitness. For anything else, open App info → Battery → Restricted. " +
                        "Don't restrict messaging or alarm apps, or their alerts may arrive late."
                    FILTER_BIGGEST -> "Every app you installed, biggest first. Uninstalling also removes that app's data."
                    else -> "Apps that came with the phone. If you never use one, open App info and tap Disable " +
                        "(if offered). Android only offers Disable for apps that are safe to switch off, and you " +
                        "can re-enable them any time. SafeSweep never removes these itself."
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (vm.appsLoading && vm.apps == null) item {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (shown.isEmpty()) item {
            Text(if (filter != FILTERS.lastIndex && !vm.usageAccess) "Needs Usage access (above)." else "Nothing here.")
        }

        items(shown, key = { it.packageName }) { app ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(app.label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(app.packageName, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (vm.usageAccess) {
                        Text(
                            "Cache ${formatBytes(app.cacheBytes)} · App ${formatBytes(app.appBytes)} · Data ${formatBytes(app.dataBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            if (filter == FILTER_BACKGROUND) "In background for ${app.backgroundMs / 3600_000} h this week"
                            else if (app.lastUsed < app.installedAt) "No use recorded recently"
                            else "Last used ${(now - app.lastUsed) / DAY} days ago",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { ctx.openAppInfo(app.packageName) }) {
                            Text(if (filter == FILTER_CACHES) "Clear cache…" else "App info")
                        }
                        if ((filter == FILTER_UNUSED || filter == FILTER_BIGGEST) && !app.isSystem) {
                            OutlinedButton(onClick = { ctx.requestUninstall(app.packageName) }) { Text("Uninstall…") }
                        }
                    }
                }
            }
        }

        item {
            TextButton(onClick = { vm.loadApps() }) { Text("Refresh list") }
        }
    }
}
