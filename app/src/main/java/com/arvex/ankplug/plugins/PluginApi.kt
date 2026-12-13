package com.arvex.ankplug.plugins

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.arvex.ankplug.data.AnkiDbHelper

class PluginApi(
    private val context: Context,
    private val db: AnkiDbHelper,
    private val pluginId: String
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun log(message: String) {
        Log.d("AnkiPlug", "[$pluginId] $message")
    }

    fun toast(message: String) {
        mainHandler.post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun getDeckCount(): Int = db.getDecks().size

    fun getTotalCards(): Int = db.getDecks().sumOf { db.countCards(it.id) }

    fun getDueCount(): Int = db.getDecks().sumOf { db.countDue(it.id) }
}
