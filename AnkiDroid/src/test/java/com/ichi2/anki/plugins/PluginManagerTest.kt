// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.plugins

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.EmptyApplicationCategory
import com.ichi2.anki.R
import com.ichi2.testutils.EmptyApplication
import kotlin.test.assertFailsWith
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@Config(application = EmptyApplication::class)
@Category(EmptyApplicationCategory::class)
class PluginManagerTest {
    private lateinit var context: Context
    private lateinit var pluginManager: PluginManager
    private lateinit var pluginsDirectory: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        pluginsDirectory = File(context.filesDir, PLUGINS_DIRECTORY)
        pluginsDirectory.deleteRecursively()
        context.getSharedPreferences(PLUGIN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .remove(context.getString(R.string.ankiplug_plugins_enabled_key))
            .commit()
        pluginManager = PluginManager(context)
    }

    @After
    fun tearDown() {
        pluginsDirectory.deleteRecursively()
        context.getSharedPreferences(PLUGIN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .remove(context.getString(R.string.ankiplug_plugins_enabled_key))
            .commit()
    }

    @Test
    fun `installs a JavaScript zip and rejects invalid manifest entry paths`() {
        val validPackage = createPluginZip()
        try {
            val installed = pluginManager.installFromZip(validPackage)
            assertEquals("com.example.test", installed.id)
            assertEquals("Test Plugin", installed.name)
            assertTrue(installed.directory.isDirectory)
            assertEquals(installed.id, pluginManager.listPlugins().single().id)
        } finally {
            validPackage.delete()
        }

        val invalidEntryPackage = createPluginZip(manifestEntry = "../outside.js")
        try {
            assertFailsWith<IllegalArgumentException> {
                pluginManager.installFromZip(invalidEntryPackage)
            }
        } finally {
            invalidEntryPackage.delete()
        }
    }

    @Test
    fun `rejects zip entries that escape the extraction directory`() {
        val escapedName = "ankiplug-escape-${System.nanoTime()}.txt"
        val packageFile = createPluginZip(extraEntries = mapOf("../../$escapedName" to "must not be written"))
        try {
            assertFailsWith<IOException> {
                pluginManager.installFromZip(packageFile)
            }
            assertFalse(File(context.cacheDir, escapedName).exists())
            assertTrue(pluginManager.listPlugins().isEmpty())
        } finally {
            packageFile.delete()
            File(context.cacheDir, escapedName).delete()
        }
    }

    @Test
    fun `persists isolated plugin data and removes it on uninstall`() {
        val firstPackage =
            createPluginZip(
                id = "com.example.storage",
                script =
                    """var hooks = { onTest: function() {
                        var count = Number(AnkiPlug.getData("count") || "0") + 1;
                        AnkiPlug.setData("count", String(count));
                        AnkiPlug.setData("summary", "Level " + count);
                    } };""",
            )
        val secondPackage = createPluginZip(id = "com.example.other-storage")
        try {
            val firstPlugin = pluginManager.installFromZip(firstPackage)
            pluginManager.setGloballyEnabled(true)

            assertEquals(1, pluginManager.runHook("onTest", pluginId = firstPlugin.id))
            assertEquals("1", pluginManager.getPluginData(firstPlugin.id, "count"))
            assertEquals(1, pluginManager.runHook("onTest", pluginId = firstPlugin.id))
            assertEquals("2", pluginManager.getPluginData(firstPlugin.id, "count"))

            val secondPlugin = pluginManager.installFromZip(secondPackage)
            assertNull(pluginManager.getPluginData(secondPlugin.id, "count"))

            pluginManager.uninstall(firstPlugin.id)
            assertNull(pluginManager.getPluginData(firstPlugin.id, "count"))
        } finally {
            firstPackage.delete()
            secondPackage.delete()
        }
    }

    @Test
    fun `Study Trail tracks reviews through the Rhino plugin API`() {
        val packageFile =
            createPluginZip(
                id = "com.arvex.study-trail",
                script = readStudyTrailScript(),
            )
        try {
            val installed = pluginManager.installFromZip(packageFile)
            pluginManager.setGloballyEnabled(true)
            assertEquals(1, pluginManager.runHook("onTest", pluginId = installed.id))

            val ratings = listOf("AGAIN", "HARD", "GOOD", "EASY")
            for (reviewNumber in 1..20) {
                val rating = ratings[(reviewNumber - 1) % ratings.size]
                val payload = """{"cardId":"$reviewNumber","rating":"$rating"}"""
                assertEquals(1, pluginManager.runHook("onReview", payload, installed.id))
            }

            val state = JSONObject(pluginManager.getPluginData(installed.id, "state") ?: error("Missing plugin state"))
            assertEquals(20, state.getInt("todayReviews"))
            assertEquals(20, state.getInt("totalReviews"))
            assertEquals(192, state.getInt("totalXp"))
            assertEquals("1", pluginManager.getPluginData(installed.id, "progress"))
            assertTrue(pluginManager.getPluginData(installed.id, "summary").orEmpty().contains("20/20 today"))
        } finally {
            pluginManager.uninstall("com.arvex.study-trail")
            packageFile.delete()
        }
    }

    @Test
    fun `limits plugin storage keys and value size`() {
        val api = PluginApi(context, "com.example.limits")

        assertFailsWith<IllegalArgumentException> { api.setData("../state", "value") }
        assertFailsWith<IllegalArgumentException> { api.setData("large", "x".repeat(8 * 1024 + 1)) }

        api.setData("temporary", "value")
        assertEquals("value", api.getData("temporary"))
        api.removeData("temporary")
        assertNull(api.getData("temporary"))
    }

    @Test
    fun `enforces the Rhino instruction limit`() {
        val packageFile =
            createPluginZip(
                script = "var hooks = { onTest: function() { for (var i = 0; i < 1000000; i++) {} } };",
            )
        try {
            val installed = pluginManager.installFromZip(packageFile)
            pluginManager.setGloballyEnabled(true)

            // The hook is aborted at the configured instruction budget; one million iterations
            // would otherwise finish and be counted as an executed hook.
            assertEquals(0, pluginManager.runHook("onTest", pluginId = installed.id))
        } finally {
            packageFile.delete()
        }
    }

    @Test
    fun `dispatches allowed hooks asynchronously`() {
        val packageFile =
            createPluginZip(
                id = "com.example.dispatch",
                script = "var hooks = { onTest: function() { AnkiPlug.log('hook-dispatched'); } };",
            )
        val dispatched = CountDownLatch(1)
        val captureTree =
            object : Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) {
                    if (message.contains("hook-dispatched")) dispatched.countDown()
                }
            }
        try {
            pluginManager.installFromZip(packageFile)
            pluginManager.setGloballyEnabled(true)
            Timber.plant(captureTree)

            PluginHooks.dispatch(context, "onTest")

            assertTrue("onTest was not dispatched", dispatched.await(5, TimeUnit.SECONDS))
        } finally {
            Timber.uproot(captureTree)
            packageFile.delete()
        }
    }

    @Test
    fun `global and per-plugin switches control execution and uninstall`() {
        val packageFile = createPluginZip()
        try {
            val installed = pluginManager.installFromZip(packageFile)

            assertFalse(pluginManager.isGloballyEnabled())
            assertEquals(0, pluginManager.runHook("onTest", pluginId = installed.id))

            pluginManager.setGloballyEnabled(true)
            assertTrue(pluginManager.isGloballyEnabled())
            assertEquals(1, pluginManager.runHook("onTest", pluginId = installed.id))

            pluginManager.setPluginEnabled(installed.id, false)
            assertFalse(pluginManager.listPlugins().single().enabled)
            assertEquals(0, pluginManager.runHook("onTest", pluginId = installed.id))

            pluginManager.setPluginEnabled(installed.id, true)
            assertEquals(1, pluginManager.runHook("onTest", pluginId = installed.id))

            pluginManager.uninstall(installed.id)
            assertTrue(pluginManager.listPlugins().isEmpty())
            assertEquals(0, pluginManager.runHook("onTest", pluginId = installed.id))
        } finally {
            packageFile.delete()
        }
    }

    private fun readStudyTrailScript(): String {
        var directory = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (true) {
            val sourceFile = File(directory, "plugins/study-trail/main.js")
            if (sourceFile.isFile) return sourceFile.readText()
            directory = directory.parentFile ?: error("Could not find plugins/study-trail/main.js")
        }
    }

    private fun createPluginZip(
        id: String = "com.example.test",
        script: String = "var hooks = { onTest: function() { AnkiPlug.log('test-ran'); } };",
        entryName: String = DEFAULT_ENTRY,
        manifestEntry: String = entryName,
        extraEntries: Map<String, String> = emptyMap(),
    ): File {
        val packageFile = File(context.cacheDir, "ankiplug-test-${System.nanoTime()}.zip")
        val manifest =
            """{"id":"$id","name":"Test Plugin","version":"1.0.0","description":"Test package","entry":"$manifestEntry","type":"ankiplug"}"""
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            zip.writeEntry(MANIFEST_FILE, manifest)
            zip.writeEntry(entryName, script)
            extraEntries.forEach { (name, content) -> zip.writeEntry(name, content) }
        }
        return packageFile
    }

    private fun ZipOutputStream.writeEntry(
        name: String,
        content: String,
    ) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private companion object {
        const val PLUGINS_DIRECTORY = "ankiplug-plugins"
        const val PLUGIN_PREFERENCES = "ankiplug_plugin_states"
        const val MANIFEST_FILE = "manifest.json"
        const val DEFAULT_ENTRY = "main.js"
    }
}
