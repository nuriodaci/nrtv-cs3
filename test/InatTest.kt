package tr.nrtv

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.toByteString

private fun layer(text: String, key: String): String {
    val iv = ByteArray(16) { it.toByte() }
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.padEnd(16, '0').encodeToByteArray(), "AES"), IvParameterSpec(iv))
    return cipher.doFinal(text.encodeToByteArray()).toByteString().base64() + ":" + iv.toByteString().base64()
}

private class InatFixture : Fetch {
    var lists = 0
    var resolves = 0
    var outage = false
    var vod = false
    override fun get(url: HttpUrl, referer: HttpUrl?): Page = error("Unexpected plain GET")

    override fun exchange(request: Request): Page {
        val url = request.url
        check(url.isHttps)
        fun page(text: String) = Page(url, text.encodeToByteArray())
        if (url.host == "page.example") {
            check(request.header("x-sg") == null)
            return page("var src = 'https://cdn.example/old.m3u8';")
        }
        check(request.header("x-sg")?.length == 64 && request.header("x-ts") != null)
        if (url.host == "resolve.example") {
            check(request.method == "GET" && request.header("User-Agent") == "channel")
            val response = """{"chUrl":"https://cdn.example/${++resolves}.m3u8","chHeaders":{"Referrer":"https://new.example/","Cookie":"ignore"}}"""
            return page(layer(layer(response, "inner"), "outer"))
        }
        check(request.method == "POST")
        lists++
        if (outage) return page("bad payload")
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val form = buffer.readUtf8()
        val key = form.substringAfter("1=").substringBefore('&')
        check(key.length == 16 && form == "1=$key&0=$key")
        val direct = """{"chName":"İzle | A","chType":"live_url_mode","chUrl":"http://cdn.example/direct.m3u8"}"""
        val rows = if (url.toString() == Site.INAT.entry) "[$direct]" else """[
            $direct,
            {"chName":"İzle | B","chType":"tekli_regex_lb_sh_3_u_mode","chUrl":"https://resolve.example/channel",
             "chReg":"[{\"Regex1\":\"outer\",\"Regex2\":\"inner\"}]",
             "chHeaders":[{"UserAgent":"channel","XRequestedWith":"player","Referer":"https://old.example/","Host":"ignore"}]},
            {"chName":"Sayfa","chType":"tekli_regex_replace_mode","chUrl":"https://page.example/",
             "chReg":{"Regex1":"src = '(.*?)'","Regex2":"old","Regex3":"new"}},
            {"chName":"Web","chType":"web_mode","chUrl":"https://page.example/"},
            {"chName":"DRM","chType":"SSprDrm_mode","chUrl":"https://page.example/"},
            {"chName":"Link","chType":"link_mode","chUrl":"https://page.example/"}
        ]"""
        return page(layer(layer(rows, key), key))
    }

    override fun playlist(stream: Stream): Page {
        check(stream.site == Site.INAT && stream.url.host == "cdn.example")
        val end = if (vod) "#EXT-X-ENDLIST" else ""
        return Page(stream.url, "#EXTM3U\n#EXTINF:6,\nsegment.ts\n$end".encodeToByteArray())
    }
}

suspend fun checkInat() {
    val web = InatFixture()
    val catalog = Catalog(web)
    val rows = catalog.stations(Site.INAT)
    check(rows.map { it.id } == listOf("izle-a", "izle-b", "sayfa"))
    check(web.lists == 2 && web.resolves == 0)
    val direct = catalog.resolve(rows.first().key)
    check(!direct.url.isHttps && direct.referer == null)
    check(catalog.resolve(rows.last().key).url.encodedPath == "/new.m3u8")
    repeat(2) {
        val key = rows[1].key
        check(key == "$CATALOG/INAT/izle-b")
        val stream = catalog.resolve(key)
        check(stream.url.encodedPath == "/${it+1}.m3u8" && stream.referer?.host == "new.example")
        check(stream.headers == mapOf("User-Agent" to "channel", "X-Requested-With" to "player"))
    }
    check(web.lists == 2)
    web.vod = true
    check(runCatching { catalog.resolve(rows.first().key) }.exceptionOrNull() is IOException)
    check(web.lists == 4)
    web.outage = true
    check(runCatching { catalog.stations(Site.INAT, true) }.exceptionOrNull() is IOException)
    check(catalog.stations(Site.INAT).map { it.key } == rows.map { it.key })
    println("PASS: INAT merging, supported types, fresh resolution, headers, HLS and cache")
}

suspend fun liveInat() {
    val web = Web()
    val catalog = Catalog(web)
    val channels = catalog.stations(Site.INAT)
    println("INAT: ${channels.size} channels, ${channels.groupingBy { it.inat?.type }.eachCount()}")
    val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).followSslRedirects(false).build()
    var failures = 0
    for (id in listOf("trt-haber-a", "ntv", "trt-spor-a", "show-tv-a", "trt-1-c")) {
        try {
            val stream = catalog.resolve(channels.first { it.id == id }.key)
            var page = web.playlist(stream)
            var depth = 0
            while ("#EXTINF:" !in page.text()) {
                check(++depth <= 3)
                val variant = page.text().lineSequence().map { it.trim() }.first { it.isNotEmpty() && !it.startsWith('#') }
                page = web.playlist(stream.copy(url = page.url.resolve(variant)!!))
            }
            check("#EXT-X-ENDLIST" !in page.text())
            val path = page.text().lineSequence().map { it.trim() }.last { it.isNotEmpty() && !it.startsWith('#') }
            val req = Request.Builder().url(page.url.resolve(path)!!)
            stream.referer?.let { req.header("Referer", it.toString()) }
            stream.headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).execute().use { res ->
                check(res.isSuccessful)
                val head = res.body!!.source().readByteArray(564)
                val ts = (0..2).all { head[it * 188].toInt() == 0x47 }
                check(ts || String(head, 4, 4) in listOf("styp", "moof"))
                println("PASS: INAT $id live HLS + ${if (ts) "TS" else "fMP4"} segment header")
            }
        } catch (e: Exception) {
            failures++
            println("FAILED: INAT $id ${e.javaClass.simpleName}")
        }
    }
    check(failures == 0) { "INAT: $failures live tests failed" }
}
