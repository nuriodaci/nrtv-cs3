package tr.nrtv

import java.io.FilterOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** Mirrors the Go client's initial write behavior. Used only on a reset at the
 * original Selçuk entry URL. OkHttp still does TLS and hostname verification. */
internal object EntrySockets : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        private val output by lazy {
            val socketOut = super.getOutputStream()
            object : FilterOutputStream(socketOut) {
                private var first = true
                @Synchronized override fun write(bytes: ByteArray, off: Int, len: Int) {
                    val isHello = first && len > 5 && bytes[off].toInt() == 22
                    first = false
                    if (!isHello) return out.write(bytes, off, len)
                    out.write(bytes, off, 5)
                    out.flush()
                    Thread.sleep(5)
                    out.write(bytes, off + 5, len - 5)
                }
            }
        }
        override fun getOutputStream(): OutputStream = output
    }
    override fun createSocket(host: String, port: Int) = Socket(host, port)
    override fun createSocket(host: InetAddress, port: Int) = Socket(host, port)
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = Socket(host, port, local, localPort)
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = Socket(host, port, local, localPort)
}
