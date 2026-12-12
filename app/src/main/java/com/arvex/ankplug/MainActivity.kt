package com.arvex.ankplug

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.arvex.ankplug.data.AnkiDbHelper
import com.arvex.ankplug.data.ApkgImporter
import com.arvex.ankplug.data.CardItem
import com.arvex.ankplug.data.Deck
import com.arvex.ankplug.marketplace.MarketplaceAddon
import com.arvex.ankplug.marketplace.MarketplaceClient
import com.arvex.ankplug.plugins.InstalledPlugin
import com.arvex.ankplug.plugins.PluginManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AnkiPlugTheme {
                AnkiPlugApp()
            }
        }
    }
}

@Composable
private fun AnkiPlugTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lightColorScheme(), content = content)
}

@Composable
private fun AnkiPlugApp() {
    val context = LocalContext.current
    val dbHelper = remember { AnkiDbHelper(context) }
    val pluginManager = remember { PluginManager(context) }
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Decks", "Marketplace", "Plugins", "Import")

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, label ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        label = { Text(label) },
                        icon = { Text(label.take(1)) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (selectedTab) {
                0 -> DecksScreen(dbHelper, pluginManager)
                1 -> MarketplaceScreen(pluginManager)
                2 -> PluginsScreen(pluginManager, dbHelper)
                3 -> ImportScreen(dbHelper, pluginManager)
            }
        }
    }
}

@Composable
private fun DecksScreen(db: AnkiDbHelper, plugins: PluginManager) {
    var decks by remember { mutableStateOf(db.getDecks()) }
    var newDeckName by remember { mutableStateOf("") }
    var selectedDeck by remember { mutableStateOf<Deck?>(null) }
    var mode by remember { mutableStateOf("list") }

    fun refresh() { decks = db.getDecks() }

    when (mode) {
        "study" -> {
            val deck = selectedDeck
            if (deck != null) {
                StudyScreen(deck, db, plugins, onExit = { mode = "list"; refresh() })
            }
        }
        "add" -> {
            val deck = selectedDeck
            if (deck != null) {
                AddCardScreen(deck, db, onSaved = { mode = "list"; refresh() }, onBack = { mode = "list" })
            }
        }
        else -> {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("AnkiPlug", style = MaterialTheme.typography.headlineMedium)
                Text("AnkiDroid-style flashcards with AnkiWeb marketplace plugins.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(
                        value = newDeckName,
                        onValueChange = { newDeckName = it },
                        label = { Text("New deck") },
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        if (newDeckName.isNotBlank()) {
                            db.createDeck(newDeckName)
                            newDeckName = ""
                            refresh()
                        }
                    }) { Text("Create") }
                }
                if (decks.isEmpty()) Text("No decks yet. Create one above or import an .apkg file.")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(decks) { deck ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(deck.name, style = MaterialTheme.typography.titleMedium)
                                Text("${db.countDue(deck.id)} due · ${db.countCards(deck.id)} cards")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { selectedDeck = deck; mode = "study" }) { Text("Study") }
                                    OutlinedButton(onClick = { selectedDeck = deck; mode = "add" }) { Text("Add card") }
                                    OutlinedButton(onClick = { db.deleteDeck(deck.id); refresh() }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyScreen(deck: Deck, db: AnkiDbHelper, plugins: PluginManager, onExit: () -> Unit) {
    var cards by remember { mutableStateOf(db.getDueCards(deck.id)) }
    var index by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }

    LaunchedEffect(deck.id) {
        plugins.runHook("onDeckOpen", "{\"deckId\":${deck.id}}", db)
    }
    LaunchedEffect(index, cards) {
        cards.getOrNull(index)?.let { card ->
            plugins.runHook("onCardShown", "{\"cardId\":${card.id}}", db)
        }
    }

    fun grade(card: CardItem, value: Int) {
        db.recordReview(card, value)
        plugins.runHook("onReview", "{\"cardId\":${card.id},\"grade\":$value}", db)
        cards = db.getDueCards(deck.id)
        revealed = false
        if (cards.isEmpty()) onExit() else index = 0
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(deck.name, style = MaterialTheme.typography.headlineSmall)
        if (cards.isEmpty()) {
            Text("No due cards. Nice work.")
            Button(onClick = onExit) { Text("Back") }
        } else {
            val card = cards[index]
            Text("Card ${index + 1} of ${cards.size}")
            Card(Modifier.fillMaxWidth().height(220.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(if (revealed) card.back else card.front, style = MaterialTheme.typography.headlineSmall)
                }
            }
            if (!revealed) {
                Button(onClick = { revealed = true }, modifier = Modifier.fillMaxWidth()) { Text("Show answer") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GradeButton("Again", Modifier.weight(1f)) { grade(card, 0) }
                    GradeButton("Hard", Modifier.weight(1f)) { grade(card, 1) }
                    GradeButton("Good", Modifier.weight(1f)) { grade(card, 2) }
                    GradeButton("Easy", Modifier.weight(1f)) { grade(card, 3) }
                }
            }
            OutlinedButton(onClick = onExit) { Text("Exit study") }
        }
    }
}

@Composable
private fun GradeButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}

