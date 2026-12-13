package com.arvex.ankplug.marketplace

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.URLEncoder

data class MarketplaceAddon(
    val id: String,
    val title: String,
    val ratings: Int,
    val modified: String,
    val ankiVersion: String,
    val infoUrl: String,
    val downloadUrl: String
)

object MarketplaceClient {
    suspend fun fetchAddons(query: String): List<MarketplaceAddon> = withContext(Dispatchers.IO) {
        val base = "https://ankiweb.net/shared/addons"
        val url = if (query.isBlank()) base else "$base?search=${URLEncoder.encode(query, "UTF-8")}"
        val doc = Jsoup.connect(url)
            .userAgent("AnkiPlug/1.0 Android")
            .timeout(20_000)
            .get()

        doc.select("a[href^='/shared/info/']").mapNotNull { link ->
            val href = link.attr("href")
            val id = href.substringAfterLast("/").trim()
            if (id.toLongOrNull() == null || link.text().isBlank()) return@mapNotNull null
            val row = link.closest("tr") ?: link.parent()
            val cells = row?.select("td").orEmpty()
            MarketplaceAddon(
                id = id,
                title = link.text().trim(),
                ratings = cells.getOrNull(1)?.text()?.toIntOrNull() ?: 0,
                modified = cells.getOrNull(2)?.text().orEmpty(),
                ankiVersion = cells.getOrNull(3)?.text().orEmpty(),
                infoUrl = "https://ankiweb.net$href",
                downloadUrl = "https://ankiweb.net/shared/download/$id"
            )
        }.distinctBy { it.id }.take(100)
    }
}
