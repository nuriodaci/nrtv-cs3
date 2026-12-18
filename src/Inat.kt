package tr.nrtv

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

// The catalogue entry is cached with its station. Resolved links never enter the cache.
class InatChannel(
    val url: HttpUrl, val type: String, val headers: Map<String, String>, val params: Map<String, String>
)

internal class Inat(private val web: Fetch) {
    companion object {
        const val SPORTS = "https://sprbox.top/CDN/001/SPR/v2/spor_v3.php"
        const val TV = "https://diziboxen.top/CDN/001/002/dizibox/v2/tv/list1.php"
        private val signingKey = "x7kkk0qmqz63kj68tla5i7u26192v7zqnnddhjgm".encodeUtf8()
        private val form = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
    }

    private val random = SecureRandom()
    private fun nonce(bytes: Int) = ByteArray(bytes).also(random::nextBytes).toByteString().hex()

    private fun signed(request: Request.Builder, body: String = ""): String {
        if (body.isNotEmpty()) request.post(body.toRequestBody(form))
        val req = request.build()
        val time = System.currentTimeMillis() / 1000
        val nc = nonce(16)
        val message = "${req.method}\n${req.url.encodedPath}\n$time\n$nc\n${body.encodeUtf8().sha256().hex()}"
        return web.exchange(request.header("x-ts", time.toString()).header("x-nc", nc)
            .header("x-sg", message.encodeUtf8().hmacSha256(signingKey).hex()).build()).text().trim()
    }

