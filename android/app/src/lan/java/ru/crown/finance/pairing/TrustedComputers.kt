package ru.crown.finance.pairing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

internal class TrustedComputers(context: Context) {
    private val settings = context.getSharedPreferences("trusted-lan-computers", Context.MODE_PRIVATE)

    fun computers(): List<PairedComputer> = settings.getStringSet("peers", emptySet()).orEmpty()
        .map(PairedComputer::parse).sortedBy(PairedComputer::address)

    fun remember(computer: PairedComputer) = synchronized(monitor) {
        val updated = computers().filterNot { it.pin == computer.pin } + computer
        require(updated.size <= 32)
        save(updated)
    }

    fun forget(computer: PairedComputer) = synchronized(monitor) {
        val store = deviceStore()
        store.deleteEntry(alias(computer))
        val kept = grants().filterNot { it.startsWith("${computer.pin}:") }.toSet()
        save(computers().filterNot { it.pin == computer.pin }, kept)
    }

    fun permissions(bookId: String): Map<PairedComputer, Boolean> = synchronized(monitor) {
        val current = grants()
        computers().associateWith { grantKey(it, bookId) in current }
    }

    fun setBookAccess(computer: PairedComputer, bookId: String, allowed: Boolean) = synchronized(monitor) {
        require(computers().any { it.pin == computer.pin })
        val key = grantKey(computer, bookId)
        val before = grants()
        val updated = if (allowed) before + key else before - key
        if (updated != before) check(settings.edit().putStringSet("grants", updated).commit())
    }

    private fun grants() = settings.getStringSet("grants", emptySet()).orEmpty()

    private fun save(computers: List<PairedComputer>, grants: Set<String>? = null) {
        val editor = settings.edit().putStringSet("peers", computers.map(PairedComputer::storedText).toSet())
        if (grants != null) editor.putStringSet("grants", grants)
        check(editor.commit())
    }

    private companion object {
        val monitor = Any()
    }
}

internal data class PhoneProof(val frame: ByteArray, val fingerprint: String)

internal fun signComputerChallenge(computer: PairedComputer, challenge: ByteArray, register: Boolean): PhoneProof {
    val name = alias(computer)
    val store = deviceStore()
    if (register && !store.containsAlias(name)) {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(
            KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
        generator.generateKeyPair()
    }
    val key = store.getEntry(name, null) as KeyStore.PrivateKeyEntry
    val publicKey = key.certificate.publicKey.encoded
    val signature = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.privateKey)
        update("CROWN-LAN-DEVICE".toByteArray(Charsets.US_ASCII))
        update(2.toByte())
        update(challenge)
        sign()
    }
    check(publicKey.size in 1..160 && signature.size in 8..80)
    val fingerprint = MessageDigest.getInstance("SHA-256").digest(publicKey)
        .joinToString("") { "%02x".format(it) }
    return PhoneProof(
        byteArrayOf(publicKey.size.toByte(), signature.size.toByte()) + publicKey + signature,
        fingerprint,
    )
}

private fun grantKey(computer: PairedComputer, bookId: String): String {
    val parsed = UUID.fromString(bookId)
    require(parsed.toString() == bookId)
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("CROWN-LAN-BOOK".toByteArray(Charsets.US_ASCII))
    digest.update(1.toByte())
    digest.update(computer.certificateSha256())
    val hex = digest.digest(bookId.toByteArray(Charsets.US_ASCII)).joinToString("") { "%02x".format(it) }
    return "${computer.pin}:$hex"
}

private fun deviceStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

private fun alias(computer: PairedComputer) = "crown.lan.peer.${computer.pin}"
