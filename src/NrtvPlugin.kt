package tr.nrtv

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Interceptor
import java.io.IOException

private const val NRTV_LOGO = "https://raw.githubusercontent.com/nuriodaci/nrtv-cs3/main/output/imagegen/nrtv.png"

@CloudstreamPlugin
class NrtvPlugin : BasePlugin() {
    override fun load() = registerMainAPI(Nrtv(Catalog(Web())))
}

class Nrtv(private val catalog: Catalog) : MainAPI() {
    override var name = "NRTV"
    override var mainUrl = CATALOG
    override var lang = "tr"
    override val hasMainPage = true
    override val hasChromecastSupport = false
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Live)
    override val mainPage = Site.values().map { mainPage(it.name, it.name, true) }

    private fun card(ch: Station, includeSource: Boolean = false) = newLiveSearchResponse(
        if (includeSource) "${ch.title} · ${ch.site.name}" else ch.title, ch.key, fix = false
    ) { posterUrl = ch.artworkUrl() }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
        val channels = try {
            catalog.stations(Site.valueOf(request.data)).map { card(it) }
        } catch (e: IOException) {
            // Show the reason instead of an empty row, so problems can be reported.
            throw ErrorLoadingException("${request.name}: ${e.message}")
        }
        return newHomePageResponse(request, channels, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> = coroutineScope {
        val q = fold(query)
        Site.values().map { site -> async {
            try {
                catalog.stations(site).filter { q in fold("${it.title} ${site.name}") }.map { card(it, true) }
            } catch (_: IOException) { emptyList() }
        } }.awaitAll().flatten()
    }

    override suspend fun load(url: String): LoadResponse? {
        val ch = catalog.station(url) ?: return null
        return newLiveStreamLoadResponse(ch.title, ch.key, ch.key) {
            posterUrl = ch.artworkUrl()
            logoUrl = NRTV_LOGO
            plot = "${ch.site.name} · Canlı TV"
        }
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit
    ): Boolean {
        val stream = catalog.resolve(data)
        callback(newExtractorLink(this.name, stream.site.name, stream.url.toString(), ExtractorLinkType.M3U8) {
            referer = stream.referer?.toString().orEmpty()
            headers = stream.headers
        })
        return true
    }

    // Only sources with wrapped segments are converted, on the device, in pure Kotlin.
    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? = when (extractorLink.name) {
        Site.SELCUKSPORT.name -> SelcukInterceptor(Wpng::decode)
        Site.PATRONSPOR.name -> PatronInterceptor()
        else -> null
    }
}
