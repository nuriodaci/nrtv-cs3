package tr.nrtv

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.encodeUtf8

private class Fixture : Fetch {
    var domain = "a.example"
    var patron = "p.example"
    var mahsun = "m.example"
    var brokenProgram = false
    val calls = mutableListOf<String>()
    override fun get(url: HttpUrl, referer: HttpUrl?): Page {
        calls += url.toString()
        fun html(s:String) = Page(url,s.encodeToByteArray())
        when (url.toString()) {
            Site.SELCUKSPORT.entry -> return html("""<a href="https://ad.example"><img alt="Diğer Giriş"></a><a href="https://s.example"><img alt="Site Giriş"></a>""")
            Site.ARDASPOR.entry -> return html("""<a href="https://$domain/"><span>ArdaSpor Canlı Maç Girişi</span> GÜNCEL</a>""")
            Site.MAHSUNSPORTS.entry -> return html("""<a href="/#sports">Canlı Maç Girişi</a><a href="https://$mahsun">CANLI MAÇ GİRİŞİ</a>""")
            Site.PATRONSPOR.entry -> return html("""<a href="https://ad.example/">Reklam</a><a href="https://$patron/" class="btn-gold"><span><i></i> Canlı Maç İzle</span></a>""")
        }
        if (url.encodedPath.endsWith(".m3u8")) {
            check(referer != null)
            if (url.host=="bad.example") return html("<h1>error</h1>")
            return html("#EXTM3U\n#EXTINF:6,\nsegment.ts\n")
        }
        return when(url.encodedPath) {
            "/" -> when (url.host) {
                domain -> html("""<div data-category="Futbol"><a class="match-item" href="/bad">ignore</a></div><div data-category="TV"><a class="match-item" href="/watch/one" data-title="TV 1"></a></div>""")
                "s.example" -> html("""<a href="#new">7/24 TV</a><div id="new"><a data-url="https://player.example/x?id=tv#abc"><div class="name">TV 1</div></a><a data-url="Undefined channel.">bad</a></div>""")
                mahsun -> html("""<div id="matchesContainer"></div><script src="/assets/program-5.js" defer></script>""")
                patron -> html("""<button data-tab="matches"><span>MAÇLAR</span></button><button data-tab="live"><i></i><span>7/24</span></button>
                    <script>const endpoints = { matches: 'https://api.example/matches.php', live: 'https://api.example/live.php' };</script>""")
                else -> error("unexpected site $url")
            }
            "/api/program" -> {
                check(url.host == mahsun && url.queryParameter("lang") == "en")
                check(referer.toString() == "https://$mahsun/")
                if (brokenProgram) html("""{"__records":[]}""") else html("""{
                    "__records":[{"title":"Match","url":"/event.html?id=match"}],
                    "__channels":[
                        {"title":" TV 1 ","url":"\/event.html?id=androstreamliveabc","available":true},
                        {"title":"Offline","url":"/event.html?id=offline","available":false},
                        {"title":"Wrong origin","url":"https://other.example/event.html?id=other"},
                        {"title":"Wrong path","url":"/news?id=other"},
                        {"title":"No ID","url":"/event.html"},
                        {"title":null,"url":"/event.html?id=bad_title"}
                    ]
                }""")
            }
            "/live.php" -> {
                check(referer.toString() == "https://$patron/")
                html("""[{"Mac":"TV 1","URL":"\/ch.html?id=tv"},{"Mac":"No ID","URL":"\/ch.html"},{"Mac":" ","URL":"\/ch.html?id=blank"},{"Mac":"No URL"}]""")
            }
            "/ch.html" -> html("""<script>const CONFIG = { baseUrl: '', domainUrl: 'https://api.example/domain.php', p2p: 'wss://t.example' };
                function getStreamUrl() { return currentBaseUrl + b + '/mono.m3u8' }</script>""")
            "/domain.php" -> html("""{"baseurl":"https:\/\/cdn2.example\/live\/"}""")
            "/event.html" -> html("""this.baseurls=['https://bad.example/live/','https://good.example/live/'];""")
            "/watch/one" -> html("""<iframe id="playerFrame" src="/channel/watch/one"></iframe>""")
            "/channel/watch/one" -> html("""<iframe src="/loadstream.php?x=1&amp;id=2"></iframe>""")
            "/loadstream.php" -> html("'" + "window.config={match:{source:\"https://a.example/one.m3u8\"}}".encodeUtf8().base64().trimEnd('=') + "|atob'")
            "/api/config" -> {
                val base = "https://cdn.example/live/".encodeToByteArray()
                val msg = byteArrayOf(10,(base.size+2).toByte(),10,base.size.toByte())+base
                val k = "5d236d014d9a94cf5d8b18223626458b3065d7706ccc7bb8"
                val nonce = ByteArray(8) { it.toByte() }
                val data = ByteArray(msg.size) { i -> (msg[i].toInt() xor k[i%k.length].code xor (i%8) xor (31*i+7)).toByte() }
                Page(url,byteArrayOf(10,8)+nonce+byteArrayOf(18,data.size.toByte())+data)
            }
            else -> error("unexpected $url")
        }
    }
}

