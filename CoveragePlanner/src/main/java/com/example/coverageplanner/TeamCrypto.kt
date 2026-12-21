package com.example.coverageplanner

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Team code to private channel name and encryption key. Only phones holding the code can read positions. */
object TeamCrypto {
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    fun newCode(): String {
        val r = SecureRandom()
        val sb = StringBuilder()
        for (i in 0 until 12) {
            if (i > 0 && i % 4 == 0) sb.append('-')
            sb.append(ALPHABET[r.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }

    fun normalize(code: String) = code.uppercase().filter { it.isLetterOrDigit() }

    fun validCode(code: String) = normalize(code).length >= 8

    private fun sha256hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun topic(code: String) = "cplan/" + sha256hex("topic|" + normalize(code)).take(24)

    fun key(code: String): SecretKeySpec {
        val spec = PBEKeySpec(normalize(code).toCharArray(), "coverage-planner-team-v1".toByteArray(), 60000, 256)
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(k, "AES")
    }

    fun encrypt(key: SecretKeySpec, plain: ByteArray): ByteArray {
        val iv = ByteArray(12)
        SecureRandom().nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + c.doFinal(plain)
    }

    fun decrypt(key: SecretKeySpec, data: ByteArray): ByteArray? {
        if (data.size < 12 + 16) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
            c.doFinal(data, 12, data.size - 12)
        } catch (t: Throwable) {
            null
        }
    }

    // compact position message: v1|name|lat|lon|timeMs|accuracyM
    fun pack(name: String, lat: Double, lon: Double, tMs: Long, acc: Float): ByteArray =
        "v1|%s|%.6f|%.6f|%d|%.0f".format(name.replace("|", " ").take(24), lat, lon, tMs, acc).toByteArray()

    class Pos(val name: String, val lat: Double, val lon: Double, val tMs: Long, val acc: Float)

    fun unpack(b: ByteArray): Pos? {
        val f = String(b).split("|")
        if (f.size < 6 || f[0] != "v1") return null
        return try {
            Pos(f[1], f[2].toDouble(), f[3].toDouble(), f[4].toLong(), f[5].toFloat())
        } catch (t: Throwable) {
            null
        }
    }
}
