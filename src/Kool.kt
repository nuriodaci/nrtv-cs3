package tr.nrtv

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject

internal object Kool {
    private val origin = Site.KOOL.entry.toHttpUrl()

    private fun api(path: String) = origin.newBuilder()
        .addPathSegments("live/$path")
        .addQueryParameter("region", "TR")
        .addQueryParameter("language", "tr")

    private fun json(web: Fetch, url: HttpUrl): JSONObject = try {
        JSONObject(web.get(url, origin).text())
    } catch (e: JSONException) {
        throw IOException("KOOL: geçersiz JSON yanıtı", e)
    }

    fun stations(web: Fetch): List<Station> {
        // Preserve the site's A-Z order across pages, including numbered and accented names.
        val catalog = api("catalog/live/channels.json")
            .addQueryParameter("sort", "name")
            .addQueryParameter("filter[group]", "Turkey")
            .build()
        val rows = mutableListOf<Station>()
        val cursors = mutableSetOf<String>()
        var url = catalog
        while (true) {
            val page = json(web, url)
            val items = page.optJSONArray("items") ?: throw IOException("KOOL: kanal listesi bulunamadı")
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                if (item.optString("type") != "live") continue
                val tags = item.optJSONArray("tags") ?: continue
                if ((0 until tags.length()).none { tags.optString(it) == "Turkey" }) continue
                if (item.isNull("id")) continue
                val id = item.optString("id")
                val title = (item.opt("name") as? String)?.trim() ?: continue
                val play = item.optString("url").toHttpUrlOrNull() ?: continue
                if (play.root() != origin || play.encodedPath != "/live/play/$id") continue
                rows += Station(Site.KOOL, id, title, play, origin)
            }
            if (page.isNull("nextCursor")) return rows
            val next = page.optString("nextCursor")
            if (next.isBlank()) return rows
            if (!cursors.add(next) || cursors.size > 32) throw IOException("KOOL: geçersiz sayfalama")
            url = catalog.newBuilder().addQueryParameter("cursor", next).build()
        }
    }

    fun resolve(web: Fetch, ch: Station): HttpUrl {
        val url = api("resolve").addQueryParameter("url", ch.page.toString()).build()
        val result = json(web, url)
        if (!result.optBoolean("live") || result.optString("format") != "hls") {
            throw IOException("KOOL: canlı HLS yayını bulunamadı")
        }
        return result.optString("url").toHttpUrlOrNull() ?: throw IOException("KOOL: yayın adresi geçersiz")
    }
}
