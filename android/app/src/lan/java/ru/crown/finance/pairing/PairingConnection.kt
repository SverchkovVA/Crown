package ru.crown.finance.pairing

import ru.crown.finance.ledger.BookSyncSnapshot
import ru.crown.finance.ledger.BookCopy
import ru.crown.finance.ledger.MAX_BOOK_COPY_BYTES
import android.content.Context
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal class PairingConnection(
    private val context: Context,
    private val computer: PairedComputer,
) : Closeable {
    private val raw = Socket()
    private lateinit var secure: SSLSocket
    private lateinit var read: DataInputStream

    private fun open() {
        val tls = SSLContext.getInstance("TLS")
        tls.init(null, arrayOf(PinnedComputer(computer.certificateSha256())), null)
        val endpoint = computer.endpoint()
        bindLocalSocket(context, raw, endpoint)
        raw.connect(InetSocketAddress(endpoint, computer.port), 5_000)
        val socket = tls.socketFactory.createSocket(raw, computer.address, computer.port, true) as SSLSocket
        secure = socket
        secure.soTimeout = 5_000
        secure.enabledProtocols = secure.supportedProtocols.filter {
            it == "TLSv1.3" || it == "TLSv1.2"
        }.toTypedArray()
        secure.startHandshake()
        read = DataInputStream(secure.inputStream)
    }

    fun connect(ticket: ByteArray): String {
        open()
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 2.toByte() + ticket)
        if (read.read() != 'V'.code) throw IOException("Не получен код проверки")
        val digits = ByteArray(6).also(read::readFully).toString(Charsets.US_ASCII)
        if (!digits.all { it in '0'..'9' }) throw IOException("Неверный код проверки")
        return digits
    }

    fun approve(store: TrustedComputers): String {
        secure.soTimeout = 120_000
        secure.outputStream.write('Y'.code)
        val fingerprint = authenticate(register = true)
        store.remember(computer)
        secure.outputStream.write('A'.code)
        return fingerprint
    }

    fun reconnect(store: TrustedComputers): String {
        open()
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 3.toByte())
        val fingerprint = authenticate(register = false)
        store.remember(computer)
        secure.outputStream.write('A'.code)
        return fingerprint
    }

    fun checkBookOffer() {
        open()
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 8.toByte())
        authenticate(register = false)
    }

    fun openBookOffer(): String {
        open()
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 4.toByte())
        authenticate(register = false)
        val size = read.readUnsignedShort()
        require(size in 1..400)
        val label = ByteArray(size).also(read::readFully).decodeToString(throwOnInvalidSequence = true)
        require(label.length <= 100 && label.isNotBlank() && label.none { it < ' ' })
        return label
    }

    fun declineBook() {
        secure.outputStream.write('N'.code)
    }

    fun receiveBook(title: String): BookCopy {
        secure.soTimeout = 30_000
        secure.outputStream.write('Y'.code)
        val size = read.readInt()
        require(size in 1..MAX_BOOK_COPY_BYTES)
        val bytes = ByteArray(size)
        try {
            read.readFully(bytes)
            return BookCopy.read(bytes).also { require(it.ledger.title == title) }
        } finally {
            bytes.fill(0)
        }
    }

    fun sendBook(title: String, payload: ByteArray, allowed: () -> Boolean) {
        open()
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 5.toByte())
        authenticate(register = false)
        val label = title.toByteArray(Charsets.UTF_8)
        require(label.size in 1..400 && payload.size in 1..MAX_BOOK_COPY_BYTES)
        val outgoing = DataOutputStream(secure.outputStream)
        require(allowed()) { "Доступ компьютера к книге отозван." }
        outgoing.writeShort(label.size)
        outgoing.write(label)
        secure.soTimeout = 120_000
        if (read.read() != 'Y'.code) throw IOException("Компьютер не подтвердил приём книги.")
        require(allowed()) { "Доступ компьютера к книге отозван." }
        outgoing.writeInt(payload.size)
        outgoing.write(payload)
        if (read.read() != 'A'.code) throw IOException("Компьютер не подтвердил сохранение книги.")
    }

    suspend fun exchangeVersions(
        snapshot: BookSyncSnapshot, allowed: () -> Boolean, merge: suspend (ByteArray) -> String,
    ): String {
        open()
        val hello = "CROWN-LAN".toByteArray(Charsets.US_ASCII)
        secure.outputStream.write(hello + 7.toByte())
        authenticate(register = false)
        val remote = UUID(read.readLong(), read.readLong()).toString()
        val outgoing = DataOutputStream(secure.outputStream)
        if (remote != snapshot.family || !allowed()) {
            outgoing.write('N'.code)
            throw IllegalArgumentException("На устройствах открыты разные книги или доступ отозван.")
        }
        secure.soTimeout = 110_000
        outgoing.write('Y'.code)
        val size = read.readInt()
        require(size in 1..MAX_BOOK_COPY_BYTES)
        val bytes = ByteArray(size)
        val result = try {
            read.readFully(bytes)
            require(allowed()) { "Доступ компьютера к книге отозван." }
            merge(bytes)
        } finally {
            bytes.fill(0)
        }
        outgoing.write('A'.code)
        require(allowed()) { "Доступ компьютера к книге отозван." }
        outgoing.writeInt(snapshot.payload.size)
        outgoing.write(snapshot.payload)
        if (read.read() != 'A'.code) throw IOException("Windows не подтвердила приём версий.")
        return result
    }

    fun confirmBookSaved() {
        secure.outputStream.write('A'.code)
    }

    private fun authenticate(register: Boolean): String {

        if (read.read() != 'P'.code) throw IOException("Компьютер не прислал запрос проверки")
        secure.soTimeout = 5_000
        val challenge = ByteArray(32).also(read::readFully)
        val proof = signComputerChallenge(computer, challenge, register)
        secure.outputStream.write(proof.frame)
        if (read.read() != 'D'.code) throw IOException("Компьютер не подтвердил доступ")
        return proof.fingerprint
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
