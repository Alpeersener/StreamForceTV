package com.streamforge.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class TvChannel(
    val id: String,
    val name: String,
    val group: String,
    val streamUrl: String,
    val tvgId: String? = null,
    val isFavorite: Boolean = false
)

object PlaylistEngine {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun buildXtreamM3uUrl(server: String, user: String, pass: String): String {
        val cleanHost = server.trim().trimEnd('/')
        val base = if (cleanHost.startsWith("http")) cleanHost else "http://"
        return "/get.php?username=&password=&type=m3u_plus&output=ts"
    }

    suspend fun loadM3uFromUrl(url: String): Result<List<TvChannel>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url.trim())
                .header("User-Agent", "StreamForgeTV/1.0 (AndroidTV)")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Sunucu hatası: HTTP ")
                val body = resp.body ?: error("Boş çalma listesi yanıtı")
                val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))

                val channels = ArrayList<TvChannel>(2048)
                var pendingName: String? = null
                var pendingGroup = "Genel"
                var pendingTvgId: String? = null
                var index = 0

                reader.forEachLine { raw ->
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#EXTM3U")) return@forEachLine

                    if (line.startsWith("#EXTINF:")) {
                        pendingGroup = extractAttr(line, "group-title")?.ifBlank { null } ?: "Genel"
                        pendingTvgId = extractAttr(line, "tvg-id")?.ifBlank { null }
                        val commaIdx = line.lastIndexOf(',')
                        pendingName = if (commaIdx >= 0 && commaIdx < line.lastIndex) {
                            line.substring(commaIdx + 1).trim()
                        } else {
                            extractAttr(line, "tvg-name") ?: "Kanal "
                        }
                    } else if (!line.startsWith("#")) {
                        val chName = pendingName?.ifBlank { null } ?: "Kanal "
                        index++
                        channels.add(
                            TvChannel(
                                id = "ch_",
                                name = chName,
                                group = pendingGroup,
                                streamUrl = line,
                                tvgId = pendingTvgId
                            )
                        )
                        pendingName = null
                        pendingGroup = "Genel"
                        pendingTvgId = null
                    }
                }
                if (channels.isEmpty()) error("Listede oynatılabilir kanal bulunamadı")
                channels
            }
        }
    }

    private fun extractAttr(line: String, key: String): String? {
        val marker = "=\""
        val start = line.indexOf(marker, ignoreCase = true)
        if (start < 0) return null
        val valStart = start + marker.length
        val end = line.indexOf('"', valStart)
        return if (end > valStart) line.substring(valStart, end) else null
    }
}
