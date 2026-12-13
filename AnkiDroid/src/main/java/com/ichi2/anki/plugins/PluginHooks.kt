// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.plugins

import android.content.Context

/** Entry points used by the reviewer to asynchronously dispatch plugin lifecycle hooks. */
object PluginHooks {
    fun dispatch(
        context: Context,
        hook: String,
        payload: String = "{}",
    ) {
        PluginManager(context.applicationContext).dispatchHook(hook, payload)
    }
}
