package com.buildingscanner.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.buildingscanner.app.scan.ScanConfig
import com.buildingscanner.app.scan.ScanEngine
import com.buildingscanner.app.scan.ScanMode
import com.buildingscanner.app.scan.ScanRenderer
import com.buildingscanner.app.scan.ScanStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fewer depth frames than this is not a scan worth saving. */
private const val MIN_DEPTH_FRAMES = 10

@Composable
fun ScanScreen(config: ScanConfig, onFinished: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var askedOnce by remember { mutableStateOf(false) }
    val engine = remember(config) { ScanEngine(context, config, context.app.store, context.app.settings) }
    val status by engine.status.collectAsStateWithLifecycle()
    val glView = remember { mutableStateOf<GLSurfaceView?>(null) }

    var confirmDiscard by remember { mutableStateOf(false) }
    var showNextArea by remember { mutableStateOf(false) }
    var tooLittle by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
        askedOnce = true
        if (granted && activity != null) engine.resume(activity)
    }

    fun leave() {
        busy = "Closing…"
        scope.launch {
            withContext(Dispatchers.Default) { engine.discard() }
            onCancel()
        }
    }

    fun finish() {
        if (engine.depthFrameCount < MIN_DEPTH_FRAMES) {
            tooLittle = true
            return
        }
        busy = "Finishing…"
        scope.launch {
            try {
                val id = withContext(Dispatchers.Default) {
                    val saved = engine.finish { busy = it }
                    engine.close()
                    saved
                }
                onFinished(id)
            } catch (e: OutOfMemoryError) {
                failure = "The phone ran out of memory while building the model. Try a smaller scan, or the Light model detail in Settings."
            } catch (e: Exception) {
                failure = "The scan could not be saved: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    // Back asks before throwing the scan away; while saving it does nothing.
    BackHandler {
        if (busy == null) {
            if (status.error != null || !hasCamera) leave() else confirmDiscard = true
        }
    }

    // The screen must stay on: ARCore loses its place when the phone sleeps.
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // The camera follows the activity: on while the app is in front, off otherwise.
    DisposableEffect(lifecycleOwner, engine) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (hasCamera && activity != null) engine.resume(activity)
                    glView.value?.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    glView.value?.onPause()
                    engine.pause()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (!hasCamera) permission.launch(Manifest.permission.CAMERA)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView.value?.onPause()
            engine.close()
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF14171C))) {
        if (hasCamera) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        preserveEGLContextOnPause = true
                        setEGLContextClientVersion(2)
                        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                        setRenderer(ScanRenderer(engine) { displayRotation(ctx) })
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        glView.value = this
                    }
                },
            )
        }

        val error = status.error
        when {
            !hasCamera -> Message(
                title = "Camera access is needed",
                text = "The app builds the 3D model from what the camera sees. Nothing is recorded until you start a scan, " +
                    "and scans stay on this phone.",
                primary = if (askedOnce) "Open app settings" else "Allow camera",
                onPrimary = {
                    if (askedOnce) {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    } else {
                        permission.launch(Manifest.permission.CAMERA)
                    }
                },
                onBack = { leave() },
            )
            error != null -> Message(title = "Scanning is not possible", text = error, primary = null, onPrimary = {}, onBack = { leave() })
            else -> ScanOverlay(
                status = status,
                mode = config.mode,
                enabled = busy == null,
                onClose = { confirmDiscard = true },
                onNextArea = { showNextArea = true },
                onPause = { engine.setPaused(!status.paused) },
                onFinish = { finish() },
            )
        }

        busy?.let { message ->
            Box(Modifier.fillMaxSize().background(Color(0xCC14171C)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(message, color = Color.White)
                    Spacer(Modifier.height(6.dp))
                    Text("Keep the app open.", color = Color(0xFFB8C0CC), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard this scan?") },
            text = { Text("What you have scanned so far will be lost.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    leave()
                }) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep scanning") } },
        )
    }

    if (tooLittle) {
        AlertDialog(
            onDismissRequest = { tooLittle = false },
            title = { Text("Not enough scanned yet") },
            text = {
                Text(
                    "The phone has not measured enough depth yet. Walk slowly, stepping sideways as you look around, " +
                        "and watch the green dots cover the room. Then finish.",
                )
            },
            confirmButton = { TextButton(onClick = { tooLittle = false }) { Text("OK") } },
        )
    }

    failure?.let { message ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("The scan was not saved") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = {
                    failure = null
                    leave()
                }) { Text("Close") }
            },
        )
    }

    if (showNextArea) {
        NextAreaDialog(
            number = status.areaCount + 1,
            outdoorDefault = config.mode == ScanMode.OUTDOOR,
            onDismiss = { showNextArea = false },
            onStart = { name, outdoor ->
                showNextArea = false
                engine.nextArea(name, outdoor)
            },
        )
    }
}

