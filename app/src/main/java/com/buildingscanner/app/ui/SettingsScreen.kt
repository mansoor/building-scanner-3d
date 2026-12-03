package com.buildingscanner.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.buildingscanner.app.BuildConfig
import com.buildingscanner.core.ai.ClaudeScanAi

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val settings = LocalContext.current.app.settings
    var hasKey by remember { mutableStateOf(settings.hasApiKey) }
    var keyInput by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(settings.model) }
    var maxPhotos by remember { mutableIntStateOf(settings.maxPhotos) }
    var maxTriangles by remember { mutableIntStateOf(settings.maxTriangles) }
    var keepRecording by remember { mutableStateOf(settings.keepRecording) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Claude", style = MaterialTheme.typography.titleMedium)
            Text(
                "With an Anthropic API key, Claude finds doors, windows, wall plugs, switches, ducts, fixtures and " +
                    "furniture in a scan's photos, and answers free-form questions about the scan. Photos and questions " +
                    "are sent to Anthropic only when you start an analysis or ask a question. Usage is billed to your " +
                    "Anthropic account. Without a key the app still scans, measures and answers basic questions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hasKey) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("An API key is saved on this phone.", modifier = Modifier.weight(1f).padding(top = 10.dp))
                    OutlinedButton(onClick = {
                        settings.apiKey = null
                        hasKey = false
                    }) { Text("Remove") }
                }
            } else {
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text("Anthropic API key") },
                    placeholder = { Text("sk-ant-…") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = keyInput.isNotBlank(),
                    onClick = {
                        settings.apiKey = keyInput
                        keyInput = ""
                        hasKey = settings.hasApiKey
                    },
                ) { Text("Save key") }
            }

            Text("Model", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in ClaudeScanAi.MODELS) {
                    FilterChip(
                        selected = model == m,
                        onClick = {
                            model = m
                            settings.model = m
                        },
                        label = { Text(modelLabel(m)) },
                    )
                }
            }
            Text(
                "Opus is the most accurate. Sonnet and Haiku cost less per photo and are faster.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("Photos sent per analysis", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (n in listOf(20, 40, 80, 0)) {
                    FilterChip(
                        selected = maxPhotos == n,
                        onClick = {
                            maxPhotos = n
                            settings.maxPhotos = n
                        },
                        label = { Text(if (n == 0) "All" else n.toString()) },
                    )
                }
            }
            Text(
                "A scan keeps a photo every half metre or so. More photos find more small items and cost more.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("3D model detail", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, n) in listOf("Light" to 300_000, "Normal" to 600_000, "Fine" to 1_200_000)) {
                    FilterChip(
                        selected = maxTriangles == n,
                        onClick = {
                            maxTriangles = n
                            settings.maxTriangles = n
                        },
                        label = { Text(label) },
                    )
                }
            }
            Text(
                "Applies to new scans. Finer models take longer to open and may be slow to turn on older phones.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text("Keep depth recording", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(
                    checked = keepRecording,
                    onCheckedChange = {
                        keepRecording = it
                        settings.keepRecording = it
                    },
                )
            }
            Text(
                "Saves the depth measurements each new scan is built from, inside the scan. They are shared only when you share " +
                    "the whole scan (.zip), make it a few megabytes larger, and let a scan that came out badly be examined and rebuilt.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                "This application runs on Google Play Services for AR (ARCore), which is provided by Google LLC " +
                    "and governed by the Google Privacy Policy.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                "Version ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

fun modelLabel(model: String): String = when (model) {
    "claude-opus-5-5" -> "Opus 5.5"
    "claude-sonnet-5-5" -> "Sonnet 5.5"
    "claude-haiku-5-5" -> "Haiku 5.5"
    "offline" -> "Offline"
    else -> model
}
