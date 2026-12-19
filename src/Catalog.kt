package tr.nrtv

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
const val CATALOG = "https://nrtv.invalid"

enum class Site(val entry: String, val label: String? = null) {
    SELCUKSPORT("https://www.selcuksportshd.is/", "site giris"),
    ARDASPOR("https://ardaspor.live/", "ardaspor canli mac girisi"),
    MAHSUNSPORTS("https://mahsunsports.com/", "canli mac girisi"),
    PATRONSPOR("https://patronspor.ch/canli/", "canli mac izle"),
    KOOL("https://kool.ws/"),
    INAT(Inat.SPORTS)
}

// Persist the channel identity, not a short-lived site or CDN URL.
data class Station(
    val site: Site, val id: String, val title: String, val page: HttpUrl, val origin: HttpUrl,
    val inat: InatChannel? = null
) {
    val key get() = "$CATALOG/${site.name}/$id"
}
data class Stream(
    val url: HttpUrl, val referer: HttpUrl?, val site: Site,
    val headers: Map<String, String> = mapOf("User-Agent" to UA)
)
data class Page(val url: HttpUrl, val bytes: ByteArray) {
    fun text() = bytes.toString(Charsets.UTF_8)
    fun doc(): Document = Jsoup.parse(text(), url.toString())
}
fun interface Fetch {
    fun get(url: HttpUrl, referer: HttpUrl?): Page
    fun exchange(request: Request): Page = throw IOException("Özel HTTP isteği desteklenmiyor")
    fun playlist(stream: Stream): Page = get(stream.url, stream.referer)
}
fun HttpUrl.root(): HttpUrl = resolve("/")!!

/** A real HTTP answer from the server (403, 404...). Not retried with SplitTls. */
class HttpStatusException(message: String) : IOException(message)

class Web(private val fallback: (HttpUrl, HttpUrl?) -> Page = SplitTls::get) : Fetch {
    private val http = OkHttpClient.Builder().connectTimeout(7, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS).followSslRedirects(false).build()

    // Connection-level failure (ISP reset during TLS, Android may report it as SSLException):
    // retry once with the first TLS record split into two TCP segments.
    override fun get(url: HttpUrl, referer: HttpUrl?): Page {
        if (!url.isHttps) throw HttpStatusException("HTTPS gerekli")
        try {
            return request(url, referer)
        } catch (e: HttpStatusException) {
            throw e
        } catch (e: IOException) {
            try {
                return fallback(url, referer)
            } catch (second: IOException) {
                second.addSuppressed(e)
                throw IOException("${url.host}: ${e.message} / bölünmüş TLS: ${second.message}", second)
            }
        }
    }

    override fun exchange(request: Request): Page {
        if (!request.url.isHttps) throw HttpStatusException("HTTPS gerekli")
        return execute(request)
    }

    // Only the media playlist, never a catalogue or resolver, may use plain HTTP.
    override fun playlist(stream: Stream): Page {
        if (stream.site == Site.INAT || stream.site == Site.PATRONSPOR) {
            if (stream.site == Site.PATRONSPOR && !stream.url.isHttps) throw HttpStatusException("HTTPS gerekli")
            val req = Request.Builder().url(stream.url)
            stream.referer?.let { req.header("Referer", it.toString()) }
            stream.headers.forEach { (k, v) -> req.header(k, v) }
            return execute(req.build())
        }
        if (stream.site == Site.KOOL && !stream.url.isHttps) return request(stream.url, stream.referer)
        return get(stream.url, stream.referer)
    }

    private fun request(url: HttpUrl, referer: HttpUrl?): Page {
        val req = Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "tr-TR,tr;q=0.9")
        if (referer != null) req.header("Referer", referer.toString())
        return execute(req.build())
    }

    private fun execute(req: Request): Page {
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw HttpStatusException("${req.url.host}: HTTP ${res.code}")
            val source = res.body?.source() ?: throw IOException("Boş yanıt")
            if (source.request(4L * 1024 * 1024 + 1)) throw IOException("Yanıt çok büyük")
            return Page(res.request.url, source.readByteArray())
        }
    }
}

/** All regular expressions, kept Android(ICU)-safe: every literal { } [ ] is escaped.
 *  test/Test.kt checks this list, because desktop Java accepts patterns Android rejects. */
