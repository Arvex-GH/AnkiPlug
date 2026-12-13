package com.arvex.ankplug.plugins

import android.content.Context
import android.util.Log
import com.arvex.ankplug.data.AnkiDbHelper
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val entry: String,
    val type: String,
    val permissions: List<String>,
    val source: String
)

data class InstalledPlugin(
    val manifest: PluginManifest,
    val dir: File,
    val enabled: Boolean,
    val installedAt: Long
)

class PluginManager(private val context: Context) {
    private companion object {
        const val MAX_DOWNLOAD_BYTES = 50L * 1024 * 1024
        const val MAX_PACKAGE_BYTES = 100L * 1024 * 1024
        const val MAX_EXTRACTED_BYTES = 200L * 1024 * 1024
        const val MAX_ARCHIVE_ENTRIES = 5_000
        const val INSTRUCTION_LIMIT = 100_000
    }

    private val prefs = context.getSharedPreferences("ankplug_plugins", Context.MODE_PRIVATE)
    private val pluginsDir = File(context.filesDir, "plugins").apply { mkdirs() }

    private val pluginContextFactory = object : ContextFactory() {
        override fun makeContext(): RhinoContext = super.makeContext().apply {
            optimizationLevel = -1
            setInstructionObserverThreshold(INSTRUCTION_LIMIT)
            setMaximumInterpreterStackDepth(1_000)
            setClassShutter(ClassShutter { className ->
                className == PluginApi::class.java.name ||
                    className in setOf(
                        "java.lang.Object",
                        "java.lang.String",
                        "java.lang.Boolean",
                        "java.lang.Integer",
                        "java.lang.Long",
                        "java.lang.Double",
                        "java.lang.Number"
                    )
            })
        }

        override fun observeInstructionCount(cx: RhinoContext, instructionCount: Int) {
            throw IllegalStateException("Plugin exceeded its execution limit")
        }
    }

    fun listPlugins(): List<InstalledPlugin> {
        if (!pluginsDir.exists()) return emptyList()
        return pluginsDir.listFiles { file -> file.isDirectory }?.mapNotNull { dir ->
            val manifestFile = File(dir, "manifest.json")
            if (!manifestFile.isFile) return@mapNotNull null
            try {
                val parsed = parseManifest(manifestFile.readText(), dir.name)
                // The directory name was sanitized at install time; never trust an id read from disk
                // when forming paths or preference keys.
                val id = sanitizeId(dir.name)
                if (id != dir.name) return@mapNotNull null
                val manifest = parsed.copy(id = id)
                InstalledPlugin(
                    manifest = manifest,
                    dir = dir,
                    enabled = prefs.getBoolean(id, true),
                    installedAt = prefs.getLong("installed_$id", dir.lastModified())
                )
            } catch (e: Exception) {
                Log.w("AnkiPlug", "Skipping broken plugin in ${dir.name}", e)
                null
            }
        }.orEmpty().sortedBy { it.manifest.name.lowercase() }
    }

    fun installFromUrl(url: String, source: String): InstalledPlugin {
        val requestedUrl = URL(url)
        require(requestedUrl.protocol.equals("https", ignoreCase = true)) { "Plugin downloads must use HTTPS" }
        require(requestedUrl.host.equals("ankiweb.net", ignoreCase = true) ||
            requestedUrl.host.endsWith(".ankiweb.net", ignoreCase = true)) {
            "Only AnkiWeb download links are supported"
        }

        val tmp = File(context.cacheDir, "plugin-${System.nanoTime()}.zip")
        var connection: HttpURLConnection? = null
        try {
            val http = requestedUrl.openConnection() as HttpURLConnection
            connection = http
            http.connectTimeout = 20_000
            http.readTimeout = 30_000
            http.instanceFollowRedirects = true
            http.setRequestProperty("User-Agent", "AnkiPlug/1.0 Android")
            val code = http.responseCode
            if (code !in 200..299) throw IOException("AnkiWeb returned HTTP $code")
            val finalUrl = http.url
            require(finalUrl.protocol.equals("https", ignoreCase = true) &&
                (finalUrl.host.equals("ankiweb.net", ignoreCase = true) ||
                    finalUrl.host.endsWith(".ankiweb.net", ignoreCase = true))) {
                "AnkiWeb redirected to an unsupported download host"
            }
            if (http.contentLengthLong > MAX_DOWNLOAD_BYTES) {
                throw IOException("Plugin download exceeds the 50 MB limit")
            }
            http.inputStream.use { input ->
                tmp.outputStream().use { output -> copyLimited(input, output, MAX_DOWNLOAD_BYTES) }
            }
            return installFromZip(tmp, source)
        } finally {
            connection?.disconnect()
            tmp.delete()
        }
    }