private suspend fun checkKool() {
    val origin = Site.KOOL.entry.toHttpUrl()
    val cursors = mutableListOf<String?>()
    var nextPage = """{"items":[
        {"id":"1","name":"A TV","type":"live","tags":["Turkey"],"url":"https://kool.ws/live/play/1"},
        {"id":"9","name":"Z TV","type":"live","tags":["Turkey"],"url":"https://kool.ws/live/play/9"}
    ],"nextCursor":null}"""
    var live = true
    var end = ""
    var resolves = 0
    val catalog = Catalog(Fetch { url, ref ->
        check(ref == origin)
        val result = when (url.encodedPath) {
            "/live/catalog/live/channels.json" -> {
                check(url.isHttps && url.host == origin.host)
                check(url.queryParameter("sort") == "name" && url.queryParameter("filter[group]") == "Turkey")
                val cursor = url.queryParameter("cursor")
                cursors += cursor
                if (cursor == null) """{"items":[
                    {"id":"1","name":"A TV","type":"live","tags":["Turkey"],"url":"https://kool.ws/live/play/1"},
                    {"id":"2","name":"Film","type":"movie","tags":["Turkey"],"url":"https://kool.ws/live/play/2"},
                    {"id":"3","name":"Dizi","type":"series","tags":["Turkey"],"url":"https://kool.ws/live/play/3"},
                    {"id":"4","name":"Other","type":"live","tags":["Italy"],"url":"https://kool.ws/live/play/4"},
                    {"id":"5","name":"VOD","type":"live","tags":["Turkey"],"url":"https://kool.ws/vod/play/5"}
                ],"nextCursor":"300"}""" else nextPage
            }
            "/live/resolve" -> {
                check(url.queryParameter("url") == "https://kool.ws/live/play/9")
                resolves++
                """{"url":"http://media.example/$resolves.m3u8","format":"hls","live":$live}"""
            }
            "/$resolves.m3u8" -> {
                check(live && url.host == "media.example")
                "#EXTM3U\n#EXTINF:6,\npart.ts\n$end"
            }
            else -> error("unexpected KOOL request: $url")
        }
        Page(url, result.encodeToByteArray())
    })
    val rows = catalog.stations(Site.KOOL)
    check(rows.map { it.title } == listOf("A TV", "Z TV"))
    val key = rows.last().key
    check(key == "$CATALOG/KOOL/9")
    repeat(2) { check(catalog.resolve(key).url.encodedPath == "/${it + 1}.m3u8") }
    end = "#EXT-X-ENDLIST"
    check(runCatching { catalog.resolve(key) }.exceptionOrNull() is IOException)
    live = false
    end = ""
    check(runCatching { catalog.resolve(key) }.exceptionOrNull() is IOException)
    check(cursors == listOf(null, "300"))
    for (bad in listOf("""{"items":[],"nextCursor":"300"}""", "<html>error</html>")) {
        nextPage = bad
        check(runCatching { catalog.stations(Site.KOOL, true) }.exceptionOrNull() is IOException)
        check(catalog.stations(Site.KOOL) == rows)
    }
    println("PASS: KOOL Turkey A-Z, live only, pagination, cache, fresh HLS")
}

