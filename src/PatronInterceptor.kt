package tr.nrtv

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.decodeHex

/** Segments are MPEG-TS behind a small JPEG header. ExoPlayer only looks for TS sync in the first packet. */
class PatronInterceptor : Interceptor {
    private val jpeg = "ffd8ff".decodeHex()
    private val ts = "video/mp2t".toMediaType()

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful || response.code != 200) return response
        val source = response.body?.source() ?: return response
        try {
            // Check the signature, not the extension: playlists and plain TS pass through unchanged.
            if (!source.rangeEquals(0, jpeg)) return response
            if (source.request(16L * 1024 * 1024 + 1)) throw IOException("Video parçası çok büyük")
            val bytes = source.readByteArray()
            response.close()
            val data = unwrap(bytes)
            return response.newBuilder().removeHeader("Content-Encoding").removeHeader("Content-Range")
                .removeHeader("ETag").header("Content-Type", ts.toString()).header("Content-Length", data.size.toString())
                .body(data.toResponseBody(ts)).build()
        } catch (e: Exception) {
            response.close()
            throw if (e is IOException) e else IOException("Video parçası dönüştürülemedi", e)
        }
    }

    companion object {
        /** Returns the TS stream after the header. Every packet must start with 0x47. */
        fun unwrap(bytes: ByteArray): ByteArray {
            val last = minOf(bytes.size - 3 * 188, 64 * 1024)
            for (start in 2..last) {
                if ((bytes.size - start) % 188 != 0) continue
                if ((start until bytes.size step 188).all { bytes[it].toInt() == 0x47 }) return bytes.copyOfRange(start, bytes.size)
            }
            throw IOException("Video parçasında MPEG-TS bulunamadı")
        }
    }
}
