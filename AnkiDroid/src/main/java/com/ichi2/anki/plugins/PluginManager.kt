// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.plugins

import android.content.Context
import androidx.preference.PreferenceManager
import com.ichi2.anki.R
import com.ichi2.anki.common.time.TimeManager
import org.json.JSONObject
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/** A local, AnkiPlug-native JavaScript plugin installed from a zip package. */
data class InstalledPlugin(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val entry: String,
    val directory: File,
    val enabled: Boolean,
)

/**
 * Installs and runs small JavaScript extensions without exposing Android's Java APIs or filesystem.
 * Desktop Anki add-ons (Python/Qt) are not executable in this Android runtime.
 */
class PluginManager(context: Context) {
    private val appContext = context.applicationContext
    private val pluginsDirectory = File(appContext.filesDir, PLUGINS_DIRECTORY).apply { mkdirs() }
    private val pluginPreferences = appContext.getSharedPreferences(PLUGIN_PREFERENCES, Context.MODE_PRIVATE)
    private val defaultPreferences = PreferenceManager.getDefaultSharedPreferences(appContext)
    private val globalPluginsEnabledKey = appContext.getString(R.string.ankiplug_plugins_enabled_key)

    private val pluginContextFactory = object : ContextFactory() {
        override fun makeContext(): RhinoContext =
            super.makeContext().apply {
                // Android cannot generate Rhino bytecode; interpreter mode also enables our limits.
                setInterpretedMode(true)
                setInstructionObserverThreshold(INSTRUCTION_LIMIT)
                setMaximumInterpreterStackDepth(MAX_INTERPRETER_STACK_DEPTH)
                setClassShutter(
                    ClassShutter { className ->
                        className == PluginApi::class.java.name || className in SAFE_JAVA_TYPES
                    },
                )
            }

        override fun observeInstructionCount(
            cx: RhinoContext,
            instructionCount: Int,
        ) {
            throw IllegalStateException("Plugin exceeded the execution limit")
        }
    }

    fun isGloballyEnabled(): Boolean = defaultPreferences.getBoolean(globalPluginsEnabledKey, false)

    fun setGloballyEnabled(enabled: Boolean) {
        defaultPreferences.edit().putBoolean(globalPluginsEnabledKey, enabled).apply()
    }

    fun listPlugins(): List<InstalledPlugin> =
        pluginsDirectory.listFiles { file -> file.isDirectory && !file.name.startsWith(".") }
            .orEmpty()
            .mapNotNull { directory ->
                try {
                    val safeId = sanitizeId(directory.name)
                    if (safeId != directory.name) return@mapNotNull null
                    val manifestFile = File(directory, MANIFEST_FILE)
                    if (!manifestFile.isFile || manifestFile.length() > MAX_MANIFEST_BYTES) return@mapNotNull null
                    val manifest = JSONObject(manifestFile.readText())
                    val entry = manifest.optString("entry").ifBlank { DEFAULT_ENTRY }
                    if (manifest.optString("type").ifBlank { PLUGIN_TYPE } != PLUGIN_TYPE) return@mapNotNull null
                    val entryFile = resolveInside(directory, entry) ?: return@mapNotNull null
                    if (!entryFile.isFile || entryFile.length() > MAX_SCRIPT_BYTES) return@mapNotNull null
                    InstalledPlugin(
                        id = safeId,
                        name = manifest.optString("name").ifBlank { safeId },
                        version = manifest.optString("version").ifBlank { "1.0.0" },
                        description = manifest.optString("description"),
                        entry = entry,
                        directory = directory,
                        enabled = pluginPreferences.getBoolean(safeId, true),
                    )
                } catch (exception: Exception) {
                    Timber.w(exception, "Skipping invalid plugin in %s", directory.name)
                    null
                }
            }.sortedBy { it.name.lowercase() }

