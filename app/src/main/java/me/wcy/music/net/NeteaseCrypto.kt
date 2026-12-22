package me.wcy.music.net

import android.util.Base64
import top.wangchenyan.common.utils.GsonUtils
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 网易云 weapi / eapi 加密实现。
 *
 * 纯标准库（AES + RSA + MD5），不引入额外依赖。
 * 参考：NeteaseCloudMusicApiEnhanced、Ncrust、MiniNCM。
 */
object NeteaseCrypto {
    private const val IV = "0102030405060708"
    private const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val EAPI_KEY = "e82ckenh8dichen8"
    private const val EAPI_MARK = "36cd479b6b5"
    private const val BASE62 =
        "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    /** weapi 公钥模数（1024 bit）。 */
    private const val RSA_MODULUS_HEX =
        "e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b7251" +
            "52b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e031" +
            "2ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10" +
            "b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db" +
            "0a22b8e7"
    private const val RSA_EXPONENT = 65537L

    private val random = SecureRandom()

    /**
     * weapi：双层 AES-128-CBC + 无填充 RSA。
     */
    fun weapi(data: Map<String, Any?>): Map<String, String> {
        val text = GsonUtils.toJson(data).orEmpty()
        val secretKey = buildString(16) {
            repeat(16) {
                append(BASE62[random.nextInt(BASE62.length)])
            }
        }
        val first = aesCbcBase64(text.toByteArray(Charsets.UTF_8), PRESET_KEY.toByteArray(Charsets.UTF_8))
        val second = aesCbcBase64(first.toByteArray(Charsets.UTF_8), secretKey.toByteArray(Charsets.UTF_8))
        return linkedMapOf(
            "params" to second,
            "encSecKey" to rsaEncrypt(secretKey.reversed())
        )
    }

    /**
     * eapi：MD5 签名 + AES-128-ECB，输出大写十六进制。
     *
     * @param uri 签名路径，必须是 `/api/...` 形态。
     */
    fun eapi(uri: String, data: Map<String, Any?>): String {
        val text = GsonUtils.toJson(data).orEmpty()
        val digest = md5Hex("nobody${uri}use${text}md5forencrypt")
        val payload = "$uri-$EAPI_MARK-$text-$EAPI_MARK-$digest"
        return aesEcbHex(payload.toByteArray(Charsets.UTF_8), EAPI_KEY.toByteArray(Charsets.UTF_8))
    }

    private fun aesCbcBase64(input: ByteArray, key: ByteArray): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            IvParameterSpec(IV.toByteArray(Charsets.UTF_8))
        )
        val encrypted = cipher.doFinal(input)
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    private fun aesEcbHex(input: ByteArray, key: ByteArray): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val encrypted = cipher.doFinal(input)
        return encrypted.toHexUpperCase()
    }

    private fun rsaEncrypt(secretKeyReversed: String): String {
        val message = BigInteger(1, secretKeyReversed.toByteArray(Charsets.US_ASCII))
        val modulus = BigInteger(RSA_MODULUS_HEX, 16)
        val encrypted = message.modPow(BigInteger.valueOf(RSA_EXPONENT), modulus)
        return String.format(Locale.US, "%0256x", encrypted)
    }

    private fun md5Hex(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { String.format(Locale.US, "%02x", it) }
    }

    private fun ByteArray.toHexUpperCase(): String {
        val chars = CharArray(size * 2)
        for (i in indices) {
            val value = this[i].toInt() and 0xFF
            chars[i * 2] = "0123456789ABCDEF"[value ushr 4]
            chars[i * 2 + 1] = "0123456789ABCDEF"[value and 0x0F]
        }
        return String(chars)
    }
}
