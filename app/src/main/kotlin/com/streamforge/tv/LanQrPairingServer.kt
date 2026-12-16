package com.streamforge.tv

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import kotlin.random.Random

class LanQrPairingServer(
    private val onPlaylistSubmitted: (m3uUrl: String, epgUrl: String) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var job: Job? = null
    val pin: String = Random.nextInt(1000, 9999).toString()

    fun start(scope: CoroutineScope): String? {
        stop()
        val ip = findWifiIp() ?: return null
        val socket = ServerSocket(0)
        serverSocket = socket
        val url = "http://$ip:${socket.localPort}"

        job = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    launch { handleClient(client) }
                } catch (_: Exception) {
                    break
                }
            }
        }
        return url
    }

    private fun handleClient(client: java.net.Socket) {
        client.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            var contentLength = 0
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = h.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (requestLine.startsWith("POST /pair")) {
                val buf = CharArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val r = reader.read(buf, readTotal, contentLength - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
                val params = parseFormBody(String(buf, 0, readTotal))
                val sentPin = params["pin"].orEmpty().trim()
                val m3u = params["m3u"].orEmpty().trim()
                val epg = params["epg"].orEmpty().trim()

                val out = s.getOutputStream()
                if (sentPin == pin && m3u.startsWith("http")) {
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nListe TV'ye aktarildi!"
                    out.write(resp.toByteArray())
                    out.flush()
                    onPlaylistSubmitted(m3u, epg)
                } else {
                    val resp = "HTTP/1.1 400 Bad Request\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nHatali PIN veya gecersiz URL"
                    out.write(resp.toByteArray())
                    out.flush()
                }
            } else {
                val html = buildHtmlPage()
                val bytes = html.toByteArray(Charsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n\r\n"
                val out = s.getOutputStream()
                out.write(header.toByteArray())
                out.write(bytes)
                out.flush()
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        job?.cancel()
    }

    private fun parseFormBody(raw: String): Map<String, String> =
        raw.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()

    private fun findWifiIp(): String? =
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.flatMap { it.inetAddresses.toList() }
            ?.firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
            ?.hostAddress

    private fun buildHtmlPage(): String = """
        <!DOCTYPE html><html lang="tr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>StreamForge TV</title>
        <style>body{font-family:sans-serif;background:#090D16;color:#fff;padding:24px;max-width:440px;margin:auto}
        input,button{width:100%;padding:14px;margin-top:12px;border-radius:10px;border:1px solid #334155;background:#1E293B;color:#fff;font-size:16px;box-sizing:border-box}
        button{background:#2563EB;border:none;font-weight:bold;margin-top:18px}</style></head><body>
        <h2>StreamForge TV Liste Ekle</h2>
        <form method="POST" action="/pair">
          <input name="pin" maxlength="4" inputmode="numeric" placeholder="TV Ekranındaki 4 Haneli PIN" required />
          <input name="m3u" placeholder="M3U / M3U8 Bağlantısı (http://...)" required />
          <input name="epg" placeholder="XMLTV EPG Bağlantısı (İsteğe Bağlı)" />
          <button type="submit">TV'ye Gönder</button>
        </form></body></html>
    """.trimIndent()

    companion object {
        fun generateQrBitmap(content: String, size: Int = 380): Bitmap {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            return bmp
        }
    }
}