@Composable
private fun AddCardScreen(deck: Deck, db: AnkiDbHelper, onSaved: () -> Unit, onBack: () -> Unit) {
    var front by remember { mutableStateOf("") }
    var back by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Add card to ${deck.name}", style = MaterialTheme.typography.headlineSmall)
        TextField(value = front, onValueChange = { front = it }, label = { Text("Front") }, modifier = Modifier.fillMaxWidth())
        TextField(value = back, onValueChange = { back = it }, label = { Text("Back") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            if (front.isNotBlank()) {
                db.addCard(deck.id, front, back)
                onSaved()
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Save card") }
        OutlinedButton(onClick = onBack) { Text("Back") }
    }
}

@Composable
private fun MarketplaceScreen(plugins: PluginManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var addons by remember { mutableStateOf<List<MarketplaceAddon>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var installingId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        loading = true
        error = null
        try {
            addons = MarketplaceClient.fetchAddons(query)
        } catch (e: Exception) {
            error = e.message ?: "Marketplace request failed"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { load() }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("AnkiWeb marketplace", style = MaterialTheme.typography.headlineMedium)
        Text("Browse and install add-ons from ankiweb.net/shared/addons. AnkiPlug installs packages and runs AnkiPlug JavaScript plugins.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(value = query, onValueChange = { query = it }, label = { Text("Search add-ons") }, modifier = Modifier.weight(1f))
            Button(onClick = { scope.launch { load() } }) { Text("Search") }
        }
        if (loading) CircularProgressIndicator()
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        message?.let { Text(it) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(addons) { addon ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(addon.title, style = MaterialTheme.typography.titleMedium)
                        Text("${addon.ratings} ratings · ${addon.modified} · Anki ${addon.ankiVersion}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        installingId = addon.id
                                        try {
                                            withContext(Dispatchers.IO) {
                                                plugins.installFromUrl(addon.downloadUrl, "AnkiWeb ${addon.id}: ${addon.title}")
                                            }
                                            error = null
                                            message = "Installed ${addon.title}"
                                        } catch (e: Exception) {
                                            error = e.message ?: "Install failed"
                                        } finally {
                                            installingId = null
                                        }
                                    }
                                },
                                enabled = installingId != addon.id
                            ) { Text(if (installingId == addon.id) "Installing..." else "Install") }
                            OutlinedButton(onClick = {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(addon.infoUrl)))
                            }) { Text("Info") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginsScreen(plugins: PluginManager, db: AnkiDbHelper) {
    var installed by remember { mutableStateOf<List<InstalledPlugin>>(plugins.listPlugins()) }
    var message by remember { mutableStateOf<String?>(null) }
    fun refresh() { installed = plugins.listPlugins() }

    LaunchedEffect(Unit) { refresh() }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Installed plugins", style = MaterialTheme.typography.headlineMedium)
        Text("AnkiPlug JavaScript plugins run on Android. Desktop Python add-ons are stored as desktop-only; their code is never executed. Install plugins only from sources you trust.")
        message?.let { Text(it) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(installed) { plugin ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(plugin.manifest.name, style = MaterialTheme.typography.titleMedium)
                        Text("${plugin.manifest.id} · v${plugin.manifest.version} · ${plugin.manifest.type}")
                        if (plugin.manifest.description.isNotBlank()) Text(plugin.manifest.description)
                        if (plugin.manifest.type == "ankplug") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Enabled")
                                Switch(
                                    checked = plugin.enabled,
                                    onCheckedChange = {
                                        plugins.setEnabled(plugin.manifest.id, it)
                                        refresh()
                                    }
                                )
                            }
                        } else {
                            Text("Desktop-only reference · not executable on Android")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    plugins.runHook("onTest", "{}", db, plugin.manifest.id)
                                    message = "Ran onTest for ${plugin.manifest.name}"
                                },
                                enabled = plugin.manifest.type == "ankplug" && plugin.enabled
                            ) { Text("Run test hook") }
                            OutlinedButton(onClick = {
                                plugins.uninstall(plugin.manifest.id)
                                refresh()
                            }) { Text("Uninstall") }
                        }
                    }
                }
            }
        }
        if (installed.isEmpty()) Text("No plugins installed yet. Use Marketplace or Import.")
    }
}

