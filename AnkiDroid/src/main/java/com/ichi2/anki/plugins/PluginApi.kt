// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.plugins

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ichi2.anki.common.utils.android.showThemedToast
import timber.log.Timber

/** The intentionally small, JavaScript-visible API exposed to installed plugins. */
class PluginApi(
    private val context: Context,
    private val pluginId: String,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun log(message: String) {
        Timber.i("AnkiPlug plugin [%s]: %s", pluginId, message)
    }

    fun toast(message: String) {
        mainHandler.post {
            showThemedToast(context, message.take(MAX_TOAST_LENGTH), shortLength = true)
        }
    }

    private companion object {
        const val MAX_TOAST_LENGTH = 500
    }
}