private fun checkInterceptor() {
    val ts = ByteArray(188*4) { if (it%188==0) 0x47 else 0 }
    val png = byteArrayOf(-119,80,78,71,13,10,26,10,0)
    val list = "#EXTM3U\n#EXTINF:6,\nchunk\n".encodeToByteArray()
    var calls = 0
    var content = list
    val client = OkHttpClient.Builder().addInterceptor(SelcukInterceptor { bytes ->
        check(bytes.contentEquals(png)); calls++; ts
    }).addInterceptor { c ->
        Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("Content-Type", "image/png").body(content.toResponseBody()).build()
    }.build()
    for (sample in listOf(list,ts,png)) {
        content = sample
        val request = Request.Builder().url("https://media.example/part").build()
        client.newCall(request).execute().use { r ->
            check(r.body!!.bytes().contentEquals(if(sample===png) ts else sample))
            if(sample===png) check(r.header("Content-Type")=="video/mp2t")
        }
    }
    check(calls==1)
    println("PASS: interceptor leaves playlist/TS unchanged and routes PNG only")

    // JPEG header, then TS. The header may contain 0x47 bytes that are not a TS start.
    val header = byteArrayOf(-1,-40,-1,-64,0x47,0,0) + ByteArray(790) + byteArrayOf(-1,-39)
    val wrapped = header + ts
    val patron = OkHttpClient.Builder().addInterceptor(PatronInterceptor()).addInterceptor { c ->
        Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("Content-Type", "image/jpeg").body(content.toResponseBody()).build()
    }.build()
    for (sample in listOf(list, ts, wrapped)) {
        content = sample
        patron.newCall(Request.Builder().url("https://media.example/part.jpg").build()).execute().use { r ->
            check(r.body!!.bytes().contentEquals(if (sample === wrapped) ts else sample))
            if (sample === wrapped) check(r.header("Content-Type") == "video/mp2t")
        }
    }
    content = header + ByteArray(188 * 4)
    check(runCatching { patron.newCall(Request.Builder().url("https://media.example/x").build()).execute() }.exceptionOrNull() is IOException)
    println("PASS: JPEG-wrapped TS unwrapped, playlist/TS unchanged, non-TS rejected")
}

private suspend fun livePatron() {
    val web = Web()
    val catalog = Catalog(web)
    val channels = catalog.stations(Site.PATRONSPOR)
    println("PATRONSPOR: ${channels.size} channels, ${channels.take(4).joinToString { "${it.title} (${it.id})" }} ...")
    val client = OkHttpClient.Builder().addInterceptor(PatronInterceptor()).build()
    var passed = 0
    for (ch in channels.take(5)) {
        try {
            val stream = catalog.resolve(ch.key)
            val list = web.playlist(stream)
            val part = list.text().lines().map { it.trim() }.last { it.isNotEmpty() && !it.startsWith("#") }
            val req = Request.Builder().url(list.url.resolve(part)!!).header("Referer", stream.referer.toString())
            stream.headers.forEach { (k, v) -> req.header(k, v) }
            client.newCall(req.build()).execute().use { res ->
                check(res.isSuccessful) { "HTTP ${res.code}" }
                val ts = res.body!!.bytes()
                check(ts.size % 188 == 0 && (ts.indices step 188).all { ts[it].toInt() == 0x47 })
                println("PASS: PATRONSPOR ${ch.title}: ${stream.url.host} -> ${ts.size} TS bytes")
                passed++
            }
        } catch (e: Exception) { println("LIVE PATRONSPOR ${ch.title}: FAILED ${e.message}") }
    }
    // Single channels can be off air; the source is broken only if none of the samples play.
    check(passed > 0) { "PATRONSPOR: hiçbir örnek kanal oynatılamadı" }
}

