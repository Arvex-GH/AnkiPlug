// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.plugins

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ichi2.anki.R
import com.ichi2.compose.theme.AnkiDroidTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PluginManagerActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pluginManager = PluginManager(applicationContext)
        setContent {
            AnkiDroidTheme {
                PluginManagerScreen(pluginManager, onBack = { finish() })
            }
        }
    }
}

@Composable
private fun PluginManagerScreen(
    pluginManager: PluginManager,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var plugins by remember { mutableStateOf(pluginManager.listPlugins()) }
    var pluginsGloballyEnabled by remember { mutableStateOf(pluginManager.isGloballyEnabled()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    fun refreshPlugins() {
        plugins = pluginManager.listPlugins()
    }

    val packagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                var temporaryPackage: File? = null
                try {
                    val copiedPackage =
                        withContext(Dispatchers.IO) {
                            val temporaryFile = File(context.cacheDir, "ankiplug-import-${System.nanoTime()}.zip")
                            try {
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    temporaryFile.outputStream().use { output ->
                                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                        var copiedBytes = 0L
                                        while (true) {
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            copiedBytes += read
                                            require(copiedBytes <= MAX_PLUGIN_PACKAGE_BYTES) {
                                                "Plugin package exceeds the 50 MB limit"
                                            }
                                            output.write(buffer, 0, read)
                                        }
                                    }
                                } ?: throw IllegalArgumentException("Could not read selected package")
                                temporaryFile
                            } catch (exception: Exception) {
                                temporaryFile.delete()
                                throw exception
                            }
                        }
                    temporaryPackage = copiedPackage
                    val installed = withContext(Dispatchers.IO) { pluginManager.installFromZip(copiedPackage) }
                    status = context.getString(R.string.plugin_manager_status_installed, installed.name)
                    refreshPlugins()
                } catch (exception: Exception) {
                    status = context.getString(
                        R.string.plugin_manager_status_import_failed,
                        exception.message ?: "Unsupported plugin package",
                    )
                } finally {
                    temporaryPackage?.delete()
                    busy = false
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.previewer_back)) }
            Text(stringResource(R.string.plugin_manager_title), style = MaterialTheme.typography.headlineSmall)
        }

        Card(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.plugin_manager_enable_global), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.plugin_manager_global_summary), style = MaterialTheme.typography.bodyMedium)
                }
                Switch(
                    checked = pluginsGloballyEnabled,
                    onCheckedChange = { enabled ->
                        pluginManager.setGloballyEnabled(enabled)
                        pluginsGloballyEnabled = enabled
                    },
                )
            }
        }

        Text(stringResource(R.string.plugin_manager_install_info), style = MaterialTheme.typography.bodyMedium)
        Button(
            onClick = { packagePicker.launch(arrayOf("*/*")) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (busy) {
                    stringResource(R.string.plugin_manager_installing)
                } else {
                    stringResource(R.string.plugin_manager_install)
                },
            )
        }
        status?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.primary)
        }
        if (plugins.isEmpty()) {
            Text(stringResource(R.string.plugin_manager_empty), style = MaterialTheme.typography.bodyMedium)
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(plugins, key = { it.id }) { plugin ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(plugin.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(
                                R.string.plugin_manager_plugin_description,
                                plugin.id,
                                plugin.version,
                                plugin.description.ifBlank { plugin.entry },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        pluginManager.getPluginData(plugin.id, "summary")
                            ?.takeIf { it.isNotBlank() }
                            ?.let { summary ->
                                Text(
                                    summary.take(160),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        pluginManager.getPluginData(plugin.id, "progress")
                            ?.toFloatOrNull()
                            ?.let { progress ->
                                LinearProgressIndicator(
                                    progress = { progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.tertiary,
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.plugin_manager_enabled), modifier = Modifier.weight(1f))
                            Switch(
                                checked = plugin.enabled,
                                onCheckedChange = { enabled ->
                                    pluginManager.setPluginEnabled(plugin.id, enabled)
                                    refreshPlugins()
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        try {
                                            val executed = withContext(Dispatchers.IO) {
                                                pluginManager.runHook("onTest", "{}", plugin.id)
                                            }
                                            status =
                                                if (executed > 0) {
                                                    context.getString(R.string.plugin_manager_status_ran_test, plugin.name)
                                                } else {
                                                    context.getString(R.string.plugin_manager_status_missing_test, plugin.name)
                                                }
                                        } catch (exception: Exception) {
                                            status = context.getString(
                                                R.string.plugin_manager_status_test_failed,
                                                exception.message ?: plugin.name,
                                            )
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                                enabled = pluginsGloballyEnabled && plugin.enabled && !busy,
                            ) {
                                Text(stringResource(R.string.plugin_manager_run_test))
                            }
                            OutlinedButton(
                                onClick = {
                                    pluginManager.uninstall(plugin.id)
                                    status = context.getString(R.string.plugin_manager_status_uninstalled, plugin.name)
                                    refreshPlugins()
                                },
                                enabled = !busy,
                            ) {
                                Text(stringResource(R.string.plugin_manager_uninstall))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}

private const val MAX_PLUGIN_PACKAGE_BYTES = 50L * 1024 * 1024
