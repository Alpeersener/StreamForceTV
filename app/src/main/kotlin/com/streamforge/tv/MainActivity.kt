package com.streamforge.tv

import android.content.Context
import android.os.Bundle
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.tv.material3.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            StreamForgeFullApp()
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun StreamForgeFullApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("streamforge_tv_store", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var byoAccepted by remember { mutableStateOf(prefs.getBoolean("byo_accepted", false)) }
    var savedM3uUrl by remember { mutableStateOf(prefs.getString("saved_m3u_url", "").orEmpty()) }
    var favoriteIds by remember { mutableStateOf(prefs.getStringSet("fav_ids", emptySet()).orEmpty()) }

    var channels by remember { mutableStateOf<List<TvChannel>>(emptyList()) }
    var selectedGroup by remember { mutableStateOf("Tümü") }
    var searchQuery by remember { mutableStateOf("") }
    var activeChannel by remember { mutableStateOf<TvChannel?>(null) }
    var isDrawerOpen by remember { mutableStateOf(true) }
    var isAddPlaylistOpen by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("Hazır — Çalma listesi eklemek için 'Liste / QR Ekle' seçin") }
    var isLoading by remember { mutableStateOf(false) }

    // Düşük gecikmeli zapping + geniş geri sarma tamponlu ExoPlayer
    val exoPlayer = remember {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val dsFactory = OkHttpDataSource.Factory(okHttp)
            .setUserAgent("StreamForgeTV/1.0 (AndroidTV)")
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 120_000, 1_000, 2_000)
            .build()
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .setLoadControl(loadControl)
            .build().apply {
                playWhenReady = true
            }
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                statusMessage = "Yayın hatası () — Tekrar deneniyor..."
                exoPlayer.prepare()
                exoPlayer.play()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    statusMessage = "Canlı Yayın Aktif"
                }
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
        statusMessage = "Bağlanıyor: ..."
        exoPlayer.stop()
        exoPlayer.setMediaItem(MediaItem.fromUri(channel.streamUrl))
        exoPlayer.prepare()
        exoPlayer.play()
    }

    fun loadPlaylist(url: String) {
        if (url.isBlank()) return
        scope.launch {
            isLoading = true
            statusMessage = "Çalma listesi indiriliyor..."
            PlaylistEngine.loadM3uFromUrl(url)
                .onSuccess { list ->
                    channels = list
                    savedM3uUrl = url
                    prefs.edit().putString("saved_m3u_url", url).apply()
                    statusMessage = " kanal yüklendi"
                    isAddPlaylistOpen = false
                    if (activeChannel == null && list.isNotEmpty()) {
                        playChannel(list.first())
                    }
                }
                .onFailure { err ->
                    statusMessage = "Liste hatası: "
                }
            isLoading = false
        }
    }

    // Açılışta kayıtlı liste varsa otomatik yükle
    LaunchedEffect(byoAccepted) {
        if (byoAccepted && savedM3uUrl.isNotBlank() && channels.isEmpty()) {
            loadPlaylist(savedM3uUrl)
        } else if (byoAccepted && savedM3uUrl.isBlank()) {
            isAddPlaylistOpen = true
        }
    }

    // 1. İLK AÇILIŞ BYO YASAL ONAY EKRANI
    if (!byoAccepted) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0xFF090D16)).padding(48.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.widthIn(max = 780.dp).background(Color(0xFF111827), RoundedCornerShape(16.dp)).padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text("StreamForge TV — Hoş Geldiniz", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("• StreamForge TV yalnızca bir medya oynatıcıdır; içinde hazır kanal veya yayın bulunmaz.", fontSize = 17.sp, color = Color(0xFFE2E8F0))
                Text("• Kendi M3U/M3U8 veya Xtream Codes listenizi URL ile ya da telefonunuzdan QR kod okutarak ekleyebilirsiniz.", fontSize = 17.sp, color = Color(0xFFE2E8F0))
                Button(onClick = {
                    prefs.edit().putBoolean("byo_accepted", true).apply()
                    byoAccepted = true
                }) {
                    Text("Anladım, Devam Et", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    val groups = remember(channels) {
        listOf("Tümü", "Favoriler") + channels.map { it.group }.distinct().sorted()
    }

    val filteredChannels = remember(channels, selectedGroup, searchQuery, favoriteIds) {
        channels.filter { ch ->
            val matchGroup = when (selectedGroup) {
                "Tümü" -> true
                "Favoriler" -> favoriteIds.contains(ch.id)
                else -> ch.group == selectedGroup
            }
            val matchSearch = searchQuery.isBlank() || ch.name.contains(searchQuery, ignoreCase = true)
            matchGroup && matchSearch
        }
    }

    // 2. ANA CANLI TV + KANAL LİSTESİ + KONTROL ARAYÜZÜ
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.Back -> {
                        when {
                            isAddPlaylistOpen -> { isAddPlaylistOpen = false; true }
                            isDrawerOpen && activeChannel != null -> { isDrawerOpen = false; true }
                            !isDrawerOpen -> { isDrawerOpen = true; true }
                            else -> false
                        }
                    }
                    Key.ChannelUp -> {
                        val idx = filteredChannels.indexOfFirst { it.id == activeChannel?.id }
                        if (idx > 0) playChannel(filteredChannels[idx - 1])
                        true
                    }
                    Key.ChannelDown -> {
                        val idx = filteredChannels.indexOfFirst { it.id == activeChannel?.id }
                        if (idx >= 0 && idx < filteredChannels.lastIndex) playChannel(filteredChannels[idx + 1])
                        true
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        if (!isDrawerOpen) { isDrawerOpen = true; true } else false
                    }
                    else -> false
                }
            }
    ) {
        // Tam Ekran Video Yüzeyi
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).also { sv -> exoPlayer.setVideoSurfaceView(sv) }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Alt Oynatıcı Durum & Geri Sarma Çubuğu
        activeChannel?.let { current ->
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(28.dp)
                    .background(Color(0xE60F172A), RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                Column(Modifier.widthIn(max = 320.dp)) {
                    Text(current.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(" • ", fontSize = 14.sp, color = Color(0xFF94A3B8), maxLines = 1)
                }
                Button(onClick = {
                    val target = (exoPlayer.currentPosition - 15_000L).coerceAtLeast(0L)
                    exoPlayer.seekTo(target)
                }) {
                    Text("⏪ -15sn", fontSize = 14.sp)
                }
                Button(onClick = {
                    if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                }) {
                    Text("⏯", fontSize = 16.sp)
                }
                Button(onClick = { isDrawerOpen = !isDrawerOpen }) {
                    Text(if (isDrawerOpen) "Tam Ekran" else "Kanallar", fontSize = 14.sp)
                }
            }
        }

        // Sol Kanal Listesi & Kategori Çekmecesi
        if (isDrawerOpen) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(460.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xF5090D16), Color(0xE60F172A))
                        )
                    )
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("StreamForge TV", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                    Button(onClick = { isAddPlaylistOpen = true }) {
                        Text("+ Liste / QR Ekle", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Text(statusMessage, fontSize = 13.sp, color = Color(0xFF93C5FD), maxLines = 1)

                // Kategori Sekmeleri
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(groups, key = { it }) { grp ->
                        val selected = grp == selectedGroup
                        Button(
                            onClick = { selectedGroup = grp },
                            colors = ButtonDefaults.colors(
                                containerColor = if (selected) Color(0xFF2563EB) else Color(0xFF1E293B),
                                focusedContainerColor = Color(0xFF3B82F6)
                            )
                        ) {
                            Text(grp, fontSize = 14.sp)
                        }
                    }
                }

                // Sanallaştırılmış Kanal Listesi
                if (filteredChannels.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Henüz kanal yüklenmedi", fontSize = 18.sp, color = Color(0xFF94A3B8))
                            Button(onClick = { isAddPlaylistOpen = true }) {
                                Text("M3U / Xtream veya QR ile Liste Ekle")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(filteredChannels, key = { it.id }) { ch ->
                            val isPlayingNow = ch.id == activeChannel?.id
                            val isFav = favoriteIds.contains(ch.id)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { playChannel(ch) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.colors(
                                        containerColor = if (isPlayingNow) Color(0xFF1D4ED8) else Color(0xFF1E293B),
                                        focusedContainerColor = Color(0xFF2563EB)
                                    )
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                        Text(ch.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(ch.group, fontSize = 12.sp, color = Color(0xFFCBD5E1), maxLines = 1)
                                    }
                                }
                                OutlinedButton(onClick = {
                                    val updated = if (isFav) favoriteIds - ch.id else favoriteIds + ch.id
                                    favoriteIds = updated
                                    prefs.edit().putStringSet("fav_ids", updated).apply()
                                }) {
                                    Text(if (isFav) "★" else "☆", fontSize = 16.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. M3U / XTREAM / TELEFON QR KOD İLE LİSTE EKLEME PENCERESİ
        if (isAddPlaylistOpen) {
            PlaylistSetupModal(
                initialUrl = savedM3uUrl,
                isLoading = isLoading,
                onLoadM3u = { loadPlaylist(it) },
                onClose = { isAddPlaylistOpen = false }
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PlaylistSetupModal(
    initialUrl: String,
    isLoading: Boolean,
    onLoadM3u: (String) -> Unit,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var m3uInput by remember { mutableStateOf(initialUrl) }
    var xtreamHost by remember { mutableStateOf("") }
    var xtreamUser by remember { mutableStateOf("") }
    var xtreamPass by remember { mutableStateOf("") }

    val qrServer = remember {
        LanQrPairingServer { _, receivedUrl ->
            scope.launch { onLoadM3u(receivedUrl) }
        }
    }
    var pairingUrl by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        pairingUrl = qrServer.start(scope)
        onDispose { qrServer.stop() }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xE6050811)).padding(36.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .background(Color(0xFF111827), RoundedCornerShape(16.dp))
                .padding(28.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            // SOL: QR Kod ile Telefondan Kolay Gönderim
            Column(
                modifier = Modifier.weight(0.42f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("1. Telefonla QR Okut (En Kolay)", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                pairingUrl?.let { url ->
                    val qrBitmap = remember(url) { LanQrPairingServer.generateQrBitmap(url) }
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "QR",
                        modifier = Modifier.size(190.dp).clip(RoundedCornerShape(12.dp))
                    )
                    Text("PIN: ", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF60A5FA))
                    Text(url, fontSize = 13.sp, color = Color(0xFF94A3B8))
                } ?: Text("Aynı Wi-Fi ağına bağlanın", color = Color(0xFFFCA5A5))
            }

            // SAĞ: Doğrudan M3U URL veya Xtream Codes Girişi
            Column(
                modifier = Modifier.weight(0.58f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("2. M3U URL veya Xtream Codes Gir", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)

                OutlinedTextField(
                    value = m3uInput,
                    onValueChange = { m3uInput = it },
                    label = { Text("M3U / M3U8 Bağlantısı", color = Color(0xFF94A3B8)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )

                Button(
                    onClick = { onLoadM3u(m3uInput) },
                    enabled = !isLoading && m3uInput.isNotBlank()
                ) {
                    Text(if (isLoading) "Yükleniyor..." else "M3U Listesini Yükle", fontWeight = FontWeight.Bold)
                }

                Spacer(Modifier.height(6.dp))
                Text("Veya Xtream Codes Bilgileri:", fontSize = 15.sp, color = Color(0xFFCBD5E1))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = xtreamHost,
                        onValueChange = { xtreamHost = it },
                        label = { Text("Sunucu URL", color = Color(0xFF94A3B8)) },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    OutlinedTextField(
                        value = xtreamUser,
                        onValueChange = { xtreamUser = it },
                        label = { Text("Kullanıcı", color = Color(0xFF94A3B8)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    OutlinedTextField(
                        value = xtreamPass,
                        onValueChange = { xtreamPass = it },
                        label = { Text("Şifre", color = Color(0xFF94A3B8)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            val builtUrl = PlaylistEngine.buildXtreamM3uUrl(xtreamHost, xtreamUser, xtreamPass)
                            onLoadM3u(builtUrl)
                        },
                        enabled = !isLoading && xtreamHost.isNotBlank() && xtreamUser.isNotBlank()
                    ) {
                        Text("Xtream Bağlan", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onClose) {
                        Text("Kapat")
                    }
                }
            }
        }
    }
}