/** Android's ICU regex rejects some patterns desktop Java accepts (e.g. a bare `}` or `]`).
 *  Returns an error message or null. Conservative: requires every literal bracket/brace escaped. */
private fun icuStrictError(p: String): String? {
    var i = 0
    var inClass = false
    val quantifier = Regex("""\{\d+(,\d*)?\}""")
    while (i < p.length) {
        val c = p[i]
        when {
            c == '\\' -> i++ // skip escaped char
            inClass && c == '[' -> return "kaçışsız '[' karakter sınıfı içinde (index $i)"
            inClass && c == ']' -> inClass = false
            c == '[' -> {
                inClass = true
                if (p.startsWith("[]", i) || p.startsWith("[^]", i)) return "boş/']' ile başlayan sınıf (index $i)"
                if (p.startsWith("[^", i)) i++
            }
            !inClass && c == ']' -> return "kaçışsız ']' (index $i)"
            !inClass && c == '{' -> {
                val m = quantifier.find(p, i)
                if (m == null || m.range.first != i) return "kaçışsız '{' (index $i)"
                i = m.range.last
            }
            !inClass && c == '}' -> return "kaçışsız '}' (index $i)"
        }
        i++
    }
    return if (inClass) "kapanmamış karakter sınıfı" else null
}

private fun checkPatterns() {
    for (r in Patterns.all) icuStrictError(r.pattern)?.let { error("Android regex hatası: ${r.pattern} -> $it") }
    // Known-bad samples must be caught by the checker itself.
    for (bad in listOf("""\{[^{}]*}""", """\[(.*?)]""", "a{b")) check(icuStrictError(bad) != null) { "denetim kaçırdı: $bad" }
    // No regex may be defined outside Patterns (so every one is checked above).
    val defined = File("src").listFiles { f -> f.extension == "kt" }!!.sumOf { Regex("""\bRegex\(""").findAll(it.readText()).count() }
    check(defined == Patterns.all.size) { "src içinde Patterns dışında Regex var: $defined != ${Patterns.all.size}" }
    println("PASS: ${Patterns.all.size} regex Android (ICU) kurallarına uygun")
}

private fun checkChannelArtwork() {
    val origin = "https://tv.example/".toHttpUrl()
    val title = "Çağrı TV & Haber + #HD"
    val stations = Site.values().map { site -> Station(site, "test", title, origin, origin) }
    val backgrounds = stations.map { station ->
        val url = station.artworkUrl().toHttpUrl()
        check(url.isHttps && url.host == "placehold.co")
        check(url.pathSegments.first() == "400x600" && url.pathSegments.last() == "FFFFFF.png")
        val source = if (station.site == Site.SELCUKSPORT) "SELCUK" else station.site.name
        check(url.queryParameter("text") == "$source\\n$title")
        check(url.queryParameter("font") == "roboto")
        check(url.queryParameterNames == setOf("text", "font") && url.fragment == null)
        check(station.copy(id = "new", page = origin.resolve("/other")!!).artworkUrl() == url.toString())
        check(station.copy(title = "Other TV").artworkUrl() != url.toString())
        url.pathSegments[1]
    }
    check(backgrounds.toSet().size == stations.size)
    val multiLine = stations.first().copy(title = "  Çağrı\\nTV\\nHaber  ")
    check(multiLine.artworkUrl().toHttpUrl().queryParameter("text") == "SELCUK\\nÇağrı TV Haber")
    println("PASS: channel artwork format, encoding, distinct colors, and stable cache URLs")
}

