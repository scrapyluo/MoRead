package com.mozhi.reader.core.diag.trace

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class TraceCryptoException(message: String) : Exception(message)

/**
 * 版本化口令加密：AES-256-GCM，密钥由 PBKDF2-HMAC-SHA256（210k 次）+ 16 字节 salt 派生。
 *
 * 文件布局：magic "MOTR1" (5) | version (1) | salt (16) | iv (12) | ciphertext | tag (16)
 * AAD 为 magic+version。Node 解密脚本 tools/trace/decrypt-trace.mjs 必须与此保持一致。
 */
object TraceCrypto {
    private val MAGIC = "MOTR1".toByteArray(Charsets.US_ASCII)
    private const val VERSION: Byte = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val ITERATIONS = 210_000
    private const val KEY_BITS = 256

    fun encrypt(input: InputStream, output: OutputStream, passphrase: CharArray) {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(passphrase, salt)
        try {
            output.write(MAGIC)
            output.write(VERSION.toInt())
            output.write(salt)
            output.write(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(MAGIC + byteArrayOf(VERSION))
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                cipher.update(buffer, 0, read)?.let(output::write)
            }
            output.write(cipher.doFinal())
            output.flush()
        } finally {
            key.fill(0)
        }
    }

    fun decrypt(input: InputStream, output: OutputStream, passphrase: CharArray) {
        val header = readHeader(input)
        val salt = header.copyOfRange(6, 6 + SALT_BYTES)
        val iv = header.copyOfRange(6 + SALT_BYTES, 6 + SALT_BYTES + IV_BYTES)
        val key = deriveKey(passphrase, salt)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(MAGIC + byteArrayOf(VERSION))
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                cipher.update(buffer, 0, read)?.let(output::write)
            }
            // doFinal 是 GCM 校验点；口令错误时在这里失败，decryptFile 会删除 .part。
            output.write(cipher.doFinal())
            output.flush()
        } catch (error: IOException) {
            throw TraceCryptoException("口令错误或密文损坏")
        } catch (error: Exception) {
            throw TraceCryptoException("口令错误或密文损坏")
        } finally {
            key.fill(0)
        }
    }

    fun encryptFile(input: File, output: File, passphrase: CharArray) {
        FileInputStream(input).use { source ->
            FileOutputStream(output).use { sink -> encrypt(source, sink, passphrase) }
        }
    }

    /** 先写 .part，GCM 校验通过才替换目标，错误口令不会留下半截明文。 */
    fun decryptFile(input: File, output: File, passphrase: CharArray) {
        val part = File(output.path + ".part")
        try {
            FileInputStream(input).use { source ->
                FileOutputStream(part).use { sink -> decrypt(source, sink, passphrase) }
            }
            if (output.exists()) output.delete()
            if (!part.renameTo(output)) {
                part.copyTo(output, overwrite = true)
                part.delete()
            }
        } catch (error: Throwable) {
            part.delete()
            throw error
        }
    }

    private fun readHeader(input: InputStream): ByteArray {
        val header = ByteArray(6 + SALT_BYTES + IV_BYTES)
        var offset = 0
        while (offset < header.size) {
            val read = input.read(header, offset, header.size - offset)
            if (read <= 0) throw TraceCryptoException("密文头部不完整")
            offset += read
        }
        if (!header.copyOfRange(0, 5).contentEquals(MAGIC)) {
            throw TraceCryptoException("不是墨知追踪密文")
        }
        if (header[5] != VERSION) throw TraceCryptoException("不支持的密文版本")
        return header
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, ITERATIONS, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
    }
}