object Patterns {
    val SPACE = Regex("\\s+")
    val ID = Regex("[a-zA-Z0-9_\\-]{1,128}")
    val NON_SLUG = Regex("[^a-z0-9]+")
    val CHANNELS = Regex("""(?s)\bchannels\s*=\s*\[(.*?)\]""")
    val OBJECT = Regex("""\{[^\{\}]*\}""")
    val FIELD = Regex("""["']?(title|url)["']?\s*:\s*["']([^"']+)["']""")
    val DATA_SCRIPT = Regex("""(?i)script\d*\.js""")
    val BASEURLS = Regex("""(?s)\bbaseurls\s*=\s*\[(.*?)\]""")
    val QUOTED_HTTPS = Regex("""["'](https://[^"']+)["']""")
    val SOURCE = Regex("""["']?source["']?\s*:\s*["'](https?://[^"']+)["']""")
    val BASE64 = Regex("[a-zA-Z0-9+/]{40,}={0,2}")
    val M3U8 = Regex("""https?://[^"'<>\s\\]+\.m3u8[^"'<>\s\\]*""")
    val DOH_IPV4 = Regex(""""data"\s*:\s*"(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})"""")
    /** `name: 'https://...'` in a script object, e.g. an endpoint map or player settings. */
    val JS_URL = Regex("""\b(\w+)\s*:\s*["'](https://[^"'\s]+)["']""")
    /** The path appended to `base + id` in a player script, e.g. `+ '/mono.m3u8'`. */
    val STREAM_PATH = Regex("""\+\s*["'](/[^"'\s]*\.m3u8)["']""")
    val all = listOf(SPACE, ID, NON_SLUG, CHANNELS, OBJECT, FIELD, DATA_SCRIPT, BASEURLS, QUOTED_HTTPS, SOURCE, BASE64, M3U8, DOH_IPV4,
        JS_URL, STREAM_PATH)
}

fun fold(s: String) = s.lowercase(Locale.ROOT).replace("\u0307", "").replace('ı','i')
    .replace('ş','s').replace('ç','c').replace('ğ','g').replace('ö','o').replace('ü','u')
    .trim().replace(Patterns.SPACE, " ")

class Catalog(private val web: Fetch, private val now: () -> Long = System::nanoTime) {
    private class Cache {
        val lock = Mutex()
        var last: List<Station> = emptyList()
        var refreshAt = 0L
    }
    private val cache = Site.values().associateWith { Cache() }
    private val idPattern = Patterns.ID
    private val inat = Inat(web)

    suspend fun stations(site: Site, force: Boolean = false): List<Station> = withContext(Dispatchers.IO) {
        val slot = cache.getValue(site)
        slot.lock.withLock {
            if (!force && slot.last.isNotEmpty() && now() < slot.refreshAt) return@withLock slot.last
            try {
                val fresh = discover(site).filter { idPattern.matches(it.id) && it.title.isNotBlank() && it.page.isHttps }
                    .distinctBy { it.id }
                if (fresh.isEmpty()) throw IOException("$site: TV sekmesi boş")
                slot.last = fresh
                slot.refreshAt = now() + TimeUnit.MINUTES.toNanos(10)
                fresh
            } catch (e: IOException) {
                if (slot.last.isEmpty() || force) throw e
                slot.refreshAt = now() + TimeUnit.SECONDS.toNanos(30)
                slot.last
            }
        }
    }

    suspend fun station(key: String, force: Boolean = false): Station? {
        val u = key.toHttpUrlOrNull() ?: return null
        if (u.host != "nrtv.invalid" || u.pathSegments.size != 2) return null
        val site = Site.values().find { it.name == u.pathSegments[0] } ?: return null
        return stations(site, force).find { it.id == u.pathSegments[1] }
    }

    private fun landingPage(site: Site): Page {
        val labelText = requireNotNull(site.label)
        val entry = web.get(site.entry.toHttpUrl(), null)
        val target = entry.doc().select("a[href]").firstNotNullOfOrNull { link ->
            val label = fold(link.text() + " " + link.select("img[alt]").attr("alt"))
            if (!label.contains(labelText)) return@firstNotNullOfOrNull null
            entry.url.resolve(link.attr("href"))?.takeIf { it.isHttps && it.host != entry.url.host }
        } ?: throw IOException("$site: giriş bağlantısı bulunamadı")
        return web.get(target, entry.url)
    }

