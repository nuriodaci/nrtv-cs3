package tr.nrtv

import okhttp3.HttpUrl

fun Station.artworkUrl(): String {
    val background = when (site) {
        Site.SELCUKSPORT -> "B45309" // orange
        Site.ARDASPOR -> "1D4ED8" // blue
        Site.MAHSUNSPORTS -> "6D28D9" // purple
        Site.KOOL -> "047857" // green
        Site.INAT -> "BE123C" // red
        Site.PATRONSPOR -> "A16207" // gold
    }
    val source = if (site == Site.SELCUKSPORT) "SELCUK" else site.name
    val channel = title.replace("\\n", " ").replace(Patterns.SPACE, " ").trim()

    // CloudStream's portrait cards center-crop. Keep a stable URL for its disk image cache.
    return HttpUrl.Builder()
        .scheme("https")
        .host("placehold.co")
        .addPathSegments("400x600/$background/FFFFFF.png")
        .addQueryParameter("text", "$source\\n$channel")
        .addQueryParameter("font", "roboto")
        .build().toString()
}
