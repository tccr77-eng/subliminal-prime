package com.safesweep.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.storage.StorageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.safesweep.app.core.Category
import com.safesweep.app.core.JunkItem
import com.safesweep.app.core.LastExit
import com.safesweep.app.core.Photos
import com.safesweep.app.core.Selection
import com.safesweep.app.core.Trash
import com.safesweep.app.core.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

private const val MAX_ROWS_PER_CATEGORY = 300

@Composable
fun CleanScreen(vm: MainViewModel, modifier: Modifier) {
    val ctx = LocalContext.current
    val expanded = remember { mutableStateMapOf<Category, Boolean>() }
    var confirm by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<JunkItem?>(null) }
    val legacyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshPermissionsAndStats()
    }
    val systemCacheClear = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.refreshPermissionsAndStats()
    }
    val result = vm.result
    // Reading the version makes this redraw when ticks change. Everything read here is a ready-made total.
    val version = vm.selectionVersion
    val selection = vm.selection
    val tickedCount = remember(version, selection) { selection?.tickedCount ?: 0 }
    val tickedBytes = remember(version, selection) { selection?.tickedBytes ?: 0L }

    Column(modifier) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            vm.lastProblem?.let { p ->
                item { ProblemCard(p, onDismiss = { vm.dismissProblem() }) }
            }
            item { StorageCard(vm.storage) }

            if (!vm.storageAccess) item {
                InfoCard(
                    title = "Allow storage access to scan",
                    body = "SafeSweep needs \"All files access\" to look through your shared storage " +
                        "(Downloads, DCIM, etc). It still cannot touch Android system files or other " +
                        "apps' private data — Android blocks that for every non-root app.",
                    button = "Grant access",
                ) {
                    if (Build.VERSION.SDK_INT >= 30) ctx.openAllFilesAccess()
                    else legacyPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            } else item {
                ScanCard(vm)
            }

            vm.report?.let { rep ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Done", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("${rep.itemsDone} items cleaned.")
                            if (rep.freedNow > 0) Text("${formatBytes(rep.freedNow)} freed immediately.")
                            if (rep.movedToTrash > 0) Text(
                                "${formatBytes(rep.movedToTrash)} moved to the Recycle bin. You can restore it for " +
                                    "${Trash.RETENTION_DAYS} days. It still uses space until then, or until you empty the bin."
                            )
                            if (rep.movedToTrash > 0 && vm.trashEntries.isNotEmpty())
                                OutlinedButton(onClick = { confirmEmpty = true }) { Text("Empty bin and free the space…") }
                            if (rep.failures.isNotEmpty()) {
                                Text("${rep.failures.size} items were left untouched for safety:")
                                rep.failures.take(5).forEach { (item, why) ->
                                    Text("• ${item.file.name}: $why", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }

            if (result != null && selection != null && !vm.scanning) {
                item {
                    Text(
                        if (result.items.isEmpty()) "Nothing to clean — your storage is tidy."
                        else "Found ${formatBytes(selection.totalBytes)} in ${result.items.size} items " +
                            "(${result.filesScanned} files checked).",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                selection.groups.forEach { group ->
                    val cat = group.category
                    val list = group.items
                    item(key = "cat_${cat.name}") {
                        CategoryHeader(
                            group, version, onTickAll = { vm.tickAll(group, it) },
                            expanded = expanded[cat] == true,
                            onToggleExpand = { expanded[cat] = expanded[cat] != true },
                        )
                    }
                    if (expanded[cat] == true) {
                        items(list.take(MAX_ROWS_PER_CATEGORY), key = { it.path }) { item ->
                            ItemRow(item, checked = version >= 0 && group.isTicked(item), onPreview = { preview = item }) { vm.tick(group, item, it) }
                        }
                        if (list.size > MAX_ROWS_PER_CATEGORY) item {
                            Text(
                                "…and ${list.size - MAX_ROWS_PER_CATEGORY} more (included in the category tick box)",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
            }

            if (vm.storageAccess && Build.VERSION.SDK_INT >= 30) item {
                InfoCard(
                    title = "Clear all apps' caches",
                    body = "Uses Android's own built-in cache cleaner. Android asks you to confirm and " +
                        "only removes caches — never app data, logins or settings. Worth doing when space is " +
                        "short; apps open a little slower until they rebuild them.",
                    button = "Open system cache cleaner",
                ) {
                    runCatching { systemCacheClear.launch(Intent(StorageManager.ACTION_CLEAR_APP_CACHE)) }
                        .onFailure { vm.message = "Your phone doesn't offer this — use the Apps tab instead." }
                }
            }

            if (vm.storageAccess) item { AutoTidyCard(vm) }
            if (result != null && result.usage.isNotEmpty() && !vm.scanning) item { UsageCard(result.usage) }

            item { SafetyCard() }
        }

        if ((tickedCount > 0 || vm.cleaning) && !vm.scanning) {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { confirm = true },
                    enabled = !vm.cleaning,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    if (vm.cleaning) {
                        CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        val (done, total) = vm.cleanProgress
                        Text("Cleaning… $done of $total")
                    } else Text("Clean $tickedCount items (${formatBytes(tickedBytes)})")
                }
            }
        }
    }

    preview?.let { PreviewDialog(it) { preview = null } }
    if (confirmEmpty) EmptyBinDialog(vm) { confirmEmpty = false }

    if (confirm) {
        val (toTrash, direct) = selection?.groups.orEmpty().partition { it.category.useTrash }
        val trashCount = toTrash.sumOf { it.tickedCount }
        val directCount = direct.sumOf { it.tickedCount }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clean $tickedCount items?") },
            text = {
                Column {
                    if (trashCount > 0) Text(
                        "• $trashCount items (${formatBytes(toTrash.sumOf { it.tickedBytes })}) go to the " +
                            "Recycle bin. You can restore them for ${Trash.RETENTION_DAYS} days."
                    )
                    if (directCount > 0) Text(
                        "• $directCount cache files / empty folders (${formatBytes(direct.sumOf { it.tickedBytes })}) " +
                            "are removed. Android recreates thumbnails automatically."
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("Anything that changed since the scan is skipped.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { confirm = false; vm.clean() }) { Text("Clean") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ProblemCard(problem: LastExit.Problem, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            Text("SafeSweep closed by itself last time", style = MaterialTheme.typography.titleMedium)
            Text("Android says ${problem.summary}. Copy the details if you want to report it. Nothing is sent by the app.",
                style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(problem.details)) }) { Text("Copy details") }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun StorageCard(info: StorageInfo?) {
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            Text("Phone storage", style = MaterialTheme.typography.titleMedium)
            if (info == null) return@Column
            val used = info.total - info.free
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (info.total > 0) used.toFloat() / info.total else 0f },
                modifier = Modifier.fillMaxWidth().height(10.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text("${formatBytes(used)} used of ${formatBytes(info.total)} — ${formatBytes(info.free)} free")
            val freePct = if (info.total > 0) info.free * 100 / info.total else 100
            if (freePct < 10) Text(
                "Under 10% free: this genuinely slows Android down. Cleaning will help.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Memory: ${formatBytes(info.ramAvail)} available of ${formatBytes(info.ramTotal)} " +
                    "(Android manages this itself — \"RAM boosters\" make phones slower, so SafeSweep has none).",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ScanCard(vm: MainViewModel) {
    val progress = vm.scanProgress
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            if (vm.scanning) {
                Text("Scanning… ${progress.first} files checked", style = MaterialTheme.typography.titleMedium)
                Text(progress.second, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { vm.cancelScan() }) { Text("Cancel") }
            } else {
                Text("Scan for junk", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Scanning only looks. Nothing is removed until you review the results and tap Clean.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                SwitchRow("Also check photos (slower)", "Finds similar, blurry and very dark shots.",
                    vm.checkPhotos) { vm.checkPhotos = it }
                Spacer(Modifier.height(8.dp))
                Button(onClick = { vm.scan() }, enabled = !vm.cleaning, modifier = Modifier.fillMaxWidth()) {
                    Text(if (vm.result == null) "Scan now" else "Scan again")
                }
            }
        }
    }
}

@Composable
private fun CategoryHeader(
    group: Selection.Group, version: Int, onTickAll: (Boolean) -> Unit,
    expanded: Boolean, onToggleExpand: () -> Unit,
) {
    val cat = group.category
    val state = remember(group, version) {
        when {
            group.tickedCount == 0 -> ToggleableState.Off
            group.isAllTicked -> ToggleableState.On
            else -> ToggleableState.Indeterminate
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable(onClick = onToggleExpand).padding(end = 12.dp),
            ) {
                TriStateCheckbox(state = state, modifier = Modifier.semantics {
                    contentDescription = "Select all ${cat.title}"
                }, onClick = {
                    onTickAll(state != ToggleableState.On)
                })
                Column(Modifier.weight(1f)) {
                    Text(cat.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("${group.items.size} items · ${formatBytes(group.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall)
                }
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = "Show items")
            }
            Text(
                cat.description + if (cat.useTrash) " Goes to the Recycle bin." else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
private fun ItemRow(item: JunkItem, checked: Boolean, onPreview: () -> Unit, onChecked: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onChecked(!checked) }.padding(start = 8.dp, end = 8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = onChecked)
        Column(Modifier.weight(1f)) {
            Text(item.file.name + if (item.isDirectory) "/" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.file.parent.orEmpty().substringAfter("/emulated/0", item.file.parent.orEmpty()).ifEmpty { "/" },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            item.note?.let {
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        Text(formatBytes(item.size), style = MaterialTheme.typography.bodySmall)
        if (!item.isDirectory && Photos.isPicture(item.file)) {
            Spacer(Modifier.width(8.dp))
            Picture(item.file, 160, "Preview ${item.file.name}",
                Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onPreview), ContentScale.Crop)
        }
    }
    HorizontalDivider()
}

/** Loads a small copy off the main thread; shows a plain box until (or unless) it's ready. */
@Composable
private fun Picture(file: File, maxSide: Int, label: String, modifier: Modifier, scale: ContentScale) {
    val image by produceState<ImageBitmap?>(null, file.path) {
        value = withContext(Dispatchers.IO) { Photos.load(file, maxSide)?.asImageBitmap() }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant).semantics { contentDescription = label }) {
        image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = scale) }
    }
}

@Composable
private fun PreviewDialog(item: JunkItem, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(item.file.name, style = MaterialTheme.typography.titleSmall) },
        text = {
            Column {
                Picture(item.file, 800, "This one", Modifier.fillMaxWidth().height(200.dp), ContentScale.Fit)
                item.keeper?.let {
                    Spacer(Modifier.height(8.dp))
                    Text("The one that stays: ${it.file.name}", style = MaterialTheme.typography.bodySmall)
                    Picture(it.file, 800, "The one that stays", Modifier.fillMaxWidth().height(200.dp), ContentScale.Fit)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun SwitchRow(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.toggleable(on, role = Role.Switch, onValueChange = onChange),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
private fun AutoTidyCard(vm: MainViewModel) {
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            SwitchRow("Weekly tidy", "Once a week, moves clear junk to the Recycle bin: temporary files, abandoned " +
                "downloads, expired chat statuses and installers you no longer need. Never your photos or documents.",
                vm.autoTidy) { vm.changeAutoTidy(it) }
            vm.lastTidy?.let { (time, n) ->
                Text("Last run ${DateFormat.getDateInstance().format(Date(time))}: $n item(s) moved.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun UsageCard(usage: List<Pair<String, Long>>) {
    val most = usage.maxOf { it.second }
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            Text("What's using your space", style = MaterialTheme.typography.titleMedium)
            Text("Your files only. For apps, see Biggest apps on the Apps tab.", style = MaterialTheme.typography.bodySmall)
            usage.forEach { (kind, bytes) ->
                Spacer(Modifier.height(8.dp))
                Row { Text(kind, Modifier.weight(1f)); Text(formatBytes(bytes)) }
                LinearProgressIndicator(progress = { bytes.toFloat() / most }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun InfoCard(title: String, body: String, button: String, onClick: () -> Unit) {
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onClick) { Text(button) }
        }
    }
}

@Composable
private fun SafetyCard() {
    var open by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp).fillMaxWidth().clickable { open = !open }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Shield, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Why this can't break your phone", style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f))
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
            }
            if (open) {
                Spacer(Modifier.height(8.dp))
                listOf(
                    "No root. Android physically blocks normal apps from system files, so nothing that keeps your phone running can be touched.",
                    "Never touches the Android/ folder (app data, game files), with two exceptions: folders left by apps you've uninstalled, and old WhatsApp/Telegram media and expired statuses. Chats and chat backups are always off limits.",
                    "Skips hidden folders, never follows shortcuts (symlinks), never removes standard folders like DCIM or Download.",
                    "Your own files (large files, duplicates, old downloads, screenshots, photos, chat media, app leftovers) are never pre-ticked — you choose.",
                    "Everything except regenerable caches goes to a Recycle bin for ${Trash.RETENTION_DAYS} days first.",
                    "Each file is re-checked right before cleaning; if anything changed since the scan, it's skipped.",
                    "Apps are only ever uninstalled through Android's own confirmation dialog.",
                    "No internet permission: SafeSweep cannot send anything off your phone.",
                ).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
