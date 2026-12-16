package com.streamforge.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

enum class ContentType { LIVE, MOVIE, SERIES }

data class TvChannel(
    val id: String,
    val name: String,
    val group: String,
    val streamUrl: String,
    val tvgId: String? = null,
    val contentType: ContentType = ContentType.LIVE
)

data class EpgItem(
    val channelId: String,
    val title: String,
    val startMillis: Long,
    val endMillis: Long
)

object PlaylistEngine {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun buildXtreamM3uUrl(server: String, user: String, pass: String): String {
        val cleanHost = server.trim().trimEnd('/')
        val base = if (cleanHost.startsWith("http")) cleanHost else "http://$cleanHost"
        return "$base/get.php?username=${user.trim()}&password=${pass.trim()}&type=m3u_plus&output=ts"
    }

    suspend fun loadM3uFromUrl(url: String): Result<List<TvChannel>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url.trim())
                .header("User-Agent", "StreamForgeTV/1.0 (AndroidTV)")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("Bos yanit")
                val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))

                val channels = ArrayList<TvChannel>(4096)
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
                            extractAttr(line, "tvg-name") ?: "Kanal ${index + 1}"
                        }
                    } else if (!line.startsWith("#")) {
                        val chName = pendingName?.ifBlank { null } ?: "Kanal ${index + 1}"
                        index++
                        val type = classifyContent(line, pendingGroup)
                        channels.add(
                            TvChannel(
                                id = "ch_$index",
                                name = chName,
                                group = pendingGroup,
                                streamUrl = line,
                                tvgId = pendingTvgId,
                                contentType = type
                            )
                        )
                        pendingName = null
                        pendingGroup = "Genel"
                        pendingTvgId = null
                    }
                }
                if (channels.isEmpty()) error("Kanal bulunamadi")
                channels
            }
        }
    }

    suspend fun loadXmltvEpg(epgUrl: String): Result>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(epgUrl.trim()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("EPG HTTP ${resp.code}")
                val rawStream = resp.body?.byteStream() ?: error("Bos EPG")
                val inputStream = if (epgUrl.endsWith(".gz", ignoreCase = true)) {
                    GZIPInputStream(rawStream)
                } else {
                    rawStream
                }

                val factory = XmlPullParserFactory.newInstance()
                val parser = factory.newPullParser()
                parser.setInput(inputStream, "UTF-8")

                val map = HashMap<String, MutableList<EpgItem>>()
                val sdf = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
                var eventType = parser.eventType
                var curCh = ""
                var curStart = 0L
                var curEnd = 0L
                var curTitle = ""

                while (eventType != XmlPullParser.END_DOCUMENT) {
                    if (eventType == XmlPullParser.START_TAG) {
                        when (parser.name) {
                            "programme" -> {
                                curCh = parser.getAttributeValue(null, "channel").orEmpty()
                                curStart = parseXmltvDate(parser.getAttributeValue(null, "start"), sdf)
                                curEnd = parseXmltvDate(parser.getAttributeValue(null, "stop"), sdf)
                                curTitle = ""
                            }
                            "title" -> curTitle = parser.nextText().orEmpty()
                        }
                    } else if (eventType == XmlPullParser.END_TAG && parser.name == "programme") {
                        if (curCh.isNotBlank() && curTitle.isNotBlank()) {
                            map.getOrPut(curCh) { mutableListOf() }.add(
                                EpgItem(curCh, curTitle, curStart, curEnd)
                            )
                        }
                    }
                    eventType = parser.next()
                }
                map
            }
        }
    }

    private fun parseXmltvDate(raw: String?, sdf: SimpleDateFormat): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { sdf.parse(raw.trim())?.time ?: 0L }.getOrDefault(0L)
    }

    private fun classifyContent(url: String, group: String): ContentType {
        val lowerUrl = url.lowercase()
        val lowerGrp = group.lowercase()
        return when {
            lowerUrl.contains("/series/") || lowerGrp.contains("dizi") || lowerGrp.contains("series") -> ContentType.SERIES
            lowerUrl.contains("/movie/") || lowerUrl.endsWith(".mp4") || lowerUrl.endsWith(".mkv") ||
                lowerGrp.contains("film") || lowerGrp.contains("vod") || lowerGrp.contains("sinema") -> ContentType.MOVIE
            else -> ContentType.LIVE
        }
    }

    private fun extractAttr(line: String, key: String): String? {
        val marker = "$key=\""
        val start = line.indexOf(marker, ignoreCase = true)
        if (start < 0) return null
        val valStart = start + marker.length
        val end = line.indexOf('"', valStart)
        return if (end > valStart) line.substring(valStart, end) else null
    }
}