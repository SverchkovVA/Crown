package ru.crown.finance.pairing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

internal class TrustedComputers(context: Context) {
    private val settings = context.getSharedPreferences("trusted-lan-computers", Context.MODE_PRIVATE)

    fun computers(): List<PairedComputer> = settings.getStringSet("peers", emptySet()).orEmpty()
        .map(PairedComputer::parse).sortedBy(PairedComputer::address)

    fun remember(computer: PairedComputer) {
        val updated = computers().filterNot { it.pin == computer.pin } + computer
        require(updated.size <= 32)
        save(updated)
    }

    fun forget(computer: PairedComputer) {
        val store = deviceStore()
        store.deleteEntry(alias(computer))
        save(computers().filterNot { it.pin == computer.pin })
    }

    private fun save(computers: List<PairedComputer>) {
        check(settings.edit().putStringSet("peers", computers.map(PairedComputer::storedText).toSet()).commit())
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

private fun deviceStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

private fun alias(computer: PairedComputer) = "crown.lan.peer.${computer.pin}"
