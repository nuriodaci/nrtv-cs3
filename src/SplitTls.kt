package tr.nrtv

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.internal.tls.OkHostnameVerifier

/**
 * Minimal HTTPS GET for hosts whose TLS ClientHello is reset by ISP DPI.
 *
 * Uses SSLEngine so this code decides every TCP write: the first TLS record is
 * sent as two TCP segments (5 bytes + rest). A socket wrapper cannot do this on
 * Android, because Conscrypt writes to the file descriptor directly.
 * Mobile operators also answer blocked names with their own block-server IP in DNS,
 * so the address is resolved with DNS-over-HTTPS (Cloudflare, then Google) first.
 * Not a proxy or VPN: direct connection, normal certificate chain and hostname checks.
 */
object SplitTls {
    private const val MAX = 4 * 1024 * 1024
    private val DOH = listOf(
        "https://1.1.1.1/dns-query?type=A&name=",
        "https://8.8.8.8/resolve?type=A&name="
    )
    private val dohClient by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
    }

    /** IPv4 addresses from DNS-over-HTTPS; system DNS only if both resolvers fail. */
    fun resolve(host: String): List<InetAddress> {
        for (endpoint in DOH) {
            try {
                val req = Request.Builder().url((endpoint + host).toHttpUrl()).header("Accept", "application/dns-json").build()
                dohClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val ips = Patterns.DOH_IPV4.findAll(res.body?.string().orEmpty()).map { it.groupValues[1] }.distinct()
                        .mapNotNull { ip -> ip.split('.').map { it.toInt() }.takeIf { p -> p.size == 4 && p.all { it in 0..255 } } }
                        .map { p -> InetAddress.getByAddress(host, ByteArray(4) { p[it].toByte() }) }.toList()
                    if (ips.isNotEmpty()) return ips
                }
            } catch (_: Exception) { }
        }
        return InetAddress.getAllByName(host).toList()
    }

    fun get(url: HttpUrl, referer: HttpUrl?, redirects: Int = 3): Page {
        if (!url.isHttps) throw IOException("HTTPS gerekli")
        val errors = mutableListOf<String>()
        var response: Response? = null
        for (ip in resolve(url.host).take(3)) {
            try { response = fetch(url, referer, ip); break }
            catch (e: IOException) { errors += "${ip.hostAddress}: ${e.message}" }
        }
        response ?: throw IOException(errors.joinToString(" | ").ifEmpty { "${url.host}: adres bulunamadı" })
        if (response.status in 300..399 && redirects > 0) {
            val next = response.header("location")?.let { url.resolve(it) }
            if (next != null && next.isHttps) return get(next, url, redirects - 1)
        }
        if (response.status != 200) throw IOException("${url.host}: HTTP ${response.status}")
        return Page(url, response.body)
    }

    private class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        fun header(name: String) = headers[name]
    }

    /** Default system trust, but remembers the presented certificate for error messages. */
    private class RecordingTrust : X509TrustManager {
        private val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()
        var leaf: X509Certificate? = null
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            leaf = chain.firstOrNull()
            system.checkServerTrusted(chain, authType)
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        fun describe() = leaf?.let { "sertifika: ${it.subjectX500Principal.name.take(80)}, veren: ${it.issuerX500Principal.name.take(80)}" } ?: "sertifika yok"
    }

    private fun fetch(url: HttpUrl, referer: HttpUrl?, ip: InetAddress): Response {
        val trust = RecordingTrust()
        try { return exchange(url, referer, ip, trust) }
        catch (e: SSLException) { throw IOException("${e.message?.take(90)} (${trust.describe()})", e) }
    }

    private fun exchange(url: HttpUrl, referer: HttpUrl?, ip: InetAddress, trust: RecordingTrust): Response {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(ip, url.port), 7000)
            socket.soTimeout = 10000
            socket.tcpNoDelay = true
            val input = socket.getInputStream()
            val output = socket.getOutputStream()

            val engine = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
                .createSSLEngine(url.host, url.port) // peer host -> SNI
            engine.useClientMode = true
            val session = engine.session
            var netOut = ByteBuffer.allocate(session.packetBufferSize)
            var netIn = ByteBuffer.allocate(session.packetBufferSize)
            var appIn = ByteBuffer.allocate(session.applicationBufferSize)
            val empty = ByteBuffer.allocate(0)
            var firstRecord = true
            val chunk = ByteArray(16384)

            fun send() {
                netOut.flip()
                val bytes = ByteArray(netOut.remaining()).also { netOut.get(it) }
                netOut.clear()
                if (bytes.isEmpty()) return
                if (firstRecord && bytes.size > 5 && bytes[0].toInt() == 22) {
                    output.write(bytes, 0, 5); output.flush()
                    Thread.sleep(5)
                    output.write(bytes, 5, bytes.size - 5)
                } else output.write(bytes)
                output.flush()
                firstRecord = false
            }
            fun receive(): Boolean {
                val n = input.read(chunk)
                if (n < 0) return false
                if (netIn.remaining() < n) netIn = ByteBuffer.allocate(netIn.position() + n + session.packetBufferSize).put(netIn.flip() as ByteBuffer)
                netIn.put(chunk, 0, n)
                return true
            }
            fun wrap(src: ByteBuffer) {
                while (true) {
                    val r = engine.wrap(src, netOut)
                    when (r.status) {
                        Status.BUFFER_OVERFLOW -> netOut = ByteBuffer.allocate(netOut.capacity() * 2).put(netOut.flip() as ByteBuffer)
                        Status.CLOSED -> throw IOException("TLS kapandı")
                        else -> { send(); if (!src.hasRemaining()) return }
                    }
                }
            }
            // Returns false on EOF / close.
            fun unwrapOnce(): Boolean {
                netIn.flip()
                val r = engine.unwrap(netIn, appIn)
                netIn.compact()
                return when (r.status) {
                    Status.BUFFER_UNDERFLOW -> receive()
                    Status.BUFFER_OVERFLOW -> { appIn = ByteBuffer.allocate(appIn.capacity() * 2).put(appIn.flip() as ByteBuffer); true }
                    Status.CLOSED -> false
                    else -> true
                }
            }
            fun runTasks() { while (true) (engine.delegatedTask ?: return).run() }

            engine.beginHandshake()
            loop@ while (true) {
                when (engine.handshakeStatus) {
                    HandshakeStatus.NEED_WRAP -> wrap(empty)
                    HandshakeStatus.NEED_TASK -> runTasks()
                    HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING -> break@loop
                    else -> if (!unwrapOnce()) throw IOException("${url.host}: TLS el sıkışması kesildi")
                }
            }
            if (!OkHostnameVerifier.verify(url.host, engine.session)) throw IOException("${url.host}: sertifika alan adı uyuşmuyor")

            val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
            val request = buildString {
                append("GET $path HTTP/1.1\r\nHost: ${url.host}\r\nUser-Agent: $UA\r\n")
                append("Accept: text/html,*/*;q=0.8\r\nAccept-Language: tr-TR,tr;q=0.9\r\nAccept-Encoding: identity\r\n")
                if (referer != null) append("Referer: $referer\r\n")
                append("Connection: close\r\n\r\n")
            }
            wrap(ByteBuffer.wrap(request.toByteArray(Charsets.ISO_8859_1)))

            val raw = ByteArrayOutputStream()
            while (true) {
                val alive = unwrapOnce()
                if (engine.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
                appIn.flip(); raw.write(appIn.array(), appIn.position(), appIn.remaining()); appIn.clear()
                if (raw.size() > MAX) throw IOException("Yanıt çok büyük")
                if (!alive || complete(raw.toByteArray())) break
            }
            return parse(raw.toByteArray())
        }
    }

    private fun headerEnd(b: ByteArray): Int {
        for (i in 0..b.size - 4) if (b[i] == '\r'.code.toByte() && b[i+1] == '\n'.code.toByte() && b[i+2] == '\r'.code.toByte() && b[i+3] == '\n'.code.toByte()) return i
        return -1
    }

    private fun headers(b: ByteArray, end: Int): Pair<Int, Map<String, String>> {
        val lines = String(b, 0, end, Charsets.ISO_8859_1).split("\r\n")
        val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Geçersiz HTTP yanıtı")
        val map = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        return status to map
    }

    private fun complete(b: ByteArray): Boolean {
        val end = headerEnd(b)
        if (end < 0) return false
        val (_, h) = headers(b, end)
        val bodyLen = b.size - end - 4
        h["content-length"]?.toIntOrNull()?.let { return bodyLen >= it }
        if (h["transfer-encoding"]?.contains("chunked", true) == true) {
            return String(b, end + 4, bodyLen, Charsets.ISO_8859_1).let { it.endsWith("\r\n0\r\n\r\n") || it == "0\r\n\r\n" }
        }
        return false // read until close
    }

    private fun parse(b: ByteArray): Response {
        val end = headerEnd(b)
        if (end < 0) throw IOException("Eksik HTTP yanıtı")
        val (status, h) = headers(b, end)
        var body = b.copyOfRange(end + 4, b.size)
        if (h["transfer-encoding"]?.contains("chunked", true) == true) {
            val out = ByteArrayOutputStream()
            var p = 0
            while (true) {
                val lineEnd = (p until body.size - 1).firstOrNull { body[it] == '\r'.code.toByte() && body[it + 1] == '\n'.code.toByte() } ?: throw IOException("Bozuk chunked yanıt")
                val size = String(body, p, lineEnd - p, Charsets.ISO_8859_1).substringBefore(';').trim().toInt(16)
                if (size == 0) break
                if (lineEnd + 2 + size > body.size) throw IOException("Kesik chunked yanıt")
                out.write(body, lineEnd + 2, size)
                p = lineEnd + 2 + size + 2
            }
            body = out.toByteArray()
        } else h["content-length"]?.toIntOrNull()?.let { if (body.size >= it) body = body.copyOf(it) }
        return Response(status, h, body)
    }
}
