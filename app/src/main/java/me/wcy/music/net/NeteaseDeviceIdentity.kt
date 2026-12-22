package me.wcy.music.net

import android.util.Base64
import me.wcy.music.storage.preference.ConfigPreferences
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * 网易云各通道所需的持久设备身份。
 *
 * 一台设备一套身份，登出也不更换；逐请求随机 deviceId 是风控画像里的异常特征。
 */
object NeteaseDeviceIdentity {
    private const val HEX = "0123456789abcdef"
    private val random = SecureRandom()

    val deviceId: String
        get() = ConfigPreferences.neteaseDeviceId.ifEmpty {
            synchronized(this) {
                ConfigPreferences.neteaseDeviceId.ifEmpty {
                    randomHex(32).also { ConfigPreferences.neteaseDeviceId = it }
                }
            }
        }

    val nmtid: String
        get() = ConfigPreferences.neteaseNmtid.ifEmpty {
            synchronized(this) {
                ConfigPreferences.neteaseNmtid.ifEmpty {
                    val bytes = ByteArray(19).also { random.nextBytes(it) }
                    ("00O" + Base64.encodeToString(bytes, Base64.NO_WRAP)).also {
                        ConfigPreferences.neteaseNmtid = it
                    }
                }
            }
        }

    val ntesNuid: String
        get() = ConfigPreferences.neteaseNtesNuid.ifEmpty {
            synchronized(this) {
                ConfigPreferences.neteaseNtesNuid.ifEmpty {
                    randomHex(64).also { ConfigPreferences.neteaseNtesNuid = it }
                }
            }
        }

    val ntesNnid: String
        get() = ConfigPreferences.neteaseNtesNnid.ifEmpty {
            synchronized(this) {
                ConfigPreferences.neteaseNtesNnid.ifEmpty {
                    "${ntesNuid},${System.currentTimeMillis()}".also {
                        ConfigPreferences.neteaseNtesNnid = it
                    }
                }
            }
        }

    val wnmcid: String
        get() = ConfigPreferences.neteaseWnmcid.ifEmpty {
            synchronized(this) {
                ConfigPreferences.neteaseWnmcid.ifEmpty {
                    val letters = "abcdefghijklmnopqrstuvwxyz"
                    val prefix = buildString(6) {
                        repeat(6) { append(letters[random.nextInt(letters.length)]) }
                    }
                    "$prefix.${System.currentTimeMillis()}.01.0".also {
                        ConfigPreferences.neteaseWnmcid = it
                    }
                }
            }
        }

    /**
     * 扫码登录（PC 客户端身份）的 header 字段，顺序与官方客户端一致。
     */
    fun pcQrHeader(
        csrf: String,
        cookie: Map<String, String>,
        nowMs: Long = System.currentTimeMillis()
    ): LinkedHashMap<String, String> {
        val header = linkedMapOf(
            "osver" to "Microsoft-Windows-10-Professional-build-19045-64bit",
            "deviceId" to deviceId,
            "os" to "pc",
            "appver" to "3.1.17.204416",
            "versioncode" to "140",
            "mobilename" to "",
            "buildver" to (nowMs / 1000).toString().take(10),
            "resolution" to "1920x1080",
            "__csrf" to csrf,
            "channel" to "netease",
            "requestId" to "${nowMs}_${random.nextInt(1000).toString().padStart(4, '0')}"
        )
        cookie["MUSIC_U"]?.takeIf { it.isNotEmpty() }?.let { header["MUSIC_U"] = it }
        cookie["MUSIC_A"]?.takeIf { it.isNotEmpty() }?.let { header["MUSIC_A"] = it }
        return header
    }

    /**
     * 播放上报（os=osx 身份）的 header 字段，顺序即协议。
     */
    fun osxHeader(
        csrf: String,
        cookie: Map<String, String>,
        nowMs: Long = System.currentTimeMillis()
    ): LinkedHashMap<String, String> {
        val header = linkedMapOf(
            "osver" to "15.5",
            "deviceId" to deviceId,
            "os" to "osx",
            "appver" to "3.1.10.5100",
            "versioncode" to "140",
            "mobilename" to "",
            "buildver" to (nowMs / 1000).toString().take(10),
            "resolution" to "1920x1080",
            "__csrf" to csrf,
            "channel" to "netease",
            "requestId" to "${nowMs}_${random.nextInt(1000).toString().padStart(4, '0')}"
        )
        cookie["MUSIC_U"]?.takeIf { it.isNotEmpty() }?.let { header["MUSIC_U"] = it }
        cookie["MUSIC_A"]?.takeIf { it.isNotEmpty() }?.let { header["MUSIC_A"] = it }
        return header
    }

    /** 取链接口 body 内的精简 PC header。 */
    fun songUrlHeader(nowMs: Long = System.currentTimeMillis()): LinkedHashMap<String, Any?> {
        return linkedMapOf(
            "os" to "pc",
            "appver" to "",
            "osver" to "",
            "deviceId" to deviceId,
            "requestId" to "${nowMs}_${random.nextInt(1000).toString().padStart(4, '0')}"
        )
    }

    /** eapi 身份 Cookie：key/value 均按 encodeURIComponent 编码后以 "; " 拼接。 */
    fun cookieHeader(header: Map<String, String>): String {
        return header.entries.joinToString("; ") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
    }

    /** 给 weapi 请求补齐网页端持久设备 Cookie。 */
    fun webCookie(baseCookie: String): String {
        val map = parseCookie(baseCookie)
        if (!map.containsKey("NMTID")) map["NMTID"] = encode(nmtid)
        if (!map.containsKey("WEVNSM")) map["WEVNSM"] = "1.0.0"
        if (!map.containsKey("_ntes_nuid")) map["_ntes_nuid"] = ntesNuid
        if (!map.containsKey("_ntes_nnid")) map["_ntes_nnid"] = encode(ntesNnid)
        if (!map.containsKey("WNMCID")) map["WNMCID"] = encode(wnmcid)
        if (!map.containsKey("__remember_me")) map["__remember_me"] = "true"
        if (!map.containsKey("ntes_kaola_ad")) map["ntes_kaola_ad"] = "1"
        return map.entries.joinToString("; ") { (key, value) -> "$key=$value" }
    }

    fun parseCookie(cookie: String): LinkedHashMap<String, String> {
        val result = linkedMapOf<String, String>()
        cookie.split(';').forEach { part ->
            val item = part.trim()
            val index = item.indexOf('=')
            if (index > 0) {
                result[item.substring(0, index).trim()] = item.substring(index + 1).trim()
            }
        }
        return result
    }

    fun mergeCookie(baseCookie: String, updates: Map<String, String>): String {
        val map = parseCookie(baseCookie)
        updates.forEach { (key, value) ->
            if (key.isNotEmpty() && value.isNotEmpty()) {
                map[key] = value
            }
        }
        return map.entries.joinToString("; ") { (key, value) -> "$key=$value" }
    }

    private fun encode(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun randomHex(length: Int): String {
        return buildString(length) {
            repeat(length) { append(HEX[random.nextInt(HEX.length)]) }
        }
    }
}