@Composable
private fun ImportScreen(db: AnkiDbHelper, plugins: PluginManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val apkgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                try {
                    val count = withContext(Dispatchers.IO) { ApkgImporter.importApkg(context, uri, db) }
                    status = "Imported $count cards from .apkg"
                } catch (e: Exception) {
                    status = "APKG import failed: ${e.message}"
                } finally {
                    busy = false
                }
            }
        }
    }

    val pluginPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                var tempZip: File? = null
                try {
                    val zip = withContext(Dispatchers.IO) {
                        val tmp = File(context.cacheDir, "plugin-import-${System.currentTimeMillis()}.zip")
                        try {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                tmp.outputStream().use { output ->
                                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                    var copied = 0L
                                    while (true) {
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        copied += read
                                        if (copied > 100L * 1024 * 1024) {
                                            throw IllegalArgumentException("Plugin package exceeds the 100 MB limit")
                                        }
                                        output.write(buffer, 0, read)
                                    }
                                }
                            } ?: throw IllegalArgumentException("Could not read plugin package")
                            tmp
                        } catch (e: Exception) {
                            tmp.delete()
                            throw e
                        }
                    }
                    tempZip = zip
                    val plugin = withContext(Dispatchers.IO) { plugins.installFromZip(zip, "Local file") }
                    status = "Installed plugin ${plugin.manifest.name}"
                } catch (e: Exception) {
                    status = "Plugin import failed: ${e.message}"
                } finally {
                    tempZip?.delete()
                    busy = false
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Import", style = MaterialTheme.typography.headlineMedium)
        Text("Import Anki .apkg decks or install an AnkiPlug plugin package (.zip/.ankiaddon).")
        Button(onClick = { apkgPicker.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Import .apkg deck")
        }
        OutlinedButton(onClick = { pluginPicker.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Install plugin package")
        }
        if (busy) CircularProgressIndicator()
        status?.let { Text(it) }
        Spacer(Modifier.height(8.dp))
        Text("Plugin package format: manifest.json + main.js. Hooks: onDeckOpen, onCardShown, onReview, onTest. API: AnkiPlug.log(), AnkiPlug.toast(), AnkiPlug.getDeckCount(), AnkiPlug.getTotalCards(), AnkiPlug.getDueCount().")
    }
}
