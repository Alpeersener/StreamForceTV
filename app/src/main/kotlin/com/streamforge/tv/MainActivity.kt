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
import androidx.compose.foundation.layout.*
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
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
    var isFocused by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (isFocused) Color(0xFF2563EB) else containerColor,
        border = if (isFocused) BorderStroke(2.dp, Color.White) else null
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), content = content)
    }
}

@Composable
fun StreamForgeFullApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("streamforge_tv_store", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var byoAccepted by remember { mutableStateOf(prefs.getBoolean("byo_accepted", false)) }
    var savedM3uUrl by remember { mutableStateOf(prefs.getString("saved_m3u_url", "").orEmpty()) }
    var savedEpgUrl by remember { mutableStateOf(prefs.getString("saved_epg_url", "").orEmpty()) }
    var favoriteIds by remember { mutableStateOf(prefs.getStringSet("fav_ids", emptySet()).orEmpty()) }
    var bufferMinutes by remember { mutableIntStateOf(prefs.getInt("timeshift_minutes", 15)) }

    var allItems by remember { mutableStateOf<List<TvChannel>>(emptyList()) }
    var epgMap by remember { mutableStateOf>>(emptyMap()) }
    var activeTab by remember { mutableStateOf(MainTab.LIVE) }
    var selectedGroup by remember { mutableStateOf("Tumu") }
    var activeChannel by remember { mutableStateOf<TvChannel?>(null) }
    var isDrawerOpen by remember { mutableStateOf(true) }
    var isAddPlaylistOpen by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("Hazir") }
    var isLoading by remember { mutableStateOf(false) }

    val exoPlayer = remember(bufferMinutes) {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val dsFactory = OkHttpDataSource.Factory(okHttp).setUserAgent("StreamForgeTV/1.0 (AndroidTV)")
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, (bufferMinutes.coerceIn(1, 30) * 60_000), 1_000, 2_000)
            .build()
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .setLoadControl(loadControl)
            .build().apply { playWhenReady = true }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                statusMessage = "Yayin hatasi (${error.errorCodeName})"
                exoPlayer.prepare()
                exoPlayer.play()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) statusMessage = "Oynatiliyor"
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    fun playChannel(channel: TvChannel) {
        activeChannel = channel
        statusMessage = "Baglaniyor: ${channel.name}"
        exoPlayer.stop()
        exoPlayer.setMediaItem(MediaItem.fromUri(channel.streamUrl))
        exoPlayer.prepare()
        exoPlayer.play()
        if (channel.contentType != ContentType.LIVE) isDrawerOpen = false
    }

    fun loadSources(m3uUrl: String, epgUrl: String = savedEpgUrl) {
        if (m3uUrl.isBlank()) return
        scope.launch {
            isLoading = true
            statusMessage = "Liste indiriliyor..."
            PlaylistEngine.loadM3uFromUrl(m3uUrl)
                .onSuccess { list ->
                    allItems = list
                    savedM3uUrl = m3uUrl
                    prefs.edit().putString("saved_m3u_url", m3uUrl).apply()
                    statusMessage = "${list.size} icerik yuklendi"
                    isAddPlaylistOpen = false
                    val firstLive = list.firstOrNull { it.contentType == ContentType.LIVE } ?: list.firstOrNull()
                    if (activeChannel == null && firstLive != null) playChannel(firstLive)
                }
                .onFailure { err -> statusMessage = "Liste hatasi: ${err.message}" }

            if (epgUrl.isNotBlank()) {
                savedEpgUrl = epgUrl
                prefs.edit().putString("saved_epg_url", epgUrl).apply()
                PlaylistEngine.loadXmltvEpg(epgUrl).onSuccess { map -> epgMap = map }
            }
            isLoading = false
        }
    }

    LaunchedEffect(byoAccepted) {
        if (byoAccepted && savedM3uUrl.isNotBlank() && allItems.isEmpty()) loadSources(savedM3uUrl, savedEpgUrl)
        else if (byoAccepted && savedM3uUrl.isBlank()) isAddPlaylistOpen = true
    }

    if (!byoAccepted) {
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
                    onClick = { prefs.edit().putBoolean("byo_accepted", true).apply(); byoAccepted = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                ) {
                    Text("Anladim, Devam Et", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }
        return
    }

    val tabItems = remember(allItems, activeTab) {
        when (activeTab) {
            MainTab.LIVE, MainTab.EPG -> allItems.filter { it.contentType == ContentType.LIVE }
            MainTab.MOVIES -> allItems.filter { it.contentType == ContentType.MOVIE }
            MainTab.SERIES -> allItems.filter { it.contentType == ContentType.SERIES }
            MainTab.SETTINGS -> emptyList()
        }
    }
    val groups = remember(tabItems) { listOf("Tumu", "Favoriler") + tabItems.map { it.group }.distinct().sorted() }
    val filteredItems = remember(tabItems, selectedGroup, favoriteIds) {
        tabItems.filter { ch ->
            when (selectedGroup) {
                "Tumu" -> true
                "Favoriler" -> favoriteIds.contains(ch.id)
                else -> ch.group == selectedGroup
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (ev.key) {
                Key.Back -> when {
                    isAddPlaylistOpen -> { isAddPlaylistOpen = false; true }
                    isDrawerOpen && activeChannel != null -> { isDrawerOpen = false; true }
                    !isDrawerOpen -> { isDrawerOpen = true; true }
                    else -> false
                }
                Key.ChannelUp -> {
                    val idx = filteredItems.indexOfFirst { it.id == activeChannel?.id }
                    if (idx > 0) playChannel(filteredItems[idx - 1]); true
                }
                Key.ChannelDown -> {
                    val idx = filteredItems.indexOfFirst { it.id == activeChannel?.id }
                    if (idx >= 0 && idx < filteredItems.lastIndex) playChannel(filteredItems[idx + 1]); true
                }
                Key.DirectionCenter, Key.Enter -> if (!isDrawerOpen) { isDrawerOpen = true; true } else false
                else -> false
            }
        }
    ) {
        AndroidView(
            factory = { ctx -> SurfaceView(ctx).also { sv -> exoPlayer.setVideoSurfaceView(sv) } },
            modifier = Modifier.fillMaxSize()
        )

        activeChannel?.let { current ->
            val nowProg = remember(current, epgMap) {
                val now = System.currentTimeMillis()
                current.tvgId?.let { id -> epgMap[id]?.firstOrNull { now in it.startMillis..it.endMillis }?.title }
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
                    Text(nowProg ?: "${current.group} - $statusMessage", fontSize = 13.sp, color = Color(0xFF93C5FD), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = { exoPlayer.seekTo((exoPlayer.currentPosition - 15_000L).coerceAtLeast(0L)) }) { Text("-15sn") }
                Button(onClick = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() }) { Text("Oynat/Duraklat") }
                Button(onClick = { isDrawerOpen = !isDrawerOpen }) { Text(if (isDrawerOpen) "Tam Ekran" else "Menu") }
            }
        }

        if (isDrawerOpen) {
            Column(
                modifier = Modifier.fillMaxHeight().width(if (activeTab == MainTab.EPG) 740.dp else 500.dp)
                    .background(Brush.horizontalGradient(listOf(Color(0xF7090D16), Color(0xEB0F172A)))).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("StreamForge TV", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                    Button(onClick = { isAddPlaylistOpen = true }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))) {
                        Text("+ Liste / QR Ekle", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(MainTab.entries, key = { it.name }) { tab ->
                        TvCardButton(
                            onClick = { activeTab = tab; selectedGroup = "Tumu" },
                            containerColor = if (tab == activeTab) Color(0xFF2563EB) else Color(0xFF1E293B)
                        ) { Text(tab.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                    }
                }

                if (activeTab == MainTab.SETTINGS) {
                    Column(
                        modifier = Modifier.fillMaxSize().background(Color(0xFF111827), RoundedCornerShape(12.dp)).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Timeshift Tampon Suresi", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(5, 15, 30).forEach { mins ->
                                TvCardButton(
                                    onClick = { bufferMinutes = mins; prefs.edit().putInt("timeshift_minutes", mins).apply() },
                                    containerColor = if (bufferMinutes == mins) Color(0xFF2563EB) else Color(0xFF1E293B)
                                ) { Text("$mins Dakika", color = Color.White) }
                            }
                        }
                        Text("Liste: ${savedM3uUrl.ifBlank { "Yok" }}", fontSize = 14.sp, color = Color(0xFF94A3B8), maxLines = 2)
                        Text("EPG: ${savedEpgUrl.ifBlank { "Yok" }}", fontSize = 14.sp, color = Color(0xFF94A3B8), maxLines = 2)
                        Button(onClick = { loadSources(savedM3uUrl, savedEpgUrl) }) { Text("Simdi Yenile") }
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(groups, key = { it }) { grp ->
                            TvCardButton(
                                onClick = { selectedGroup = grp },
                                containerColor = if (grp == selectedGroup) Color(0xFF1D4ED8) else Color(0xFF1E293B)
                            ) { Text(grp, fontSize = 13.sp, color = Color.White) }
                        }
                    }

                    if (filteredItems.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Button(onClick = { isAddPlaylistOpen = true }) { Text("Liste / QR Ekle") }
                        }
                    } else {
                        val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                            items(filteredItems, key = { it.id }) { ch ->
                                val isPlayingNow = ch.id == activeChannel?.id
                                val isFav = favoriteIds.contains(ch.id)
                                val programs = ch.tvgId?.let { epgMap[it] }.orEmpty()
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
                                        if (activeTab == MainTab.EPG && programs.isNotEmpty()) {
                                            Text(
                                                programs.take(2).joinToString(" | ") { "${timeFmt.format(Date(it.startMillis))} ${it.title}" },
                                                fontSize = 13.sp, color = Color(0xFF93C5FD), maxLines = 1, overflow = TextOverflow.Ellipsis
                                            )
                                        } else {
                                            Text(ch.group, fontSize = 12.sp, color = Color(0xFFCBD5E1), maxLines = 1)
                                        }
                                    }
                                    TvCardButton(onClick = {
                                        val updated = if (isFav) favoriteIds - ch.id else favoriteIds + ch.id
                                        favoriteIds = updated
                                        prefs.edit().putStringSet("fav_ids", updated).apply()
                                    }) { Text(if (isFav) "*" else "+", fontSize = 15.sp, color = Color.White) }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isAddPlaylistOpen) {
            PlaylistSetupModal(
                initialM3u = savedM3uUrl,
                initialEpg = savedEpgUrl,
                isLoading = isLoading,
                onSubmit = { m3u, epg -> loadSources(m3u, epg) },
                onClose = { isAddPlaylistOpen = false }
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
    var m3uInput by remember { mutableStateOf(initialM3u) }
    var epgInput by remember { mutableStateOf(initialEpg) }
    var xtreamHost by remember { mutableStateOf("") }
    var xtreamUser by remember { mutableStateOf("") }
    var xtreamPass by remember { mutableStateOf("") }

    val qrServer = remember {
        LanQrPairingServer { receivedM3u, receivedEpg -> scope.launch { onSubmit(receivedM3u, receivedEpg) } }
    }
    var pairingUrl by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        pairingUrl = qrServer.start(scope)
        onDispose { qrServer.stop() }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xEA050811)).padding(32.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier.fillMaxWidth(0.94f).background(Color(0xFF111827), RoundedCornerShape(16.dp)).padding(26.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Column(modifier = Modifier.weight(0.4f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. Telefonla QR Okut", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                pairingUrl?.let { url ->
                    val qrBitmap = remember(url) { LanQrPairingServer.generateQrBitmap(url) }
                    Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)))
                    Text("PIN: ${qrServer.pin}", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF60A5FA))
                    Text(url, fontSize = 13.sp, color = Color(0xFF94A3B8))
                } ?: Text("Ayni Wi-Fi agina baglanin", color = Color(0xFFFCA5A5))
            }

            Column(modifier = Modifier.weight(0.6f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. M3U + EPG veya Xtream Codes", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                OutlinedTextField(
                    value = m3uInput, onValueChange = { m3uInput = it },
                    label = { Text("M3U / M3U8 URL", color = Color(0xFF94A3B8)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
                OutlinedTextField(
                    value = epgInput, onValueChange = { epgInput = it },
                    label = { Text("XMLTV EPG URL (Istege Bagli)", color = Color(0xFF94A3B8)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
                Button(onClick = { onSubmit(m3uInput, epgInput) }, enabled = !isLoading && m3uInput.isNotBlank()) {
                    Text(if (isLoading) "Yukleniyor..." else "M3U & EPG Yukle", fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = xtreamHost, onValueChange = { xtreamHost = it },
                        label = { Text("Xtream Sunucu", color = Color(0xFF94A3B8)) }, singleLine = true,
                        modifier = Modifier.weight(1.4f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    OutlinedTextField(
                        value = xtreamUser, onValueChange = { xtreamUser = it },
                        label = { Text("Kullanici", color = Color(0xFF94A3B8)) }, singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    OutlinedTextField(
                        value = xtreamPass, onValueChange = { xtreamPass = it },
                        label = { Text("Sifre", color = Color(0xFF94A3B8)) }, singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { onSubmit(PlaylistEngine.buildXtreamM3uUrl(xtreamHost, xtreamUser, xtreamPass), epgInput) },
                        enabled = !isLoading && xtreamHost.isNotBlank() && xtreamUser.isNotBlank()
                    ) { Text("Xtream Baglan", fontWeight = FontWeight.Bold) }
                    Button(onClick = onClose) { Text("Kapat") }
                }
            }
        }
    }
}