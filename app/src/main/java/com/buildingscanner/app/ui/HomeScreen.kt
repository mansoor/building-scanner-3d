package com.buildingscanner.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.buildingscanner.app.scan.ScanConfig
import com.buildingscanner.app.scan.ScanMode
import com.buildingscanner.core.math.areaText
import com.buildingscanner.core.model.ScanScene
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

fun formatDate(iso: String): String = try {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(Instant.parse(iso))
} catch (e: Exception) {
    iso
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (String) -> Unit, onNewScan: (ScanConfig) -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val scans by context.app.store.scans.collectAsStateWithLifecycle()
    var showNew by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Building Scanner 3D") },
                actions = {
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showNew = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("New scan") },
            )
        },
    ) { padding ->
        if (scans.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No scans yet", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                Text(
                    "Walk through a building with the camera to make a 3D model of it. " +
                        "The app notes walls, floors, ceilings and stairs as you go, and can find doors, windows, " +
                        "wall plugs, switches, ducts, fixtures and furniture in the photos afterwards.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(scans, key = { it.id }) { scan -> ScanCard(scan) { onOpen(scan.id) } }
            }
        }
    }

    if (showNew) {
        NewScanDialog(
            defaultName = "Scan ${scans.size + 1}",
            onDismiss = { showNew = false },
            onStart = {
                showNew = false
                onNewScan(it)
            },
        )
    }
}

@Composable
private fun ScanCard(scan: ScanScene, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp)) {
            Text(scan.name, style = MaterialTheme.typography.titleMedium)
            Text(formatDate(scan.createdAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            val parts = ArrayList<String>()
            parts.add("${scan.areas.size} area${if (scan.areas.size == 1) "" else "s"}")
            val floor = scan.stats.floorArea + scan.stats.groundArea
            if (floor > 0f) parts.add(areaText(floor))
            parts.add(if (scan.analysis == null) "items not searched yet" else "${scan.objects.size} items")
            Text(parts.joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun NewScanDialog(defaultName: String, onDismiss: () -> Unit, onStart: (ScanConfig) -> Unit) {
    var name by remember { mutableStateOf(defaultName) }
    var mode by remember { mutableStateOf(ScanMode.INDOOR) }
    var area by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New scan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("What will you scan?", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in ScanMode.entries) {
                        FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label) })
                    }
                }
                Text(
                    when (mode) {
                        ScanMode.INDOOR -> "Rooms, at the finest detail (4 cm)."
                        ScanMode.OUTDOOR -> "The outside of the building and the yard, up to 8 m away (8 cm detail)."
                        ScanMode.MIXED -> "Inside and outside in one scan (5 cm detail)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = area,
                    onValueChange = { area = it },
                    label = { Text("First area") },
                    placeholder = { Text(if (mode == ScanMode.OUTDOOR) "Front of the house" else "Living room") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Scan slowly, about one step every two seconds. Keep stepping sideways as you look around: the phone " +
                        "measures depth from the way the picture shifts, so turning on the spot gives it nothing. " +
                        "Stay 1 to 3 metres from what you scan and turn the lights on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val first = area.trim().ifEmpty { if (mode == ScanMode.OUTDOOR) "Outside" else "Area 1" }
                onStart(ScanConfig(name.trim().ifEmpty { defaultName }, mode, first))
            }) { Text("Start") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
