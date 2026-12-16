$ErrorActionPreference = "Stop"
$Token = "BURAYA_TOKEN_YAPISTIR"
$Owner = "Alpeersener"
$Repo  = "StreamForgeTV"

$Headers = @{
    Authorization = "Bearer $Token"
    Accept        = "application/vnd.github+json"
    "X-GitHub-Api-Version" = "2022-11-28"
}

function Push-GitHubFile([string]$RepoPath, [string]$Content) {
    $Uri = "https://api.github.com/repos/$Owner/$Repo/contents/$RepoPath"
    $Sha = $null
    try {
        $Existing = Invoke-RestMethod -Uri $Uri -Headers $Headers -Method Get
        $Sha = $Existing.sha
    } catch {
        $Sha = $null
    }

    $Base64 = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($Content))
    $Body = @{
        message = "Fix PlaylistEngine and MainActivity via API"
        content = $Base64
        branch  = "main"
    }
    if ($Sha) { $Body.sha = $Sha }

    Invoke-RestMethod -Uri $Uri -Headers $Headers -Method Put -Body ($Body | ConvertTo-Json) -ContentType "application/json" | Out-Null
    Write-Host "Guncellendi: $RepoPath" -ForegroundColor Green
}

$PlaylistKt = @'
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
import java.util.Locale
import java.util.concurrent.TimeUnit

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
        val prefix = if (cleanHost.startsWith("http")) cleanHost else "http://$cleanHost"
        val u = user.trim()
        val p = pass.trim()
        return "$prefix/get.php?username=$u&password=$p&type=m3u_plus&output=ts"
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

    suspend fun loadXmltvEpg(sourceUrl: String): Result>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(sourceUrl.trim()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("EPG HTTP ${resp.code}")
                val stream = resp.body?.byteStream() ?: error("Bos EPG")

                val factory = XmlPullParserFactory.newInstance()
                val parser = factory.newPullParser()
                parser.setInput(stream, "UTF-8")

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
        val quote = '"'
        val marker = "$key=$quote"
        val start = line.indexOf(marker, ignoreCase = true)
        if (start < 0) return null
        val valStart = start + marker.length
        val end = line.indexOf(quote, valStart)
        return if (end > valStart) line.substring(valStart, end) else null
    }
}
'@

$MainKt = @'
package com.streamforge.tv

import android.content.Context
import android.os.Bundle
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class MainTab(val title: String) {
    LIVE("Canli TV"),
    EPG("EPG Rehberi"),
    MOVIES("Filmler"),
    SERIES("Diziler"),
    SETTINGS("Ayarlar")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { StreamForgeFullApp() }
    }
}

@Composable
fun TvCardButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xFF1E293B),
    content: @Composable ColumnScope.() -> Unit
) {
    val isFocused = remember { mutableStateOf(false) }
    Surface(
        modifier = modifier
            .onFocusChanged { isFocused.value = it.isFocused }
            .focusable()
            .clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (isFocused.value) Color(0xFF2563EB) else containerColor,
        border = if (isFocused.value) BorderStroke(2.dp, Color.White) else null
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), content = content)
    }
}