    private fun decode(value: String, key: String): String? {
        val split = value.indexOf(':')
        if (split <= 0) return null
        val iv = value.substring(split + 1).decodeBase64() ?: return null
        if (iv.size != 16) return null
        val data = value.substring(0, split).decodeBase64() ?: return null
        if (data.size == 0 || data.size % 16 != 0) return null
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val bytes = (key + "0000000000000000").encodeToByteArray().copyOf(16)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes, "AES"), IvParameterSpec(iv.toByteArray()))
            cipher.doFinal(data.toByteArray()).toString(Charsets.UTF_8).trim()
        } catch (_: GeneralSecurityException) { null }
    }

    // Both chHeaders and chReg may be arrays of objects, or JSON encoded as a string.
    private fun fields(raw: Any?): Map<String, String> {
        val result = mutableMapOf<String, String>()
        fun add(obj: JSONObject?) {
            if (obj == null) return
            for (key in obj.keys()) {
                val name = key as? String ?: continue
                val value = (obj.opt(name) as? String)?.trim() ?: continue
                if (value.isNotEmpty()) result[name] = value
            }
        }
        val parsed = if (raw is String) try { JSONTokener(raw).nextValue() } catch (_: JSONException) { null } else raw
        when (parsed) {
            is JSONObject -> add(parsed)
            is JSONArray -> for (i in 0 until parsed.length()) add(parsed.optJSONObject(i))
        }
        return result
    }

    private fun readHeaders(raw: Any?) = buildMap {
        for ((key, value) in fields(raw)) {
            val name = when (key.lowercase().replace("-", "")) {
                "useragent" -> "User-Agent"
                "referer", "referrer" -> "Referer"
                "xrequestedwith" -> "X-Requested-With"
                "origin" -> "Origin"
                else -> continue
            }
            if (value.all { it in ' '..'~' }) put(name, value)
        }
    }

    fun channels(): List<Station> {
        val channels = mutableListOf<Station>()
        var error: IOException? = null
        for (endpoint in listOf(Site.INAT.entry.toHttpUrl(), TV.toHttpUrl())) {
            try {
                val key = nonce(8)
                var text = signed(Request.Builder().url(endpoint).header("User-Agent", "speedrestapi")
                    .header("Referer", "https://speedrestapi.com/").header("X-Requested-With", "com.bp.box"), "1=$key&0=$key")
                repeat(2) { text = decode(text, key) ?: throw IOException("INAT: liste çözülemedi") }
                val items = try { JSONArray(text) } catch (e: JSONException) { throw IOException("INAT: geçersiz liste", e) }
                for (i in 0 until items.length()) parse(items.optJSONObject(i) ?: continue, endpoint)?.let(channels::add)
            } catch (e: IOException) { error = e }
        }
        if (channels.isEmpty()) throw error ?: IOException("INAT: kanal bulunamadı")
        return channels
    }

    private fun parse(row: JSONObject, endpoint: HttpUrl): Station? {
        val type = row.optString("chType")
        if (type != "live_url_mode" && !type.startsWith("tekli_regex")) return null
        val name = (row.opt("chName") as? String)?.trim() ?: return null
        val id = fold(name).replace(Patterns.NON_SLUG, "-").trim('-')
        val url = row.optString("chUrl").toHttpUrlOrNull() ?: return null
        if (!Patterns.ID.matches(id)) return null
        val page = if (type != "live_url_mode" && !url.isHttps) url.newBuilder().scheme("https").port(443).build() else url
        val headers = mapOf("User-Agent" to UA) + readHeaders(row.opt("chHeaders"))
        val channel = InatChannel(page, type, headers, fields(row.opt("chReg")))
        return Station(Site.INAT, id, name, endpoint, endpoint.root(), channel)
    }

    private fun media(url: HttpUrl, headers: Map<String, String>) =
        Stream(url, headers["Referer"]?.toHttpUrlOrNull(), Site.INAT, headers - "Referer")

    fun resolve(station: Station): Stream {
        val channel = station.inat ?: throw IOException("INAT: kanal bilgisi eksik")
        val type = channel.type
        val params = channel.params
        val headers = channel.headers
        if (type == "live_url_mode") return media(channel.url, headers)
        val request = Request.Builder().url(channel.url)
        headers.forEach { (k, v) -> request.header(k, v) }
        if (type.startsWith("tekli_regex_lb")) {
            val keys = listOfNotNull(params["Regex1"], params["Regex2"], params["Regex2p"], "a4osa8x1yl4w3vrk").distinct()
            val data = resolveData(signed(request), keys, 2)
            if (data != null && data.optString("chType") != "web_mode") {
                val target = listOf("chUrl", "url", "stream", "file", "src", "hls").firstNotNullOfOrNull {
                    data.optString(it).toHttpUrlOrNull()
                }
                if (target != null) return media(target, headers + readHeaders(data.opt("chHeaders") ?: data.opt("headers") ?: data.opt("playHeaders")))
            }
        } else {
            val html = web.exchange(request.build()).text().replace("\\/", "/")
            // Treat remote patterns as literal delimiters, never execute a remote regular expression.
            val pattern = params["Regex1"].orEmpty()
            if ("(.*?)" in pattern) {
                val captured = html.substringAfter(pattern.substringBefore("(.*?)"), "")
                    .substringBefore(pattern.substringAfter("(.*?)"), "").trim()
                val from = params["Regex2"]
                val target = if (type == "tekli_regex_replace_mode" && !from.isNullOrEmpty())
                    captured.replace(from, params["Regex3"].orEmpty()) else captured
                target.toHttpUrlOrNull()?.let { return media(it, headers) }
            }
            Patterns.M3U8.find(html)?.value?.toHttpUrlOrNull()?.let { return media(it, headers) }
        }
        throw IOException("INAT: ${station.title} yayın adresi bulunamadı")
    }

    private fun resolveData(text: String, keys: List<String>, depth: Int): JSONObject? {
        if (text.startsWith('{')) return try { JSONObject(text) } catch (_: JSONException) { null }
        if (text.startsWith("https://") || text.startsWith("http://")) return JSONObject().put("url", text)
        if (depth == 0) return null
        for (key in keys) {
            val layer = decode(text, key) ?: continue
            resolveData(layer, keys, depth - 1)?.let { return it }
        }
        return null
    }
}
