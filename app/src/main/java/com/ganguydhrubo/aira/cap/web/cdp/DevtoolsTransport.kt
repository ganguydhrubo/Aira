package com.ganguydhrubo.aira.cap.web.cdp

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.ganguydhrubo.aira.core.cap.web.cdp.CdpStream
import com.ganguydhrubo.aira.core.cap.web.cdp.CdpTransport
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Two ways to connect to this process's WebView debugging socket. The endpoint is just an abstract socket name.
 * The time limit of reads and writes is managed by the protocol layer (at the limit the stream is closed and blocked reads and writes return with it), and no socket timeout is set here.
 */
internal class DirectTransport : CdpTransport {
    override fun open(endpoint: String): CdpStream {
        val s = LocalSocket()
        try {
            s.connect(LocalSocketAddress(endpoint, LocalSocketAddress.Namespace.ABSTRACT))
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
        return object : CdpStream {
            override val input: InputStream = s.inputStream
            override val output: OutputStream = s.outputStream
            override fun close() {
                runCatching { s.shutdownInput() }
                runCatching { s.shutdownOutput() }
                s.close()
            }
        }
    }
}

/** Connect through someone else (the built-in helper, shell identity): after [relay] connects it hands the socket back; when the relaying side is not there it throws IOException. */
internal class RelayTransport(
    private val relay: (String) -> ParcelFileDescriptor?,
) : CdpTransport {
    override fun open(endpoint: String): CdpStream {
        val pfd = try {
            relay(endpoint)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("phone helper could not relay: ${e.message}", e)
        } ?: throw IOException("phone helper refused or could not connect $endpoint")
        return FdStream(pfd)
    }
}

/** The socket fd handed back. On close it first does shutdown, so a thread blocked on a read returns. */
private class FdStream(private val pfd: ParcelFileDescriptor) : CdpStream {
    override val input: InputStream = FileInputStream(pfd.fileDescriptor)
    override val output: OutputStream = FileOutputStream(pfd.fileDescriptor)

    override fun close() {
        runCatching { Os.shutdown(pfd.fileDescriptor, OsConstants.SHUT_RDWR) }
        pfd.close()
    }
}
