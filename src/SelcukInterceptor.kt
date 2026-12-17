package tr.nrtv

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.decodeHex
import java.io.IOException

class SelcukInterceptor(private val decode: (ByteArray) -> ByteArray) : Interceptor {
    private val png = "89504e470d0a1a0a".decodeHex()
    private val ts = "video/mp2t".toMediaType()
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful || response.code != 200) return response
        val source = response.body?.source() ?: return response
        try {
            // Some CDNs serve MPEG-TS with an image extension. Check the signature, not the URL.
            if (!source.rangeEquals(0, png)) return response
            if (source.request(8L * 1024 * 1024 + 1)) throw IOException("WPNG segmenti çok büyük")
            val bytes = source.readByteArray()
            response.close()
            val data = decode(bytes)
            if (data.size < 564 || data.size % 188 != 0 || (data.indices step 188).any { data[it].toInt()!=0x47 }) {
                throw IOException("WPNG çıktısı MPEG-TS değil")
            }
            return response.newBuilder().removeHeader("Content-Encoding").removeHeader("Content-Range")
                .removeHeader("ETag").header("Content-Type", ts.toString()).header("Content-Length", data.size.toString())
                .body(data.toResponseBody(ts)).build()
        } catch (e: Exception) {
            response.close()
            throw if (e is IOException) e else IOException("Selçuk video dönüşümü başarısız", e)
        }
    }
}
