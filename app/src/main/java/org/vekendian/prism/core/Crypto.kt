package org.vekendian.prism.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Decrypt/encrypt for the game's `.packages` index and `gamestatus*.bin`.
 *
 * The container is a 136-byte header followed by an AES/CBC payload. The IV is
 * not stored explicitly: it is whatever 16-byte window of the header decrypts
 * to a recognised magic, which is why [decrypt] walks every offset.
 */
object Crypto {

    private val NEW_KEY = byteArrayOf(
        0xCD.toByte(), 0xBE.toByte(), 0xCD.toByte(), 0x72, 0x30, 0x85.toByte(), 0x65, 0x19,
        0x56, 0x9C.toByte(), 0x9A.toByte(), 0x92.toByte(), 0x2E, 0x2D, 0xD9.toByte(), 0x3C,
        0x7D, 0xB0.toByte(), 0x81.toByte(), 0x78, 0x79, 0x15, 0xB7.toByte(), 0x4E,
        0xBA.toByte(), 0x43, 0xBA.toByte(), 0x9C.toByte(), 0xD3.toByte(), 0x80.toByte(), 0xD2.toByte(), 0x7C
    )

    private val BIN_KEY = byteArrayOf(
        0xF6.toByte(), 0x03, 0x4B, 0x3C, 0x3E, 0x0E, 0x5F, 0x87.toByte(),
        0xE8.toByte(), 0x54, 0xC3.toByte(), 0x15, 0x7F, 0x7F, 0x24, 0x83.toByte(),
        0x7D, 0xE1.toByte(), 0x28, 0xA6.toByte(), 0x70, 0x75, 0xF0.toByte(), 0xE9.toByte(),
        0x62, 0x5B, 0xFA.toByte(), 0x41, 0xEA.toByte(), 0x4F, 0x8F.toByte(), 0x95.toByte()
    )

    private val COMPRESSION_MAGIC = byteArrayOf(
        0x98.toByte(), 0x98.toByte(), 0x99.toByte(), 0x99.toByte(),
        0x99.toByte(), 0x99.toByte(), 0x99.toByte(), 0x99.toByte()
    )

    private val GAMESTATUS_MAGIC = byteArrayOf(0x0A, 0x24)

    private const val HEADER_SIZE = 136
    private const val IV_SIZE = 16

    /** Everything needed to re-encrypt a file after it has been edited. */
    class Meta(
        val ivPos: Int,
        val iv: ByteArray,
        val key: ByteArray,
        val header: ByteArray,
        val compressed: Boolean,
        val gamestatus: Boolean
    )

    class Decrypted(val data: ByteArray, val meta: Meta)

    fun decrypt(fileData: ByteArray, gamestatus: Boolean): Decrypted? {
        if (fileData.size < HEADER_SIZE) return null
        val key = if (gamestatus) BIN_KEY else NEW_KEY
        val header = fileData.copyOfRange(0, HEADER_SIZE)
        val ciphertext = fileData.copyOfRange(HEADER_SIZE, fileData.size)

        for (pos in 0..(HEADER_SIZE - IV_SIZE)) {
            val iv = header.copyOfRange(pos, pos + IV_SIZE)
            val decrypted = try {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                cipher.doFinal(ciphertext)
            } catch (e: Exception) {
                continue
            }

            var found = false
            var finalData = decrypted
            var compressed = false

            if (gamestatus) {
                if (decrypted.startsWith(GAMESTATUS_MAGIC)) found = true
            } else if (decrypted.startsWith(COMPRESSION_MAGIC)) {
                val raw = zlibDecompress(decrypted.copyOfRange(8, decrypted.size))
                if (raw != null && looksLikeJson(raw)) {
                    finalData = raw
                    compressed = true
                    found = true
                }
            } else if (looksLikeJson(decrypted)) {
                found = true
            }

            if (found) {
                return Decrypted(
                    finalData,
                    Meta(pos, iv, key, header, compressed, gamestatus)
                )
            }
        }
        return null
    }

    fun encrypt(plainText: ByteArray, meta: Meta): ByteArray? = try {
        val payload: ByteArray = if (meta.compressed) {
            val zlib = zlibCompress(plainText) ?: return null
            ByteArray(COMPRESSION_MAGIC.size + zlib.size).also {
                System.arraycopy(COMPRESSION_MAGIC, 0, it, 0, COMPRESSION_MAGIC.size)
                System.arraycopy(zlib, 0, it, COMPRESSION_MAGIC.size, zlib.size)
            }
        } else {
            plainText
        }

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(meta.key, "AES"), IvParameterSpec(meta.iv))
        val ciphertext = cipher.doFinal(payload)

        val header = meta.header.copyOf()
        System.arraycopy(meta.iv, 0, header, meta.ivPos, IV_SIZE)

        ByteArray(header.size + ciphertext.size).also {
            System.arraycopy(header, 0, it, 0, header.size)
            System.arraycopy(ciphertext, 0, it, header.size, ciphertext.size)
        }
    } catch (e: Exception) {
        null
    }

    fun md5Hex(input: String): String = try {
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .toHex()
    } catch (e: Exception) {
        ""
    }

    private fun zlibCompress(data: ByteArray): ByteArray? = try {
        val deflater = Deflater(6, false)
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        out.toByteArray()
    } catch (e: Exception) {
        null
    }

    private fun zlibDecompress(data: ByteArray): ByteArray? {
        return try {
            val inflater = Inflater(false)
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var stalled = false
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        stalled = true
                        break
                    }
                } else {
                    out.write(buf, 0, count)
                }
            }
            inflater.end()
            if (stalled) null else out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    private fun looksLikeJson(data: ByteArray): Boolean {
        if (data.size < 4 || data[0] != '{'.code.toByte()) return false
        return try {
            JSONObject(String(data, Charsets.UTF_8))
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun ByteArray.startsWith(magic: ByteArray): Boolean {
        if (size < magic.size) return false
        for (i in magic.indices) if (this[i] != magic[i]) return false
        return true
    }
}
