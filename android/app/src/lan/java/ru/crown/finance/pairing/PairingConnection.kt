package ru.crown.finance.pairing

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal class PairingConnection(private val invitation: PairingInvite) : Closeable {
    private val raw = Socket()
    private lateinit var secure: SSLSocket
    private lateinit var read: DataInputStream

    fun connect(): String {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(PinnedComputer(invitation.certificateSha256)), null)
        raw.connect(InetSocketAddress(invitation.address, invitation.port), 5_000)
        val socket = context.socketFactory.createSocket(
            raw, invitation.address.hostAddress, invitation.port, true,
        ) as SSLSocket
        secure = socket
        secure.soTimeout = 5_000
        secure.enabledProtocols = secure.supportedProtocols.filter {
            it == "TLSv1.3" || it == "TLSv1.2"
        }.toTypedArray()
        secure.startHandshake()
        read = DataInputStream(secure.inputStream)
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 1.toByte() + invitation.ticket)
        if (read.read() != 'V'.code) throw IOException("Не получен код проверки")
        val digits = ByteArray(6).also(read::readFully).toString(Charsets.US_ASCII)
        if (digits.length != 6 || !digits.all { it in '0'..'9' }) throw IOException("Неверный код проверки")
        return digits
    }

    fun approve() {
        secure.soTimeout = 120_000
        secure.outputStream.write('Y'.code)
        if (read.read() != 'Y'.code) throw IOException("Компьютер не подтвердил сопряжение")
        secure.outputStream.write('A'.code)
    }

    override fun close() {
        runCatching { raw.close() }
        if (::secure.isInitialized) runCatching { secure.close() }
    }
}

private class PinnedComputer(private val expected: ByteArray) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Этот сеанс проверяет сертификат компьютера")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val certificate = chain?.singleOrNull() ?: throw CertificateException("Не получен сертификат компьютера")
        val actual = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        if (!MessageDigest.isEqual(expected, actual)) throw CertificateException("QR-код выпущен другим компьютером")
        certificate.checkValidity()
    }
}
