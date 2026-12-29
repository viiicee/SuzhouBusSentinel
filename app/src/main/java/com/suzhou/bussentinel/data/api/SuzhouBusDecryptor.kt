package com.suzhou.bussentinel.data.api

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DecryptionHeaderMissingException(val header: String) : IOException("缺少响应头 $header")

/** The documented wire format uses the ASCII hexadecimal digest, not the raw digest. */
object SuzhouBusDecryptor {
    private fun required(value: String?, name: String): String =
        value?.trim()?.takeIf(String::isNotEmpty) ?: throw DecryptionHeaderMissingException(name)

    fun decrypt(bodyBase64: String, ivBase64: String?, nonce: String?, timestamp: String?): String {
        val iv = decode(required(ivBase64, "x-encryption-iv"))
        val responseNonce = required(nonce, "nonce")
        val responseTime = required(timestamp, "timestamp")
        require(iv.size == 16) { "响应 IV 长度无效" }
        val digest = MessageDigest.getInstance("MD5")
            .digest("$responseNonce\$$responseTime".toByteArray(Charsets.UTF_8))
        val key = digest.joinToString("") { "%02x".format(it) }.toByteArray(Charsets.US_ASCII)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(decode(bodyBase64)).toString(Charsets.UTF_8)
    }

    private fun decode(text: String) = Base64.getDecoder().decode(text.filterNot(Char::isWhitespace))
}
