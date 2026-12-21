package com.tvremote.app

import android.content.Context
import android.util.Base64
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * Manages the 2048-bit RSA keypair used for ADB authentication.
 * Persists keys in SharedPreferences so the TV's "Always allow" authorization is preserved.
 */
class AdbCrypto(context: Context) {

    private val prefs = context.getSharedPreferences("adb_crypto", Context.MODE_PRIVATE)
    val keyPair: KeyPair = loadOrGenerateKeyPair()

    private fun loadOrGenerateKeyPair(): KeyPair {
        val privB64 = prefs.getString("private_key", null)
        val pubB64 = prefs.getString("public_key", null)
        if (privB64 != null && pubB64 != null) {
            try {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP)))
                val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP)))
                return KeyPair(pub, priv)
            } catch (_: Exception) {
                // Regenerate if corrupted
            }
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        prefs.edit()
            .putString("private_key", Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
            .putString("public_key", Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP))
            .apply()
        return kp
    }

    /**
     * Signs the 20-byte ADB AUTH token using PKCS#1 v1.5 with SHA-1 DigestInfo prefix.
     */
    fun signToken(token: ByteArray): ByteArray {
        val privateKey: PrivateKey = keyPair.private
        val payload = SHA1_DIGEST_INFO_PREFIX + token
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(payload)
    }

    /**
     * Encodes the RSA public key into Android adbd's expected binary struct + Base64 + label.
     */
    fun getAdbPublicKeyPayload(): ByteArray {
        val pub = keyPair.public as RSAPublicKey
        val adbKeyBytes = encodeAdbPublicKey(pub)
        val b64 = Base64.encodeToString(adbKeyBytes, Base64.NO_WRAP)
        return "$b64 tvremote@android\u0000".toByteArray(Charsets.UTF_8)
    }

    private fun encodeAdbPublicKey(pub: RSAPublicKey): ByteArray {
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n = pub.modulus
        val r = BigInteger.ONE.shiftLeft(KEY_LENGTH_WORDS * 32)
        val rr = r.multiply(r).mod(n)

        val n0inv = r32.subtract(n.modInverse(r32)).toInt()

        val buf = ByteBuffer.allocate(4 + 4 + KEY_LENGTH_WORDS * 4 + KEY_LENGTH_WORDS * 4 + 4)
            .order(ByteOrder.LITTLE_ENDIAN)

        buf.putInt(KEY_LENGTH_WORDS)
        buf.putInt(n0inv)

        var remN = n
        for (i in 0 until KEY_LENGTH_WORDS) {
            val divRem = remN.divideAndRemainder(r32)
            buf.putInt(divRem[1].toInt())
            remN = divRem[0]
        }

        var remRR = rr
        for (i in 0 until KEY_LENGTH_WORDS) {
            val divRem = remRR.divideAndRemainder(r32)
            buf.putInt(divRem[1].toInt())
            remRR = divRem[0]
        }

        buf.putInt(pub.publicExponent.toInt())
        return buf.array()
    }

    companion object {
        private const val KEY_LENGTH_WORDS = 64 // 2048 bits / 32

        private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
    }
}
