package com.safesweep.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.safesweep.app.core.TipAction

/** Checks the things that really affect speed. It only advises and opens Android's own screens. */
@Composable
fun SpeedScreen(vm: MainViewModel, modifier: Modifier, onClean: () -> Unit, onApps: (filter: Int) -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(vm.usageAccess) { if (vm.usageAccess) vm.loadApps() }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            val todo = vm.tips.count { !it.ok }
            Text(
                if (vm.tips.isEmpty()) "Checking…"
                else if (todo == 0) "Nothing is holding your phone back" else "$todo thing(s) worth a look",
                style = MaterialTheme.typography.titleLarge,
            )
        }
        items(vm.tips, key = { it.title }) { tip ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp)) {
                    Icon(
                        if (tip.ok) Icons.Filled.CheckCircle else Icons.Filled.Info,
                        contentDescription = if (tip.ok) "Fine" else "Worth a look",
                        tint = if (tip.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tip.title, style = MaterialTheme.typography.titleSmall)
                        Text(tip.detail, style = MaterialTheme.typography.bodySmall)
                        val button: Pair<String, () -> Unit>? = when (tip.action) {
                            TipAction.CLEAN -> "Go to Clean" to onClean
                            TipAction.UNUSED_APPS -> "Show them" to { onApps(FILTER_UNUSED) }
                            TipAction.BACKGROUND_APPS -> "Show them" to { onApps(FILTER_BACKGROUND) }
                            TipAction.BATTERY_SAVER -> "Battery saver settings" to { ctx.openBatterySaver() }
                            TipAction.ACCESSIBILITY -> "Accessibility settings" to { ctx.openAccessibility() }
                            TipAction.NONE -> null
                        }
                        button?.let { (label, go) -> OutlinedButton(onClick = go) { Text(label) } }
                    }
                }
            }
        }
        if (!vm.usageAccess) item {
            InfoCard(
                title = "Check your apps too",
                body = "Turn on Usage access to spot unused apps and ones busy in the background. It's read-only.",
                button = "Open Usage access settings",
            ) { ctx.openUsageAccess() }
        }
    }
}