    private fun discover(site: Site): List<Station> {
        return when (site) {
            Site.KOOL -> Kool.stations(web)
            Site.INAT -> inat.channels()
            Site.SELCUKSPORT -> {
                val home = landingPage(site)
                val doc = home.doc()
                val origin = home.url.root()
                val tab = doc.select("a[href^=#]").firstOrNull { fold(it.text()) == "7/24 tv" }
                    ?.attr("href")?.removePrefix("#") ?: throw IOException("7/24 TV bulunamadı")
                doc.getElementById(tab)?.select("a[data-url]")?.mapNotNull { a ->
                    val page = a.attr("data-url").substringBefore('#').toHttpUrlOrNull() ?: return@mapNotNull null
                    val id = page.queryParameter("id") ?: return@mapNotNull null
                    Station(site, id, a.select(".name").text(), page, origin)
                }.orEmpty()
            }
            Site.ARDASPOR -> {
                val home = landingPage(site)
                val origin = home.url.root()
                home.doc().select("[data-category=TV] a.match-item[href]").mapNotNull { a ->
                    val page = home.url.resolve(a.attr("href")) ?: return@mapNotNull null
                    val title = a.attr("data-title").trim().ifBlank { a.select(".team-name").text() }
                    Station(site, page.pathSegments.lastOrNull { it.isNotEmpty() } ?: return@mapNotNull null, title, page, origin)
                }
            }
            Site.MAHSUNSPORTS -> landingPage(site).let { mahsunList(it.doc(), it.url) }
            Site.PATRONSPOR -> patronList(landingPage(site))
        }
    }

    private fun scriptUrl(js: String, name: String) =
        Patterns.JS_URL.findAll(js).firstOrNull { it.groupValues[1] == name }?.groupValues?.get(2)?.toHttpUrlOrNull()

    // The 7/24 tab is filled by script: its data-tab value names the list endpoint in the page's script.
    private fun patronList(home: Page): List<Station> {
        val doc = home.doc()
        val origin = home.url.root()
        val tab = doc.select("[data-tab]").firstOrNull { fold(it.text()) == "7/24" }?.attr("data-tab")
            ?: throw IOException("PATRONSPOR: 7/24 sekmesi bulunamadı")
        val endpoint = doc.select("script:not([src])").firstNotNullOfOrNull { scriptUrl(it.data(), tab) }
            ?: throw IOException("PATRONSPOR: 7/24 kanal listesi adresi bulunamadı")
        val rows = try { JSONArray(web.get(endpoint, origin).text()) } catch (e: JSONException) {
            throw IOException("PATRONSPOR: geçersiz kanal listesi", e)
        }
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val page = home.url.resolve(row.optString("URL").ifBlank { return@mapNotNull null }) ?: return@mapNotNull null
            val id = page.queryParameter("id") ?: return@mapNotNull null
            Station(Site.PATRONSPOR, id, row.optString("Mac").trim(), page, origin)
        }
    }

    // The player page names the server lookup and the path; the CDN firewall needs browser-like headers.
    private fun patronStream(ch: Station): Stream {
        val player = web.get(ch.page, ch.origin).text()
        val lookup = scriptUrl(player, "domainUrl") ?: throw IOException("PATRONSPOR: yayın sunucusu sorgusu bulunamadı")
        val path = Patterns.STREAM_PATH.find(player)?.groupValues?.get(1)
            ?: throw IOException("PATRONSPOR: yayın yolu bulunamadı")
        val base = try { JSONObject(web.get(lookup, ch.origin).text()).optString("baseurl") } catch (_: JSONException) { "" }
        val url = "${base.trimEnd('/')}/${ch.id}$path".toHttpUrlOrNull()?.takeIf { it.isHttps }
            ?: throw IOException("PATRONSPOR: yayın sunucusu geçersiz")
        val headers = mapOf(
            "User-Agent" to UA, "Accept-Language" to "tr-TR,tr;q=0.9", "Origin" to ch.origin.toString().trimEnd('/'),
            "Sec-Fetch-Site" to "cross-site", "Sec-Fetch-Mode" to "cors", "Sec-Fetch-Dest" to "empty"
        )
        return Stream(url, ch.origin, Site.PATRONSPOR, headers)
    }