    /** Install a zip containing `manifest.json` and a JavaScript entry file. */
    fun installFromZip(zipFile: File): InstalledPlugin {
        require(zipFile.isFile) { "Plugin package could not be read" }
        require(zipFile.length() <= MAX_PACKAGE_BYTES) { "Plugin package exceeds the 50 MB limit" }

        val workDirectory = File(appContext.cacheDir, "ankiplug-install-${System.nanoTime()}").apply { mkdirs() }
        val extractedDirectory = File(workDirectory, "extracted").apply { mkdirs() }
        try {
            extractZip(zipFile, extractedDirectory)
            val manifestFile =
                extractedDirectory.walkTopDown().firstOrNull { it.isFile && it.name == MANIFEST_FILE }
                    ?: throw IllegalArgumentException("Plugin package must contain manifest.json")
            require(manifestFile.length() <= MAX_MANIFEST_BYTES) { "Plugin manifest is too large" }
            val packageRoot = manifestFile.parentFile ?: extractedDirectory
            val manifest = JSONObject(manifestFile.readText())
            val rawId = manifest.optString("id").trim()
            require(rawId.isNotBlank()) { "Plugin manifest must define an id" }
            val safeId = sanitizeId(rawId)
            val name = manifest.optString("name").trim().ifBlank { safeId }
            val version = manifest.optString("version").trim().ifBlank { "1.0.0" }
            val description = manifest.optString("description").trim()
            val entry = manifest.optString("entry").trim().ifBlank { DEFAULT_ENTRY }
            require(manifest.optString("type").ifBlank { PLUGIN_TYPE } == PLUGIN_TYPE) {
                "Only AnkiPlug JavaScript plugins can run on Android"
            }
            val entryFile =
                resolveInside(packageRoot, entry)
                    ?: throw IllegalArgumentException("Plugin entry must stay inside its package")
            require(entryFile.isFile) { "Plugin entry $entry was not found" }
            require(entryFile.length() <= MAX_SCRIPT_BYTES) { "Plugin script exceeds the 2 MB limit" }

            val normalizedManifest =
                JSONObject()
                    .put("id", safeId)
                    .put("name", name)
                    .put("version", version)
                    .put("description", description)
                    .put("entry", entry)
                    .put("type", PLUGIN_TYPE)
            val installedAt = TimeManager.time.intTimeMS()
            val targetDirectory = File(pluginsDirectory, safeId).canonicalFile
            require(targetDirectory.parentFile == pluginsDirectory.canonicalFile) { "Invalid plugin id" }
            val stagingDirectory = File(pluginsDirectory, ".stage-$safeId-${System.nanoTime()}")
            val backupDirectory = File(pluginsDirectory, ".backup-$safeId")
            var oldPackageBackedUp = false
            try {
                if (!packageRoot.copyRecursively(stagingDirectory, overwrite = false)) {
                    throw IOException("Could not stage plugin package")
                }
                File(stagingDirectory, MANIFEST_FILE).writeText(normalizedManifest.toString(2))

                if (backupDirectory.exists() && !backupDirectory.deleteRecursively()) {
                    throw IOException("Could not clear plugin backup")
                }
                if (targetDirectory.exists()) {
                    if (!targetDirectory.renameTo(backupDirectory)) {
                        throw IOException("Could not replace the existing plugin")
                    }
                    oldPackageBackedUp = true
                }
                if (!stagingDirectory.renameTo(targetDirectory)) {
                    if (oldPackageBackedUp) backupDirectory.renameTo(targetDirectory)
                    throw IOException("Could not activate the plugin package")
                }
                if (oldPackageBackedUp) backupDirectory.deleteRecursively()
                pluginPreferences.edit()
                    .putBoolean(safeId, true)
                    .putLong("installed_$safeId", installedAt)
                    .apply()
            } catch (exception: Exception) {
                if (!targetDirectory.exists() && oldPackageBackedUp) backupDirectory.renameTo(targetDirectory)
                throw exception
            } finally {
                stagingDirectory.deleteRecursively()
                if (backupDirectory.exists() && targetDirectory.exists()) backupDirectory.deleteRecursively()
            }

            return InstalledPlugin(safeId, name, version, description, entry, targetDirectory, true)
        } finally {
            workDirectory.deleteRecursively()
        }
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        val safeId = sanitizeId(pluginId)
        pluginPreferences.edit().putBoolean(safeId, enabled).apply()
    }

    fun getPluginData(pluginId: String, key: String): String? =
        PluginApi(appContext, sanitizeId(pluginId)).getData(key)

    fun uninstall(pluginId: String) {
        val safeId = sanitizeId(pluginId)
        val targetDirectory = File(pluginsDirectory, safeId).canonicalFile
        if (targetDirectory.parentFile == pluginsDirectory.canonicalFile) {
            targetDirectory.deleteRecursively()
        }
        pluginPreferences.edit().remove(safeId).remove("installed_$safeId").apply()
        PluginApi(appContext, safeId).clearData()
    }

