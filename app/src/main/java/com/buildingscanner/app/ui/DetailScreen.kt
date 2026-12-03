package com.buildingscanner.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.buildingscanner.app.ai.AnalysisProgress
import com.buildingscanner.app.data.ChatMessage
import com.buildingscanner.app.scan.ScanMode
import com.buildingscanner.core.math.areaText
import com.buildingscanner.core.math.fmt
import com.buildingscanner.core.math.lengthText
import com.buildingscanner.core.model.AreaKind
import com.buildingscanner.core.model.CaptureInfo
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.PlaneKind
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneObject
import com.buildingscanner.core.qa.OfflineQa
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where the viewer for computers can be downloaded. */
const val RELEASES_URL = "github.com/mansoor/building-scanner-3d/releases"

private val TABS = listOf("3D", "Items", "Ask", "Info")

private val SUGGESTIONS = listOf(
    "Describe this scan",
    "How many doors and windows are there?",
    "Where are the wall plugs and switches?",
    "What is the floor area?",
    "How high is the ceiling?",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(scanId: String, onBack: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val scans by app.store.scans.collectAsStateWithLifecycle()
    val scene = scans.firstOrNull { it.id == scanId }

    if (scene == null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Scan") },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("This scan is no longer on the phone.")
            }
        }
        return
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    val viewer = remember(scanId) { ViewerState() }
    val progressMap by app.ai.progress.collectAsStateWithLifecycle()
    val progress = progressMap[scanId]
    val hasKey = app.settings.hasApiKey

    // The conversation lives here, not in the Ask tab, so an answer still arrives after switching tabs.
    var messages by remember(scanId) { mutableStateOf(app.store.loadChat(scanId)) }
    var asking by remember { mutableStateOf<String?>(null) }

    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun ask(text: String) {
        val question = text.trim()
        if (question.isEmpty() || asking != null) return
        asking = question
        scope.launch {
            val reply = try {
                app.ai.ask(scanId, messages, question)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ChatMessage(question, "That question could not be answered (${e.message ?: e.javaClass.simpleName}).")
            }
            messages = messages + reply
            asking = null
            val toSave = messages
            withContext(Dispatchers.IO) { runCatching { app.store.saveChat(scanId, toSave) } }
        }
    }

    fun showIn3d(ids: List<String>) {
        tab = 0
        viewer.highlight(ids)
    }

    fun share(zip: Boolean) {
        if (working != null) return
        working = if (zip) "Packing the scan…" else "Preparing the model…"
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { if (zip) app.store.exportZip(scene) else app.store.exportGlb(scene) }
                shareFile(context, file, if (zip) "application/zip" else "model/gltf-binary")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = "The scan could not be shared: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                working = null
            }
        }
    }

    // The 3D view stops drawing while another tab covers it.
    LaunchedEffect(tab) {
        viewer.webView?.let { if (tab == 0) it.onResume() else it.onPause() }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(scene.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                    },
                    actions = {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Share 3D model (.glb)") }, onClick = { menuOpen = false; share(zip = false) })
                            DropdownMenuItem(text = { Text("Share whole scan (.zip)") }, onClick = { menuOpen = false; share(zip = true) })
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                enabled = progress?.running != true,
                                onClick = { menuOpen = false; renaming = true },
                            )
                            DropdownMenuItem(text = { Text("Settings") }, onClick = { menuOpen = false; onSettings() })
                            DropdownMenuItem(
                                text = { Text("Delete scan") },
                                enabled = progress?.running != true,
                                onClick = { menuOpen = false; confirmDelete = true },
                            )
                        }
                    },
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    TABS.forEachIndexed { i, title ->
                        Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            // Always present, so switching back to it is instant and "Show in 3D" has something to talk to.
            ViewerPane(scanId = scanId, version = viewerVersion(scene), viewer = viewer, modifier = Modifier.fillMaxSize())
            if (tab != 0) {
                Surface(Modifier.fillMaxSize()) {
                    when (tab) {
                        1 -> ItemsTab(
                            scene = scene,
                            progress = progress,
                            hasKey = hasKey,
                            photoLimit = app.settings.maxPhotos,
                            model = app.settings.model,
                            onAnalyze = { app.ai.analyze(scanId) },
                            onSettings = onSettings,
                            onShow = { ids, focus ->
                                tab = 0
                                if (focus) viewer.focus(ids.first()) else viewer.highlight(ids)
                            },
                        )
                        2 -> AskTab(
                            messages = messages,
                            asking = asking,
                            hasKey = hasKey,
                            onAsk = { ask(it) },
                            onShow = { showIn3d(it) },
                            onClear = {
                                messages = emptyList()
                                scope.launch(Dispatchers.IO) { runCatching { app.store.saveChat(scanId, emptyList()) } }
                            },
                        )
                        else -> InfoTab(scene = scene, onShareModel = { share(zip = false) }, onShareScan = { share(zip = true) })
                    }
                }
            }
            working?.let { message ->
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.inverseOnSurface)
                        Spacer(Modifier.width(12.dp))
                        Text(message, color = MaterialTheme.colorScheme.inverseOnSurface)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this scan?") },
            text = { Text("The 3D model, its photos and the questions you asked are removed from this phone. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onBack()
                    app.store.delete(scanId)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    if (renaming) {
        var name by remember { mutableStateOf(scene.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename scan") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        renaming = false
                        val renamed = scene.copy(name = name.trim())
                        working = "Renaming…"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { app.store.save(renamed) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                problem = "The scan could not be renamed: ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                working = null
                            }
                        }
                    },
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }

    problem?.let { message ->
        AlertDialog(
            onDismissRequest = { problem = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text("OK") } },
        )
    }
}

/** Changes whenever the saved model changes, so the 3D view knows to load it again. */
private fun viewerVersion(scene: ScanScene): Int =
    "${scene.name}|${scene.analysis?.analyzedAt}|${scene.objects.size}".hashCode()

private fun shareFile(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    context.startActivity(Intent.createChooser(send, "Share ${file.name}"))
}

// ---------------------------------------------------------------------- Items

@Composable
private fun ItemsTab(
    scene: ScanScene,
    progress: AnalysisProgress?,
    hasKey: Boolean,
    photoLimit: Int,
    model: String,
    onAnalyze: () -> Unit,
    onSettings: () -> Unit,
    onShow: (ids: List<String>, focus: Boolean) -> Unit,
) {
    val areas = remember(scene) { scene.areas.associate { it.id to it.name } }
    val groups = remember(scene) {
        scene.objects.groupBy { it.category }.entries.sortedBy { e ->
            Category.OBJECT_CATEGORIES.indexOf(e.key).let { if (it < 0) Int.MAX_VALUE else it }
        }
    }
    val surfaces = remember(scene) {
        listOf(
            PlaneKind.WALL to "Walls",
            PlaneKind.FLOOR to "Floors",
            PlaneKind.GROUND to "Outdoor ground",
            PlaneKind.CEILING to "Ceilings",
            PlaneKind.STAIR_STEP to "Stair steps",
            PlaneKind.SURFACE to "Table tops and other flat surfaces",
        ).mapNotNull { (kind, name) ->
            val list = scene.planes.filter { it.kind == kind }
            if (list.isEmpty()) null else Triple(name, list.map { it.id }, list.sumOf { it.area.toDouble() }.toFloat())
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            AnalysisCard(scene, progress, hasKey, photoLimit, model, onAnalyze, onSettings)
        }
        for ((category, list) in groups) {
            item(key = "h_$category") {
                SectionHeader("${list.size} ${OfflineQa.categoryName(category, list.size)}") {
                    onShow(list.map { it.id }, false)
                }
            }
            items(list, key = { it.id }) { o ->
                ListItem(
                    headlineContent = { Text(o.label.replaceFirstChar { it.uppercase() }) },
                    supportingContent = { Text(describe(o, areas)) },
                    modifier = Modifier.clickable { onShow(listOf(o.id), true) },
                )
            }
        }
        if (surfaces.isNotEmpty()) {
            item(key = "h_surfaces") { SectionHeader("Surfaces", onShowAll = null) }
            items(surfaces, key = { "s_" + it.first }) { (name, ids, area) ->
                ListItem(
                    headlineContent = { Text(name) },
                    supportingContent = { Text("${ids.size} found · ${areaText(area)}") },
                    modifier = Modifier.clickable { onShow(ids, false) },
                )
            }
        }
        if (groups.isEmpty() && surfaces.isEmpty()) {
            item {
                Text(
                    "Nothing was recognised in this scan. A longer, slower scan gives the app more to work with.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AnalysisCard(
    scene: ScanScene,
    progress: AnalysisProgress?,
    hasKey: Boolean,
    photoLimit: Int,
    model: String,
    onAnalyze: () -> Unit,
    onSettings: () -> Unit,
) {
    val photos = scene.keyframes.size
    val toSend = if (photoLimit in 1 until photos) photoLimit else photos
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val analysis = scene.analysis
            when {
                progress?.running == true -> {
                    Text(progress.message.ifEmpty { "Working…" }, style = MaterialTheme.typography.titleSmall)
                    if (progress.total > 0) {
                        LinearProgressIndicator(
                            progress = { progress.done.toFloat() / progress.total },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${progress.done} of ${progress.total} photos", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        "You can leave this screen; the search carries on while the app is open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                analysis == null -> {
                    Text("Find what is in the scan", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Claude looks through the scan's photos for doors, windows, gates, balconies, stairs, wall plugs, " +
                            "switches, ducts, fixtures and furniture, and the app places each one in the 3D model.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (photos == 0) {
                        Text("This scan has no photos, so there is nothing to search.", color = MaterialTheme.colorScheme.error)
                    } else if (hasKey) {
                        Text(
                            "$toSend of $photos photos will be sent to Anthropic (${modelLabel(model)}) and billed to your account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onAnalyze) { Text("Find items with Claude") }
                    } else {
                        Text(
                            "This needs an Anthropic API key.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onSettings) { Text("Add API key") }
                    }
                }
                else -> {
                    Text("${scene.objects.size} items found", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Searched ${analysis.keyframesAnalyzed} photos with ${modelLabel(analysis.model)} on ${formatDate(analysis.analyzedAt)}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (photos > 0) {
                        OutlinedButton(onClick = if (hasKey) onAnalyze else onSettings) {
                            Text(if (hasKey) "Search again" else "Add API key to search again")
                        }
                    }
                }
            }
            if (progress != null && !progress.running) {
                progress.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (progress.error == null && progress.message.isNotBlank()) {
                    Text(progress.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, onShowAll: (() -> Unit)?) {
    Column {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title.replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            )
            if (onShowAll != null) TextButton(onClick = onShowAll) { Text("Show all in 3D") }
        }
    }
}

private fun describe(o: SceneObject, areas: Map<String, String>): String {
    val parts = ArrayList<String>()
    areas[o.areaId]?.let { parts.add(it) }
    if (o.size.size >= 2 && o.size[0] > 0f && o.size[1] > 0f) parts.add("${o.size[0].fmt(2)} m wide, ${o.size[1].fmt(2)} m tall")
    for ((k, v) in o.attributes) parts.add("${k.replace('_', ' ')}: $v")
    return parts.joinToString(" · ")
}

// ---------------------------------------------------------------------- Ask

@Composable
private fun AskTab(
    messages: List<ChatMessage>,
    asking: String?,
    hasKey: Boolean,
    onAsk: (String) -> Unit,
    onShow: (List<String>) -> Unit,
    onClear: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val rows = messages.size + (if (asking != null) 1 else 0)

    LaunchedEffect(rows) {
        if (rows > 0) listState.animateScrollToItem(rows - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        if (rows == 0) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Ask about this scan", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (hasKey) {
                        "Claude answers from the scan's measurements, its list of items and, when it helps, its photos."
                    } else {
                        "Without an API key the app answers counts, places, sizes and areas from the scan itself. " +
                            "Add an Anthropic API key in Settings for free-form questions."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                for (s in SUGGESTIONS) SuggestionChip(onClick = { onAsk(s) }, label = { Text(s) })
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(messages.size) { i -> Exchange(messages[i], onShow) }
                if (asking != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            QuestionBubble(asking)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Thinking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (asking == null) {
                    item { TextButton(onClick = onClear) { Text("Clear conversation") } }
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Ask a question") },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f),
            )
            IconButton(
                enabled = asking == null && input.isNotBlank(),
                onClick = {
                    onAsk(input)
                    input = ""
                },
            ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") }
        }
    }
}

@Composable
private fun QuestionBubble(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 300.dp)) {
            Text(text, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun Exchange(message: ChatMessage, onShow: (List<String>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        QuestionBubble(message.question)
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp)) {
                Text(message.answer)
                message.note?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Claude could not be used ($it), so this is the app's own answer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (message.source == "offline") "Answered on the phone" else "Answered by ${modelLabel(message.source)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                    )
                    if (message.highlightIds.isNotEmpty()) {
                        TextButton(onClick = { onShow(message.highlightIds) }) { Text("Show in 3D") }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- Info

@Composable
private fun InfoTab(scene: ScanScene, onShareModel: () -> Unit, onShareScan: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(OfflineQa.summary(scene))
        Spacer(Modifier.height(8.dp))

        Fact("Scanned", formatDate(scene.createdAt))
        Fact("Kind of scan", ScanMode.entries.firstOrNull { it.id == scene.mode }?.label ?: scene.mode)
        if (scene.stats.floorArea > 0f) Fact("Floor area", areaText(scene.stats.floorArea))
        if (scene.stats.groundArea > 0f) Fact("Outdoor ground", areaText(scene.stats.groundArea))
        if (scene.stats.wallCount > 0) Fact("Walls", "${scene.stats.wallCount}, ${areaText(scene.stats.wallArea)} in all")
        scene.bounds?.let {
            val s = it.size
            Fact("Overall size", "${s[0].fmt(1)} × ${s[2].fmt(1)} m, ${s[1].fmt(1)} m high")
        }
        for (storey in scene.storeys) {
            val height = storey.ceilingHeight
            Fact(
                "Level ${storey.index + 1}",
                listOfNotNull(
                    if (storey.floorArea > 0f) areaText(storey.floorArea) else null,
                    if (height != null) "ceiling ${lengthText(height)}" else null,
                ).joinToString(", ").ifEmpty { "floor found" },
            )
        }

        if (scene.areas.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Areas", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            for (area in scene.areas) {
                val size = scene.stats.areaFloorAreas[area.id]
                Fact(
                    area.name,
                    (if (area.kind == AreaKind.OUTDOOR) "Outdoors" else "Indoors") + (if (size != null && size > 0f) ", ${areaText(size)}" else ""),
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Text("Files", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Fact("3D model", "%,d triangles at %s cm detail".format(scene.mesh.triangleCount, (scene.voxelSize * 100).fmt(0)))
        Fact("Photos kept", scene.keyframes.size.toString())
        if (scene.device.isNotBlank()) Fact("Phone", scene.device)
        scene.capture?.let { capture ->
            Fact(
                "Depth used",
                "%,d measurements in %d s, %d%% of their points sure enough to use".format(
                    capture.depthFrames, capture.durationSeconds, (capture.usableDepth * 100).toInt(),
                ),
            )
            if (capture.skippedFast > 0) Fact("Left out", "%,d measurements taken while the phone moved too fast".format(capture.skippedFast))
            captureAdvice(capture)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "The model is a standard .glb file that opens in any 3D program, with the list of rooms, surfaces and items inside it. " +
                "The whole scan (.zip) also holds the photos and their depth. To look at either on a computer, download the viewer page " +
                "from $RELEASES_URL and drop the file on it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            OutlinedButton(onClick = onShareModel) { Text("Share model") }
            OutlinedButton(onClick = onShareScan) { Text("Share whole scan") }
        }
    }
}

/** What to do differently next time, when the way a scan was captured explains a poor model. */
private fun captureAdvice(capture: CaptureInfo): String? {
    val all = capture.depthFrames + capture.skippedFast
    return when {
        all > 20 && capture.skippedFast * 3 > all ->
            "Much of this scan was taken while the phone moved too fast. For a better model, walk and turn more slowly."
        capture.depthFrames > 20 && capture.usableDepth < 0.15f ->
            "The phone was unsure of most of the depth in this scan. Step sideways as you scan rather than turning on the spot, " +
                "stay 1 to 3 metres from what you scan, and turn on more lights."
        else -> null
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, modifier = Modifier.width(130.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.weight(1f))
    }
}
