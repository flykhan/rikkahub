package me.rerere.rikkahub.data.sync

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 备份里的敏感值加密（环境变量等）。
 *
 * 用用户设置的备份密码派生密钥，PBKDF2-HMAC-SHA256 + AES-256-GCM。
 * 密码本身不写进备份，所以换机时需要在新设备上重新设置同一个密码才能解开；
 * 密码错了只影响这些值，其它备份内容照常恢复。
 */
object BackupCipher {
    private const val PREFIX = "enc:v1:"
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

    fun encrypt(plaintext: String, password: String): String {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return PREFIX +
            encoder.encodeToString(salt) + ":" +
            encoder.encodeToString(iv) + ":" +
            encoder.encodeToString(ciphertext)
    }

    /** 解密失败（密码错、数据损坏）返回 null */
    fun decrypt(value: String, password: String): String? = runCatching {
        require(password.isNotEmpty()) { "empty password" }
        require(value.startsWith(PREFIX)) { "not encrypted" }
        val parts = value.removePrefix(PREFIX).split(":")
        require(parts.size == 3) { "bad format" }
        val decoder = Base64.getDecoder()
        val salt = decoder.decode(parts[0])
        val iv = decoder.decode(parts[1])
        val ciphertext = decoder.decode(parts[2])
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }.getOrNull()

    private fun deriveKey(password: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS))
            .encoded
}