    fun installFromZip(zipFile: File, source: String): InstalledPlugin {
        require(zipFile.isFile) { "Plugin package could not be read" }
        require(zipFile.length() <= MAX_PACKAGE_BYTES) { "Plugin package exceeds the 100 MB limit" }
        val work = File(context.cacheDir, "plugin-install-${System.nanoTime()}").apply { mkdirs() }
        try {
            val extracted = File(work, "extracted").apply { mkdirs() }
            unzip(zipFile, extracted)

            val files = extracted.walkTopDown().filter { it.isFile }.toList()
            if (files.isEmpty()) throw IllegalArgumentException("Plugin package is empty")
            val manifestFile = files.firstOrNull { it.name == "manifest.json" }
            val metadataFile = files.firstOrNull { it.name == "meta.json" }
            val packageMetadata = manifestFile ?: metadataFile
            val packageRoot = packageMetadata?.parentFile ?: extracted

            val parsed = when {
                manifestFile != null -> parseManifest(manifestFile.readText(), source)
                metadataFile != null -> parseManifest(metadataFile.readText(), source, isDesktopMetadata = true)
                else -> desktopFallback(zipFile, source)
            }
            val safeId = sanitizeId(parsed.id)
            val manifest = parsed.copy(id = safeId)

            if (manifest.type == "ankplug") {
                val entryFile = resolveInside(packageRoot, manifest.entry)
                    ?: throw IllegalArgumentException("Plugin entry must be a relative path inside the package")
                if (!entryFile.isFile) throw IllegalArgumentException("Plugin entry ${manifest.entry} was not found")
            }

            val target = File(pluginsDir, safeId).canonicalFile
            val root = pluginsDir.canonicalFile
            require(target.parentFile == root) { "Invalid plugin id" }
            if (target.exists() && !target.deleteRecursively()) {
                throw IOException("Could not replace the existing plugin")
            }
            try {
                if (!packageRoot.copyRecursively(target, overwrite = true)) {
                    throw IOException("Could not install plugin files")
                }
                writeManifest(File(target, "manifest.json"), manifest)
                val installedAt = System.currentTimeMillis()
                prefs.edit()
                    .putBoolean(safeId, true)
                    .putLong("installed_$safeId", installedAt)
                    .apply()
                return InstalledPlugin(manifest, target, true, installedAt)
            } catch (e: Exception) {
                target.deleteRecursively()
                throw e
            }
        } finally {
            work.deleteRecursively()
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val safeId = sanitizeId(id)
        prefs.edit().putBoolean(safeId, enabled).apply()
    }

    fun uninstall(id: String) {
        val safeId = sanitizeId(id)
        File(pluginsDir, safeId).deleteRecursively()
        prefs.edit().remove(safeId).remove("installed_$safeId").apply()
    }

    fun runHook(
        hook: String,
        payload: String = "{}",
        db: AnkiDbHelper,
        pluginId: String? = null
    ) {
        listPlugins()
            .filter { it.enabled && it.manifest.type == "ankplug" }
            .filter { pluginId == null || it.manifest.id == sanitizeId(pluginId) }
            .forEach { plugin ->
                val entry = resolveInside(plugin.dir, plugin.manifest.entry)
                if (entry == null || !entry.isFile) return@forEach
                try {
                    pluginContextFactory.call { cx ->
                        val scope = cx.initStandardObjects()
                        val api = PluginApi(context, db, plugin.manifest.id)
                        scope.put("AnkiPlug", scope, RhinoContext.javaToJS(api, scope))
                        scope.put("payload", scope, payload)
                        cx.evaluateString(scope, entry.readText(), plugin.manifest.entry, 1, null)
                        val hooks = scope.get("hooks", scope) as? Scriptable
                        val function = hooks?.get(hook, hooks) as? Function
                        function?.call(cx, scope, scope, arrayOf(payload))
                    }
                } catch (e: Exception) {
                    Log.w("AnkiPlug", "Plugin ${plugin.manifest.id} hook $hook failed", e)
                }
            }
    }

    private fun parseManifest(
        text: String,
        fallbackSource: String,
        isDesktopMetadata: Boolean = false
    ): PluginManifest {
        val json = JSONObject(text)
        val declaredType = json.optString("type")
        val isDesktop = isDesktopMetadata || declaredType == "desktop" || json.has("package") || json.has("mod")
        val source = json.optString("source").ifBlank { fallbackSource }
        return if (isDesktop) {
            PluginManifest(
                id = sanitizeId(json.optString("package").ifBlank {
                    sourceAnkiWebId(source)?.let { "ankiweb-$it" }
                        ?: json.optString("mod").ifBlank { "desktop-${source.hashCode()}" }
                }),
                name = json.optString("name").ifBlank { "Desktop add-on" },
                version = json.optString("version").ifBlank { json.optString("human_version") },
                author = json.optString("author"),
                description = "Anki desktop add-on. Stored for reference; Python add-ons do not run on Android.",
                entry = "__init__.py",
                type = "desktop",
                permissions = emptyList(),
                source = source
            )
        } else {
            val permissionArray = json.optJSONArray("permissions")
            PluginManifest(
                id = sanitizeId(json.optString("id").ifBlank { "plugin-${source.hashCode()}" }),
                name = json.optString("name").ifBlank { "AnkiPlug plugin" },
                version = json.optString("version").ifBlank { "1.0.0" },
                author = json.optString("author"),
                description = json.optString("description"),
                entry = json.optString("entry").ifBlank { "main.js" },
                type = "ankplug",
                permissions = permissionArray?.let { values ->
                    List(values.length()) { values.optString(it) }
                }.orEmpty(),
                source = source
            )
        }
    }

    private fun desktopFallback(zipFile: File, source: String): PluginManifest {
        val displayName = Regex("^AnkiWeb \\d+: (.+)$").find(source)?.groupValues?.get(1)
            ?: source.takeIf { it.isNotBlank() && !it.equals("Local file", true) }
            ?: zipFile.nameWithoutExtension.ifBlank { "Desktop add-on" }
        val id = sourceAnkiWebId(source)?.let { "ankiweb-$it" } ?: "desktop-${sha256(zipFile).take(16)}"
        return PluginManifest(
            id = id,
            name = displayName,
            version = "",
            author = "",
            description = "Desktop add-on package. Stored for reference; Python add-ons do not run on Android.",
            entry = "__init__.py",
            type = "desktop",
            permissions = emptyList(),
            source = source
        )
    }

    private fun sourceAnkiWebId(source: String): String? =
        Regex("^AnkiWeb (\\d+)").find(source)?.groupValues?.get(1)

    private fun writeManifest(file: File, manifest: PluginManifest) {
        val permissions = JSONArray().apply { manifest.permissions.forEach { put(it) } }
        val json = JSONObject()
            .put("id", manifest.id)
            .put("name", manifest.name)
            .put("version", manifest.version)
            .put("author", manifest.author)
            .put("description", manifest.description)
            .put("entry", manifest.entry)
            .put("type", manifest.type)
            .put("permissions", permissions)
            .put("source", manifest.source)
        file.writeText(json.toString(2))
    }

    private fun sanitizeId(id: String): String {
        val sanitized = id.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(100)
            .trim { it == '.' || it == '_' || it == '-' }
        return sanitized.ifBlank { "plugin-${id.hashCode()}" }
    }

    private fun resolveInside(root: File, relativePath: String): File? {
        if (relativePath.isBlank() || relativePath.startsWith('/') || relativePath.contains('\\')) return null
        val segments = relativePath.split('/')
        if (segments.any { it.isBlank() || it == "." || it == ".." }) return null
        return try {
            val canonicalRoot = root.canonicalFile
            val target = File(canonicalRoot, relativePath).canonicalFile
            if (target.path.startsWith(canonicalRoot.path + File.separator)) target else null
        } catch (_: IOException) {
            null
        }
    }

    private fun unzip(zipFile: File, out: File) {
        ZipFile(zipFile).use { zip ->
            val rootPath = out.canonicalFile.path
            var entryCount = 0
            var extractedBytes = 0L
            zip.entries().asSequence().forEach { entry ->
                entryCount++
                if (entryCount > MAX_ARCHIVE_ENTRIES) throw IOException("Plugin package contains too many files")
                if (entry.name.contains('\\')) throw IOException("Invalid package path")
                val target = File(out, entry.name).canonicalFile
                if (!target.path.startsWith(rootPath + File.separator)) {
                    throw IOException("Plugin package contains an unsafe path")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    if (entry.size > MAX_EXTRACTED_BYTES) throw IOException("Plugin file is too large")
                    target.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                extractedBytes += read
                                if (extractedBytes > MAX_EXTRACTED_BYTES) {
                                    throw IOException("Extracted plugin package exceeds the 200 MB limit")
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun copyLimited(input: java.io.InputStream, output: java.io.OutputStream, limit: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            copied += read
            if (copied > limit) throw IOException("Plugin download exceeds the 50 MB limit")
            output.write(buffer, 0, read)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}
