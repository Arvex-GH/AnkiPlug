// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.plugins

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ichi2.anki.common.utils.android.showThemedToast
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber

/** The intentionally small, JavaScript-visible API exposed to installed plugins. */
class PluginApi(
    private val context: Context,
    private val pluginId: String,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dataPreferences =
        context.getSharedPreferences("$DATA_PREFERENCES_PREFIX$pluginId", Context.MODE_PRIVATE)

    fun log(message: String) {
        Timber.i("AnkiPlug plugin [%s]: %s", pluginId, message)
    }

    fun toast(message: String) {
        mainHandler.post {
            showThemedToast(context, message.take(MAX_TOAST_LENGTH), shortLength = true)
        }
    }

    /** Read a string saved by this plugin. Data is namespaced per plugin and stays on-device. */
    fun getData(key: String): String? {
        val safeKey = validateDataKey(key)
        return synchronized(storageLock) {
            val data = readData()
            if (data.has(safeKey) && !data.isNull(safeKey)) data.getString(safeKey) else null
        }
    }

    /** Save a small string for this plugin; arbitrary files and other plugins' data stay inaccessible. */
    fun setData(
        key: String,
        value: String,
    ) {
        val safeKey = validateDataKey(key)
        require(value.toByteArray(Charsets.UTF_8).size <= MAX_DATA_VALUE_BYTES) {
            "Plugin data values may not exceed 8 KB"
        }
        synchronized(storageLock) {
            val data = readData()
            require(data.has(safeKey) || data.length() < MAX_DATA_KEYS) {
                "Plugin storage may contain at most $MAX_DATA_KEYS keys"
            }
            data.put(safeKey, value)
            val encoded = data.toString()
            require(encoded.toByteArray(Charsets.UTF_8).size <= MAX_DATA_BYTES) {
                "Plugin storage may not exceed 32 KB"
            }
            dataPreferences.edit().putString(DATA_PREFERENCES_KEY, encoded).apply()
        }
    }

    /** Remove one of this plugin's saved values. */
    fun removeData(key: String) {
        val safeKey = validateDataKey(key)
        synchronized(storageLock) {
            val data = readData()
            data.remove(safeKey)
            if (data.length() == 0) {
                dataPreferences.edit().remove(DATA_PREFERENCES_KEY).apply()
            } else {
                dataPreferences.edit().putString(DATA_PREFERENCES_KEY, data.toString()).apply()
            }
        }
    }

    internal fun clearData() {
        synchronized(storageLock) {
            dataPreferences.edit().clear().apply()
        }
    }

    private fun readData(): JSONObject =
        try {
            JSONObject(dataPreferences.getString(DATA_PREFERENCES_KEY, "{}") ?: "{}")
        } catch (_: JSONException) {
            JSONObject()
        }

    private fun validateDataKey(key: String): String {
        require(key.length in 1..MAX_DATA_KEY_LENGTH && DATA_KEY_PATTERN.matches(key)) {
            "Plugin data keys must use 1–64 letters, numbers, dots, underscores, or hyphens"
        }
        return key
    }

    private companion object {
        const val MAX_TOAST_LENGTH = 500
        const val DATA_PREFERENCES_PREFIX = "ankiplug_plugin_data_"
        const val DATA_PREFERENCES_KEY = "values"
        const val MAX_DATA_KEY_LENGTH = 64
        const val MAX_DATA_KEYS = 100
        const val MAX_DATA_VALUE_BYTES = 8 * 1024
        const val MAX_DATA_BYTES = 32 * 1024
        val DATA_KEY_PATTERN = Regex("[A-Za-z0-9._-]+")
        val storageLock = Any()
    }
}