    private fun mahsunList(doc: Document, home: HttpUrl): List<Station> {
        val channels = Patterns.CHANNELS
        val items = Patterns.OBJECT
        val fields = Patterns.FIELD
        for (tag in doc.select("script")) {
            val src = tag.attr("src")
            val js = if (src.isBlank()) tag.data() else {
                val url = home.resolve(src) ?: continue
                if (!url.encodedPath.substringAfterLast('/').matches(Patterns.DATA_SCRIPT)) continue
                try { web.get(url, home.root()).text() } catch (_: IOException) { continue }
            }
            val array = channels.find(js)?.groupValues?.get(1) ?: continue
            val rows = items.findAll(array).mapNotNull { item ->
                val f = fields.findAll(item.value).associate { it.groupValues[1] to it.groupValues[2] }
                val page = home.resolve(f["url"] ?: return@mapNotNull null) ?: return@mapNotNull null
                val id = page.queryParameter("id") ?: return@mapNotNull null
                Station(Site.MAHSUNSPORTS, id, f["title"] ?: return@mapNotNull null, page, home.root())
            }.toList()
            if (rows.isNotEmpty()) return rows
        }
        return emptyList()
    }

    suspend fun resolve(key: String): Stream = withContext(Dispatchers.IO) {
        val ch = station(key) ?: throw IOException("Kanal bulunamadı")
        // KOOL resolves a fresh stream by stable ID; refreshing all catalogue pages cannot repair it.
        if (ch.site == Site.KOOL) return@withContext resolveOnce(ch)
        try { resolveOnce(ch) } catch (_: IOException) {
            // A domain may have changed between opening the catalogue and pressing play.
            resolveOnce(station(key, true) ?: throw IOException("Kanal artık listede yok"))
        }
    }

    private fun resolveOnce(ch: Station): Stream {
        val ref = if (ch.site == Site.SELCUKSPORT) ch.page.root() else ch.origin
        val urls = when (ch.site) {
            Site.INAT -> return validate(inat.resolve(ch))
            Site.PATRONSPOR -> return validate(patronStream(ch))
            Site.KOOL -> listOf(Kool.resolve(web, ch))
            Site.ARDASPOR -> listOf(ardaSource(ch))
            Site.MAHSUNSPORTS -> {
                val player = web.get(ch.page, ch.origin).text()
                val bases = Patterns.BASEURLS.find(player)?.groupValues?.get(1).orEmpty()
                Patterns.QUOTED_HTTPS.findAll(bases).mapNotNull {
                    (it.groupValues[1].trimEnd('/') + "/${ch.id}.m3u8").toHttpUrlOrNull()
                }.toList()
            }
            Site.SELCUKSPORT -> {
                val config = web.get(ch.page.resolve("/api/config")!!, ch.page).bytes
                SelcukConfig.bases(config).mapNotNull { (it.trimEnd('/') + "/${ch.id}/playlist.m3u8").toHttpUrlOrNull() }
            }
        }
        for (url in urls.distinct()) {
            try { return validate(Stream(url, ref, ch.site)) } catch (_: IOException) { continue }
        }
        throw IOException("${ch.title}: geçerli HLS yayını bulunamadı")
    }

    private fun validate(stream: Stream): Stream {
        val body = web.playlist(stream).text().removePrefix("\uFEFF").trimStart()
        if (!body.startsWith("#EXTM3U") || (!body.contains("#EXTINF:") && !body.contains("#EXT-X-STREAM-INF:")))
            throw IOException("Geçersiz HLS listesi")
        if (stream.site in listOf(Site.KOOL, Site.INAT, Site.PATRONSPOR) &&
            (body.contains("#EXT-X-ENDLIST") || body.contains("#EXT-X-PLAYLIST-TYPE:VOD")))
            throw IOException("Canlı yayın değil")
        return stream
    }

    private fun ardaSource(ch: Station): HttpUrl {
        var page = web.get(ch.page, ch.origin)
        for (selector in listOf("iframe#playerFrame[src], iframe[src*=/channel/watch/]", "iframe[src*=loadstream]")) {
            val frame = page.doc().selectFirst(selector) ?: break
            val url = page.url.resolve(frame.attr("src")) ?: break
            page = web.get(url, page.url)
        }
        val body = page.text()
        val source = Patterns.SOURCE
        for (match in Patterns.BASE64.findAll(body)) {
            val decoded = match.value.decodeBase64()?.utf8() ?: continue
            val url = source.find(decoded)?.groupValues?.get(1)?.toHttpUrlOrNull()
            if (url != null) return url
        }
        return Patterns.M3U8.find(body)?.value?.toHttpUrlOrNull()
            ?: throw IOException("Ardaspor yayın adresi bulunamadı")
    }
}