@Composable
fun StreamForgeFullApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("streamforge_tv_store", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    val byoAccepted = remember { mutableStateOf(prefs.getBoolean("byo_accepted", false)) }
    val savedM3uUrl = remember { mutableStateOf(prefs.getString("saved_m3u_url", "").orEmpty()) }
    val savedEpgUrl = remember { mutableStateOf(prefs.getString("saved_epg_url", "").orEmpty()) }
    val favoriteIds = remember { mutableStateOf(prefs.getStringSet("fav_ids", emptySet()).orEmpty()) }
    val bufferMinutes = remember { mutableStateOf(prefs.getInt("timeshift_minutes", 15)) }

    val allItems = remember { mutableStateOf<List<TvChannel>>(emptyList()) }
    val epgMap = remember { mutableStateOf>>(emptyMap()) }
    val activeTab = remember { mutableStateOf(MainTab.LIVE) }
    val selectedGroup = remember { mutableStateOf("Tumu") }
    val activeChannel = remember { mutableStateOf<TvChannel?>(null) }
    val isDrawerOpen = remember { mutableStateOf(true) }
    val isAddPlaylistOpen = remember { mutableStateOf(false) }
    val statusMessage = remember { mutableStateOf("Hazir") }
    val isLoading = remember { mutableStateOf(false) }

    val exoPlayer = remember(bufferMinutes.value) {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val dsFactory = OkHttpDataSource.Factory(okHttp).setUserAgent("StreamForgeTV/1.0 (AndroidTV)")
        val safeMins = bufferMinutes.value.coerceIn(1, 30)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, safeMins * 60_000, 1_000, 2_000)
            .build()
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .setLoadControl(loadControl)
            .build().apply { playWhenReady = true }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                statusMessage.value = "Yayin hatasi (${error.errorCodeName})"
                exoPlayer.prepare()
                exoPlayer.play()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) statusMessage.value = "Oynatiliyor"
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    fun playChannel(channel: TvChannel) {
        activeChannel.value = channel
        statusMessage.value = "Baglaniyor: ${channel.name}"
        exoPlayer.stop()
        exoPlayer.setMediaItem(MediaItem.fromUri(channel.streamUrl))
        exoPlayer.prepare()
        exoPlayer.play()
        if (channel.contentType != ContentType.LIVE) isDrawerOpen.value = false
    }

    fun loadSources(m3uUrl: String, epgUrl: String = savedEpgUrl.value) {
        if (m3uUrl.isBlank()) return
        scope.launch {
            isLoading.value = true
            statusMessage.value = "Liste indiriliyor..."
            PlaylistEngine.loadM3uFromUrl(m3uUrl)
                .onSuccess { list ->
                    allItems.value = list
                    savedM3uUrl.value = m3uUrl
                    prefs.edit().putString("saved_m3u_url", m3uUrl).apply()
                    statusMessage.value = "${list.size} icerik yuklendi"
                    isAddPlaylistOpen.value = false
                    val firstLive = list.firstOrNull { it.contentType == ContentType.LIVE } ?: list.firstOrNull()
                    if (activeChannel.value == null && firstLive != null) playChannel(firstLive)
                }
                .onFailure { err -> statusMessage.value = "Liste hatasi: ${err.message}" }

            if (epgUrl.isNotBlank()) {
                savedEpgUrl.value = epgUrl
                prefs.edit().putString("saved_epg_url", epgUrl).apply()
                PlaylistEngine.loadXmltvEpg(epgUrl).onSuccess { map -> epgMap.value = map }
            }
            isLoading.value = false
        }
    }

    LaunchedEffect(byoAccepted.value) {
        if (byoAccepted.value && savedM3uUrl.value.isNotBlank() && allItems.value.isEmpty()) {
            loadSources(savedM3uUrl.value, savedEpgUrl.value)
        } else if (byoAccepted.value && savedM3uUrl.value.isBlank()) {
            isAddPlaylistOpen.value = true
        }
    }

    if (!byoAccepted.value) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0xFF090D16)).padding(48.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.widthIn(max = 780.dp).background(Color(0xFF111827), RoundedCornerShape(16.dp)).padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text("StreamForge TV - Kullanim Bildirimi", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("StreamForge TV yalnizca bir medya oynaticidir; icinde hazir yayin bulunmaz.", fontSize = 17.sp, color = Color(0xFFE2E8F0))
                Text("Kendi M3U/M3U8, Xtream Codes ve XMLTV EPG baglantilarinizi ekleyebilirsiniz.", fontSize = 17.sp, color = Color(0xFFE2E8F0))
                Button(
                    onClick = { prefs.edit().putBoolean("byo_accepted", true).apply(); byoAccepted.value = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                ) {
                    Text("Anladim, Devam Et", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }
        return
    }

    val tabItems = remember(allItems.value, activeTab.value) {
        when (activeTab.value) {
            MainTab.LIVE, MainTab.EPG -> allItems.value.filter { it.contentType == ContentType.LIVE }
            MainTab.MOVIES -> allItems.value.filter { it.contentType == ContentType.MOVIE }
            MainTab.SERIES -> allItems.value.filter { it.contentType == ContentType.SERIES }
            MainTab.SETTINGS -> emptyList()
        }
    }
    val groups = remember(tabItems) { listOf("Tumu", "Favoriler") + tabItems.map { it.group }.distinct().sorted() }
    val filteredItems = remember(tabItems, selectedGroup.value, favoriteIds.value) {
        tabItems.filter { ch ->
            when (selectedGroup.value) {
                "Tumu" -> true
                "Favoriler" -> favoriteIds.value.contains(ch.id)
                else -> ch.group == selectedGroup.value
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (ev.key) {
                Key.Back -> when {
                    isAddPlaylistOpen.value -> { isAddPlaylistOpen.value = false; true }
                    isDrawerOpen.value && activeChannel.value != null -> { isDrawerOpen.value = false; true }
                    !isDrawerOpen.value -> { isDrawerOpen.value = true; true }
                    else -> false
                }
                Key.ChannelUp -> {
                    val idx = filteredItems.indexOfFirst { it.id == activeChannel.value?.id }
                    if (idx > 0) playChannel(filteredItems[idx - 1]); true
                }
                Key.ChannelDown -> {
                    val idx = filteredItems.indexOfFirst { it.id == activeChannel.value?.id }
                    if (idx >= 0 && idx < filteredItems.lastIndex) playChannel(filteredItems[idx + 1]); true
                }
                Key.DirectionCenter, Key.Enter -> if (!isDrawerOpen.value) { isDrawerOpen.value = true; true } else false
                else -> false
            }
        }
    ) {
        AndroidView(
            factory = { ctx -> SurfaceView(ctx).also { sv -> exoPlayer.setVideoSurfaceView(sv) } },
            modifier = Modifier.fillMaxSize()
        )

        activeChannel.value?.let { current ->
            val nowProg = remember(current, epgMap.value) {
                val now = System.currentTimeMillis()
                current.tvgId?.let { id ->
                    epgMap.value[id]?.firstOrNull { p -> p.startMillis <= now && now <= p.endMillis }?.title
                }
            }
            Row(
                modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp)
                    .background(Color(0xE60F172A), RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                Column(Modifier.widthIn(max = 310.dp)) {
                    Text(current.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(nowProg ?: "${current.group} - ${statusMessage.value}", fontSize = 13.sp, color = Color(0xFF93C5FD), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = { exoPlayer.seekTo((exoPlayer.currentPosition - 15_000L).coerceAtLeast(0L)) }) { Text("-15sn") }
                Button(onClick = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() }) { Text("Oynat/Duraklat") }
                Button(onClick = { isDrawerOpen.value = !isDrawerOpen.value }) { Text(if (isDrawerOpen.value) "Tam Ekran" else "Menu") }
            }
        }

        if (isDrawerOpen.value) {
            Column(
                modifier = Modifier.fillMaxHeight().width(if (activeTab.value == MainTab.EPG) 740.dp else 500.dp)
                    .background(Brush.horizontalGradient(listOf(Color(0xF7090D16), Color(0xEB0F172A)))).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("StreamForge TV", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                    Button(onClick = { isAddPlaylistOpen.value = true }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))) {
                        Text("+ Liste / QR Ekle", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(MainTab.values()) { tab ->
                        TvCardButton(
                            onClick = { activeTab.value = tab; selectedGroup.value = "Tumu" },
                            containerColor = if (tab == activeTab.value) Color(0xFF2563EB) else Color(0xFF1E293B)
                        ) { Text(tab.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                    }
                }

                if (activeTab.value == MainTab.SETTINGS) {
                    Column(
                        modifier = Modifier.fillMaxSize().background(Color(0xFF111827), RoundedCornerShape(12.dp)).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Timeshift Tampon Suresi", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(5, 15, 30).forEach { mins ->
                                TvCardButton(
                                    onClick = { bufferMinutes.value = mins; prefs.edit().putInt("timeshift_minutes", mins).apply() },
                                    containerColor = if (bufferMinutes.value == mins) Color(0xFF2563EB) else Color(0xFF1E293B)
                                ) { Text("$mins Dakika", color = Color.White) }
                            }
                        }
                        Text("Liste: ${savedM3uUrl.value.ifBlank { "Yok" }}", fontSize = 14.sp, color = Color(0xFF94A3B8), maxLines = 2)
                        Text("EPG: ${savedEpgUrl.value.ifBlank { "Yok" }}", fontSize = 14.sp, color = Color(0xFF94A3B8), maxLines = 2)
                        Button(onClick = { loadSources(savedM3uUrl.value, savedEpgUrl.value) }) { Text("Simdi Yenile") }
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(groups) { grp ->
                            TvCardButton(
                                onClick = { selectedGroup.value = grp },
                                containerColor = if (grp == selectedGroup.value) Color(0xFF1D4ED8) else Color(0xFF1E293B)
                            ) { Text(grp, fontSize = 13.sp, color = Color.White) }
                        }
                    }

                    if (filteredItems.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Button(onClick = { isAddPlaylistOpen.value = true }) { Text("Liste / QR Ekle") }
                        }
                    } else {
                        val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                            items(filteredItems) { ch ->
                                val isPlayingNow = ch.id == activeChannel.value?.id
                                val isFav = favoriteIds.value.contains(ch.id)
                                val programs = ch.tvgId?.let { epgMap.value[it] }.orEmpty()
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TvCardButton(
                                        onClick = { playChannel(ch) },
                                        modifier = Modifier.weight(1f),
                                        containerColor = if (isPlayingNow) Color(0xFF1D4ED8) else Color(0xFF1E293B)
                                    ) {
                                        Text(
                                            text = if (isPlayingNow) "> ${ch.name}" else ch.name,
                                            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        if (activeTab.value == MainTab.EPG && programs.isNotEmpty()) {
                                            Text(
                                                programs.take(2).joinToString(" | ") { "${timeFmt.format(Date(it.startMillis))} ${it.title}" },
                                                fontSize = 13.sp, color = Color(0xFF93C5FD), maxLines = 1, overflow = TextOverflow.Ellipsis
                                            )
                                        } else {
                                            Text(ch.group, fontSize = 12.sp, color = Color(0xFFCBD5E1), maxLines = 1)
                                        }
                                    }
                                    TvCardButton(onClick = {
                                        val updated = if (isFav) favoriteIds.value - ch.id else favoriteIds.value + ch.id
                                        favoriteIds.value = updated
                                        prefs.edit().putStringSet("fav_ids", updated).apply()
                                    }) { Text(if (isFav) "*" else "+", fontSize = 15.sp, color = Color.White) }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isAddPlaylistOpen.value) {
            PlaylistSetupModal(
                initialM3u = savedM3uUrl.value,
                initialEpg = savedEpgUrl.value,
                isLoading = isLoading.value,
                onSubmit = { m3u, epg -> loadSources(m3u, epg) },
                onClose = { isAddPlaylistOpen.value = false }
            )
        }
    }
}

@Composable
fun PlaylistSetupModal(
    initialM3u: String,
    initialEpg: String,
    isLoading: Boolean,
    onSubmit: (m3u: String, epg: String) -> Unit,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val m3uInput = remember { mutableStateOf(initialM3u) }
    val epgInput = remember { mutableStateOf(initialEpg) }
    val xtreamHost = remember { mutableStateOf("") }
    val xtreamUser = remember { mutableStateOf("") }
    val xtreamPass = remember { mutableStateOf("") }

    val qrServer = remember {
        LanQrPairingServer { receivedM3u, receivedEpg -> scope.launch { onSubmit(receivedM3u, receivedEpg) } }
    }
    val pairingUrl = remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        pairingUrl.value = qrServer.start(scope)
        onDispose { qrServer.stop() }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xEA050811)).padding(32.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier.fillMaxWidth(0.94f).background(Color(0xFF111827), RoundedCornerShape(16.dp)).padding(26.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Column(modifier = Modifier.weight(0.4f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. Telefonla QR Okut", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                pairingUrl.value?.let { url ->
                    val qrBitmap = remember(url) { LanQrPairingServer.generateQrBitmap(url) }
                    Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)))
                    Text("PIN: ${qrServer.pin}", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF60A5FA))
                    Text(url, fontSize = 13.sp, color = Color(0xFF94A3B8))
                } ?: Text("Ayni Wi-Fi agina baglanin", color = Color(0xFFFCA5A5))
            }

            Column(modifier = Modifier.weight(0.6f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. M3U + EPG veya Xtream Codes", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                OutlinedTextField(
                    value = m3uInput.value, onValueChange = { m3uInput.value = it },
                    label = { Text("M3U / M3U8 URL", color = Color(0xFF94A3B8)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
                OutlinedTextField(
                    value = epgInput.value, onValueChange = { epgInput.value = it },
                    label = { Text("XMLTV EPG URL (Istege Bagli)", color = Color(0xFF94A3B8)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
                Button(onClick = { onSubmit(m3uInput.value, epgInput.value) }, enabled = !isLoading && m3uInput.value.isNotBlank()) {
                    Text(if (isLoading) "Yukleniyor..." else "M3U & EPG Yukle", fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = xtreamHost.value, onValueChange = { xtreamHost.value = it },
                        label = { Text("Xtream Sunucu", color = Color(0xFF94A3B8)) }, singleLine = true,
                        modifier = Modifier.weight(1.4f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    OutlinedTextField(
                        value = xtreamUser.value, onValueChange = { xtreamUser.value = it },
                        label = { Text("Kullanici", color = Color(0xFF94A3B8)) }, singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    OutlinedTextField(
                        value = xtreamPass.value, onValueChange = { xtreamPass.value = it },
                        label = { Text("Sifre", color = Color(0xFF94A3B8)) }, singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { onSubmit(PlaylistEngine.buildXtreamM3uUrl(xtreamHost.value, xtreamUser.value, xtreamPass.value), epgInput.value) },
                        enabled = !isLoading && xtreamHost.value.isNotBlank() && xtreamUser.value.isNotBlank()
                    ) { Text("Xtream Baglan", fontWeight = FontWeight.Bold) }
                    Button(onClick = onClose) { Text("Kapat") }
                }
            }
        }
    }
}
'@

Push-GitHubFile "app/src/main/kotlin/com/streamforge/tv/PlaylistEngine.kt" $PlaylistKt
Push-GitHubFile "app/src/main/kotlin/com/streamforge/tv/MainActivity.kt" $MainKt