    /** Run a hook synchronously; callers handling UI events should use [dispatchHook]. */
    fun runHook(
        hook: String,
        payload: String = "{}",
        pluginId: String? = null,
    ): Int {
        if (!isGloballyEnabled() || hook !in ALLOWED_HOOKS) return 0
        var executed = 0
        listPlugins()
            .filter { it.enabled && (pluginId == null || it.id == sanitizeId(pluginId)) }
            .forEach { plugin ->
                try {
                    val ranHook =
                        pluginContextFactory.call { rhinoContext ->
                            val scope = rhinoContext.initSafeStandardObjects()
                            scope.put(
                                "AnkiPlug",
                                scope,
                                RhinoContext.javaToJS(PluginApi(appContext, plugin.id), scope),
                            )
                            scope.put("payload", scope, payload)
                            val entryFile = resolveInside(plugin.directory, plugin.entry) ?: return@call false
                            rhinoContext.evaluateString(scope, entryFile.readText(), plugin.entry, 1, null)
                            val hooks = scope.get("hooks", scope) as? Scriptable
                            val function = hooks?.get(hook, hooks) as? Function ?: return@call false
                            function.call(rhinoContext, scope, scope, arrayOf(payload))
                            true
                        }
                    if (ranHook) executed++
                } catch (exception: Exception) {
                    Timber.w(exception, "Plugin %s hook %s failed", plugin.id, hook)
                }
            }
        return executed
    }

    /** Queue hooks off the UI thread so plugin code cannot block card rendering or review controls. */
    fun dispatchHook(
        hook: String,
        payload: String = "{}",
    ) {
        if (!isGloballyEnabled()) return
        hookExecutor.execute { runHook(hook, payload) }
    }

    private fun extractZip(zipFile: File, outputDirectory: File) {
        val rootPath = outputDirectory.canonicalPath + File.separator
        var entryCount = 0
        var extractedBytes = 0L
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                entryCount++
                if (entryCount > MAX_ARCHIVE_ENTRIES) throw IOException("Plugin contains too many files")
                if (entry.name.contains('\\')) throw IOException("Plugin package contains an invalid path")
                val target = File(outputDirectory, entry.name).canonicalFile
                if (!target.path.startsWith(rootPath)) throw IOException("Plugin package contains an unsafe path")
                if (entry.isDirectory) {
                    if (!target.mkdirs() && !target.isDirectory) throw IOException("Could not extract plugin directory")
                    continue
                }
                if (entry.size > MAX_EXTRACTED_BYTES) throw IOException("A plugin file is too large")
                val parentDirectory = target.parentFile ?: throw IOException("Invalid plugin path")
                if (!parentDirectory.mkdirs() && !parentDirectory.isDirectory) {
                    throw IOException("Could not create plugin directory")
                }
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val bytesRead = input.read(buffer)
                            if (bytesRead < 0) break
                            extractedBytes += bytesRead
                            if (extractedBytes > MAX_EXTRACTED_BYTES) {
                                throw IOException("Extracted plugin exceeds the 100 MB limit")
                            }
                            output.write(buffer, 0, bytesRead)
                        }
                    }
                }
            }
        }
    }

    private fun resolveInside(root: File, relativePath: String): File? {
        if (relativePath.isBlank() || relativePath.startsWith('/') || relativePath.contains('\\')) return null
        if (relativePath.split('/').any { it.isBlank() || it == "." || it == ".." }) return null
        return try {
            val canonicalRoot = root.canonicalFile
            val target = File(canonicalRoot, relativePath).canonicalFile
            if (target.path.startsWith(canonicalRoot.path + File.separator)) target else null
        } catch (_: IOException) {
            null
        }
    }

    private fun sanitizeId(pluginId: String): String {
        val safeId =
            pluginId.trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .take(MAX_ID_LENGTH)
                .trim { it == '.' || it == '_' || it == '-' }
        return safeId.ifBlank { "plugin-${pluginId.hashCode()}" }
    }

    private companion object {
        const val PLUGINS_DIRECTORY = "ankiplug-plugins"
        const val PLUGIN_PREFERENCES = "ankiplug_plugin_states"
        const val MANIFEST_FILE = "manifest.json"
        const val DEFAULT_ENTRY = "main.js"
        const val PLUGIN_TYPE = "ankiplug"
        const val MAX_PACKAGE_BYTES = 50L * 1024 * 1024
        const val MAX_EXTRACTED_BYTES = 100L * 1024 * 1024
        const val MAX_ARCHIVE_ENTRIES = 2_000
        const val MAX_MANIFEST_BYTES = 64 * 1024L
        const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024L
        const val MAX_ID_LENGTH = 100
        const val INSTRUCTION_LIMIT = 100_000
        const val MAX_INTERPRETER_STACK_DEPTH = 500
        val ALLOWED_HOOKS = setOf("onDeckOpen", "onCardShown", "onReview", "onTest")
        val SAFE_JAVA_TYPES =
            setOf(
                "java.lang.Object",
                "java.lang.String",
                "java.lang.Boolean",
                "java.lang.Integer",
                "java.lang.Long",
                "java.lang.Double",
                "java.lang.Number",
            )
        val hookExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "ankiplug-plugin-hooks").apply { isDaemon = true }
            }
    }
}