@Suppress("DEPRECATION")
private fun displayRotation(context: Context): Int =
    (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation

@Composable
private fun ScanOverlay(
    status: ScanStatus,
    mode: ScanMode,
    enabled: Boolean,
    onClose: () -> Unit,
    onNextArea: () -> Unit,
    onPause: () -> Unit,
    onFinish: () -> Unit,
) {
    val scrim = Color(0xB314171C)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Surface(color = scrim, shape = CircleShape) {
                IconButton(onClick = onClose, enabled = enabled) {
                    Icon(Icons.Default.Close, contentDescription = "Discard scan", tint = Color.White)
                }
            }
            Spacer(Modifier.size(10.dp))
            Surface(color = scrim, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(10.dp).background(
                            when {
                                status.paused -> Color(0xFFFFC233)
                                !status.tracking -> Color(0xFFFF6B5E)
                                status.warning -> Color(0xFFFFC233)
                                else -> Color(0xFF4BD080)
                            },
                            CircleShape,
                        ),
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        status.message,
                        color = if (status.warning && status.tracking && !status.paused) Color(0xFFFFD166) else Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        Surface(color = scrim, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(status.areaName, color = Color.White, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${mode.label} · area ${status.areaCount} · ${status.photos} photos · ${status.surfaces} surfaces",
                            color = Color(0xFFB8C0CC),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text("${(status.fill * 100).toInt()}%", color = Color(0xFFB8C0CC), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                // How much of the memory set aside for the model is used.
                LinearProgressIndicator(progress = { status.fill.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onNextArea, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Next area") }
                    FilledTonalButton(onClick = onPause, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Text(if (status.paused) "Resume" else "Pause")
                    }
                    Button(onClick = onFinish, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Finish") }
                }
            }
        }
    }
}

@Composable
private fun Message(title: String, text: String, primary: String?, onPrimary: () -> Unit, onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF14171C)).safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(text, color = Color(0xFFB8C0CC), textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        if (primary != null) {
            Button(onClick = onPrimary) { Text(primary) }
            Spacer(Modifier.height(8.dp))
        }
        TextButton(onClick = onBack) { Text("Back") }
    }
}

@Composable
private fun NextAreaDialog(number: Int, outdoorDefault: Boolean, onDismiss: () -> Unit, onStart: (String, Boolean) -> Unit) {
    var name by remember { mutableStateOf("") }
    var outdoor by remember { mutableStateOf(outdoorDefault) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Next area") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Everything you scan from now on is filed under this name. Keep the camera running as you walk there.")
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    placeholder = { Text(if (outdoor) "Backyard" else "Kitchen") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !outdoor, onClick = { outdoor = false }, label = { Text("Indoors") })
                    FilterChip(selected = outdoor, onClick = { outdoor = true }, label = { Text("Outdoors") })
                }
            }
        },
        confirmButton = { TextButton(onClick = { onStart(name.trim().ifEmpty { "Area $number" }, outdoor) }) { Text("Start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