fun main(args: Array<String>) = runBlocking {
    checkPatterns()
    checkChannelArtwork()
    checkInterceptor()
    checkKool()
    checkInat()
    val fetch=Fixture()
    var clock=0L
    val catalog=Catalog(fetch) { clock }
    val expected = mapOf(
        Site.SELCUKSPORT to "https://cdn.example/live/tv/playlist.m3u8",
        Site.ARDASPOR to "https://a.example/one.m3u8",
        Site.MAHSUNSPORTS to "https://good.example/live/androstreamliveabc.m3u8",
        Site.PATRONSPOR to "https://cdn2.example/live/tv/mono.m3u8"
    )
    for ((site, url) in expected) {
        val station=catalog.stations(site).single()
        check(station.title=="TV 1")
        check(catalog.resolve(station.key).url.toString()==url)
        check(fetch.calls.count { it==site.entry }==1)
    }
    run {
        val stream = catalog.resolve(catalog.stations(Site.PATRONSPOR).single().key)
        check(stream.referer.toString() == "https://p.example/")
        check(stream.headers["Origin"] == "https://p.example" && stream.headers["Sec-Fetch-Mode"] == "cors")
        check(stream.headers.keys.containsAll(listOf("User-Agent", "Accept-Language")))
    }
    val key=catalog.stations(Site.ARDASPOR).single().key
    clock=601_000_000_000L
    fetch.domain="new.example"
    check(catalog.station(key)?.page?.host==fetch.domain)
    // The landing domain changes: the new one is read from the entry page again.
    fetch.patron="p2.example"
    check(catalog.station("$CATALOG/PATRONSPOR/tv")?.origin?.host==fetch.patron)
    fetch.mahsun = "m2.example"
    val tvKey = "$CATALOG/MAHSUNSPORTS/androstreamliveabc"
    val tv = catalog.station(tvKey)!!
    check(tv.page.host == fetch.mahsun && tv.origin.host == fetch.mahsun)
    fetch.brokenProgram = true
    check(runCatching { catalog.station(tvKey, force = true) }.exceptionOrNull() is IOException)
    clock += 601_000_000_000L
    check(catalog.station(tvKey) == tv)
    check(catalog.station("https://other.invalid/ARDASPOR/one")==null)
    check(runCatching { SelcukConfig.bases(byteArrayOf(10,127)) }.exceptionOrNull() is IOException)
    println("PASS: four categories, TV-only, HLS, failover, TTL, invalid config")
    val fixture = args.indexOf("--fixtures")
    if (fixture >= 0) {
        val root = File(args[fixture+1])
        val offline = Fetch { url, _ ->
            val file = when {
                url.toString() == Site.SELCUKSPORT.entry -> "selcuk.html"
                url.encodedPath == "/" -> "selmain.html"
                url.encodedPath == "/api/config" -> "cfg.bin"
                url.encodedPath.endsWith(".m3u8") -> "pl.m3u8"
                else -> error("unexpected fixture URL $url")
            }
            Page(url, File(root,file).readBytes())
        }
        val saved = Catalog(offline)
        val rows = saved.stations(Site.SELCUKSPORT)
        val media = saved.resolve(rows.first().key)
        check(media.url.encodedPath.endsWith("/playlist.m3u8"))
        println("PASS: saved Selçuk website ${rows.size} channels, config and HLS")
        val seg = File(root, "seg.bin").readBytes()
        repeat(3) {
            val t0 = System.nanoTime()
            val ts = Wpng.decode(seg)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(ts).joinToString("") { "%02x".format(it) }
            check(sha == "1dece7274d9c02bd1ae8f16ed5f185397ff109ce10191cf0a5cf0addc3f43477") { "WPNG sha $sha" }
            println("PASS: pure Kotlin WPNG -> ${ts.size} TS bytes, ${ms} ms (desktop JVM)")
        }
        // Tampering must be rejected by Poly1305, not produce garbage video.
        val img = Wpng.readPng(seg)
        check(img.rgb.size == 2100660)
        val bad = seg.copyOf(); bad[bad.size / 2] = (bad[bad.size / 2].toInt() xor 1).toByte()
        check(runCatching { Wpng.decode(bad) }.isFailure)
        println("PASS: tampered segment rejected")
    }
    // Connection failure -> fallback is used; the fallback's page is returned.
    run {
        var used = false
        val dead = "https://127.0.0.1:1/".toHttpUrl()
        val page = Web { u, _ -> used = true; Page(u, "ok".encodeToByteArray()) }.get(dead, null)
        check(used && page.text() == "ok")
        println("PASS: connection failure retried with split TLS")
    }
    if (args.contains("--live-inat")) liveInat()
    if (args.contains("--live-patron")) livePatron()
    if (args.contains("--live-kool")) {
        val live = Catalog(Web())
        val channels = live.stations(Site.KOOL)
        println("KOOL: ${channels.size} channels, ${channels.first().title} ... ${channels.last().title}")
        for (name in listOf("24", "TRT 1")) {
            val channel = channels.first { it.title.substringBefore(" (") == name }
            val stream = live.resolve(channel.key)
            println("PASS: KOOL ${channel.title} live HLS (${stream.url.scheme})")
        }
    }
    if (args.contains("--live")) {
        // The development network blocks the entry host like the phone's ISP: plain TLS must fail,
        // SSLEngine split TLS must succeed. Shows the fallback is actually what makes it work.
        val entry = Site.SELCUKSPORT.entry.toHttpUrl()
        val plain = runCatching { Web { _, _ -> throw IOException("fallback disabled") }.get(entry, null) }
        val split = runCatching { SplitTls.get(entry, null) }
        println("ENTRY plain TLS: ${if (plain.isSuccess) "OK (engel yok)" else "engelli -> " + plain.exceptionOrNull()?.message?.take(60)}")
        println("ENTRY split TLS (SSLEngine): ${split.map { "OK " + it.bytes.size + " bayt, 'Site Giriş' var: " + fold(it.text()).contains("site giris") }.getOrElse { "FAILED " + it.message }}")
        // Mobile operators answer blocked names with a block-server IP; DoH must return the real one.
        val doh = runCatching { SplitTls.resolve(entry.host) }
        println("DOH ${entry.host}: ${doh.map { l -> l.joinToString { it.hostAddress ?: "?" } }.getOrElse { "FAILED " + it.message }}")
        // An untrusted certificate must be rejected and the error must name the certificate.
        val bad = runCatching { SplitTls.get("https://self-signed.badssl.com/".toHttpUrl(), null) }
        val badMsg = bad.exceptionOrNull()?.message.orEmpty()
        check(bad.isFailure) { "untrusted certificate accepted" }
        println("UNTRUSTED CERT: ${if (badMsg.contains("sertifika:")) "PASS reddedildi, mesaj: " + badMsg.take(140) else "FAILED mesajda sertifika yok: " + badMsg.take(140)}")
        val live = Catalog(Web())
        for (site in Site.values()) {
            try {
                val channels = live.stations(site)
                val stream = live.resolve(channels.first().key)
                println("$site: ${channels.size}, ${channels.first().title}: HLS ${stream.url.host}")
            } catch (e: Exception) { println("$site: FAILED ${e.message}") }
        }
        // Real Selçuk segments: fetch the newest part of a few channels and convert it.
        val web = Web()
        val sel = runCatching { live.stations(Site.SELCUKSPORT) }.getOrDefault(emptyList())
        for (ch in sel.take(4)) {
            try {
                val stream = live.resolve(ch.key)
                val list = web.get(stream.url, stream.referer)
                val part = list.text().lines().map { it.trim() }.last { it.isNotEmpty() && !it.startsWith("#") }
                val seg = web.get(list.url.resolve(part)!!, stream.referer).bytes
                val png = seg.size > 8 && seg[0].toInt() == -119 && seg[1].toInt() == 80
                val ts = if (png) Wpng.decode(seg) else seg
                check(ts.size % 188 == 0 && (ts.indices step 188).all { ts[it].toInt() == 0x47 })
                println("LIVE ${ch.title}: ${list.url.host} -> ${if (png) "WPNG" else "TS"} ${seg.size} -> ${ts.size} TS bytes OK")
            } catch (e: Exception) { println("LIVE ${ch.title}: FAILED ${e.message}") }
        }
    }
    Unit
}
