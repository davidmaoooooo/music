package me.wcy.music.net

import com.blankj.utilcode.util.GsonUtils
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.wcy.music.account.AccountPreference
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.URLEncoder

/**
 * 在 App 内完成网易云协议适配。
 *
 * Retrofit 仍调用 NCMApi 风格的路径（song/url/v1、login/qr/check 等），
 * 这里按通道改写成官方直连接口：
 * - 普通读接口：明文 /api 表单
 * - 登录 / 记录读取：weapi
 * - 扫码登录：eapi + PC 客户端身份（interfacepc）
 * - 听歌上报：eapi + os=osx 身份（clientlog）
 * - 播放取链：eapi（interface3）
 */
class NeteaseDirectInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.host != MUSIC_HOST || url.encodedPath.startsWith("/api/")) {
            return chain.proceed(request)
        }

        val path = url.encodedPath.trim('/')
        val query = url.queryMap()
        val baseCookie = request.header("Cookie").orEmpty()

        if (path == "login/qr/create") {
            return syntheticJsonResponse(request, createQrCodeJson(query.required("key")))
        }
        if (path == "playlist/track/all") {
            return requestPlaylistTrackAll(chain, request, query)
        }

        val direct = mapDirectRequest(path, query) ?: return chain.proceed(request)
        val response = when (direct.crypto) {
            CryptoMode.NONE -> proceedPlain(chain, request, direct, baseCookie)
            CryptoMode.WEAPI -> proceedWeapi(chain, request, direct, baseCookie)
            CryptoMode.EAPI_PC -> proceedEapiPc(chain, request, direct, baseCookie)
            CryptoMode.EAPI_OSX -> proceedEapiOsx(chain, request, direct, baseCookie)
            CryptoMode.EAPI_SONG_URL -> proceedEapiSongUrl(chain, request, direct, baseCookie)
        }

        if (path != "login/qr/check" && path != "login/cellphone") {
            persistRotatedCookie(baseCookie, response)
        }

        return when (path) {
            "login/qr/key" -> response.wrapBodyAsData()
            "login/status", "user/account" -> response.wrapBodyAsData()
            "login/qr/check", "login/cellphone" -> response.injectSetCookieToJson()
            else -> response
        }
    }

    private fun proceedPlain(
        chain: Interceptor.Chain,
        original: Request,
        direct: DirectRequest,
        baseCookie: String
    ): Response {
        val mappedUrl = original.url.newBuilder()
            .scheme("https")
            .host(direct.host)
            .encodedPath(direct.path)
            .query(null)
            .build()
        val builder = original.newBuilder()
            .url(mappedUrl)
            .post(direct.data.toFormBody())
            .header("User-Agent", NeteaseHeaders.userAgent)
            .header("Referer", "https://music.163.com")
            .header("Origin", "https://music.163.com")
        if (baseCookie.isNotEmpty()) {
            builder.header("Cookie", baseCookie)
        } else {
            builder.removeHeader("Cookie")
        }
        return chain.proceed(builder.build())
    }

    private fun proceedWeapi(
        chain: Interceptor.Chain,
        original: Request,
        direct: DirectRequest,
        baseCookie: String
    ): Response {
        val cookie = NeteaseDeviceIdentity.webCookie(baseCookie)
        val cookieMap = NeteaseDeviceIdentity.parseCookie(baseCookie)
        val data = LinkedHashMap<String, Any?>()
        data.putAll(direct.data)
        data["csrf_token"] = cookieMap["__csrf"].orEmpty()
        val encrypted = NeteaseCrypto.weapi(data)

        val mappedUrl = original.url.newBuilder()
            .scheme("https")
            .host(MUSIC_HOST)
            .encodedPath("/weapi/" + direct.path.removePrefix("/api/"))
            .query(null)
            .build()
        val body = FormBody.Builder()
            .add("params", encrypted.getValue("params"))
            .add("encSecKey", encrypted.getValue("encSecKey"))
            .build()
        val builder = original.newBuilder()
            .url(mappedUrl)
            .post(body)
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Origin", "https://music.163.com")
        if (cookie.isNotEmpty()) {
            builder.header("Cookie", cookie)
        } else {
            builder.removeHeader("Cookie")
        }
        return chain.proceed(builder.build())
    }

    private fun proceedEapiPc(
        chain: Interceptor.Chain,
        original: Request,
        direct: DirectRequest,
        baseCookie: String
    ): Response {
        val cookieMap = NeteaseDeviceIdentity.parseCookie(baseCookie)
        val csrf = cookieMap["__csrf"].orEmpty()
        val header = NeteaseDeviceIdentity.pcQrHeader(csrf, cookieMap)
        val data = LinkedHashMap<String, Any?>()
        data.putAll(direct.data)
        data["e_r"] = false
        data["header"] = header
        val params = NeteaseCrypto.eapi(direct.path, data)
        val mappedUrl = original.url.newBuilder()
            .scheme("https")
            .host(direct.host)
            .encodedPath("/eapi/" + direct.path.removePrefix("/api/"))
            .query(null)
            .build()
        val request = original.newBuilder()
            .url(mappedUrl)
            .post(FormBody.Builder().add("params", params).build())
            .header("User-Agent", PC_CLIENT_UA)
            .header("Cookie", NeteaseDeviceIdentity.cookieHeader(header))
            .removeHeader("Referer")
            .removeHeader("Origin")
            .build()
        return chain.proceed(request)
    }

    private fun proceedEapiOsx(
        chain: Interceptor.Chain,
        original: Request,
        direct: DirectRequest,
        baseCookie: String
    ): Response {
        val cookieMap = NeteaseDeviceIdentity.parseCookie(baseCookie)
        val csrf = cookieMap["__csrf"].orEmpty()
        val header = NeteaseDeviceIdentity.osxHeader(csrf, cookieMap)
        val data = LinkedHashMap<String, Any?>()
        data.putAll(direct.data)
        data["e_r"] = false
        data["header"] = header
        val params = NeteaseCrypto.eapi(direct.path, data)
        val mappedUrl = original.url.newBuilder()
            .scheme("https")
            .host(direct.host)
            .encodedPath("/eapi/" + direct.path.removePrefix("/api/"))
            .query(null)
            .build()
        val request = original.newBuilder()
            .url(mappedUrl)
            .post(FormBody.Builder().add("params", params).build())
            .header("User-Agent", OSX_UA)
            .header("Cookie", NeteaseDeviceIdentity.cookieHeader(header))
            .removeHeader("Referer")
            .removeHeader("Origin")
            .build()
        return chain.proceed(request)
    }

    private fun proceedEapiSongUrl(
        chain: Interceptor.Chain,
        original: Request,
        direct: DirectRequest,
        baseCookie: String
    ): Response {
        val data = LinkedHashMap<String, Any?>()
        data.putAll(direct.data)
        data["e_r"] = false
        data["header"] = NeteaseDeviceIdentity.songUrlHeader()
        val params = NeteaseCrypto.eapi(direct.path, data)
        val mappedUrl = original.url.newBuilder()
            .scheme("https")
            .host(INTERFACE3_HOST)
            .encodedPath("/eapi/" + direct.path.removePrefix("/api/"))
            .query(null)
            .build()
        val builder = original.newBuilder()
            .url(mappedUrl)
            .post(FormBody.Builder().add("params", params).build())
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com/")
            .header("Origin", "https://music.163.com")
        if (baseCookie.isNotEmpty()) {
            builder.header("Cookie", baseCookie)
        } else {
            builder.removeHeader("Cookie")
        }
        return chain.proceed(builder.build())
    }

    private fun requestPlaylistTrackAll(
        chain: Interceptor.Chain,
        originalRequest: Request,
        query: Map<String, String>
    ): Response {
        val playlistId = query.required("id")
        val limit = query["limit"]?.toIntOrNull() ?: 1000
        val offset = query["offset"]?.toIntOrNull() ?: 0

        val detailRequest = originalRequest.newBuilder()
            .url(originalRequest.url.newBuilder().encodedPath("/api/v6/playlist/detail").query(null).build())
            .post(
                mapOf(
                    "id" to playlistId,
                    "n" to "100000",
                    "s" to (query["s"] ?: "8")
                ).toFormBody()
            )
            .build()
        val detailResponse = chain.proceed(detailRequest)
        val detailBody = detailResponse.body?.string().orEmpty()
        detailResponse.close()

        val ids = runCatching {
            JsonParser.parseString(detailBody)
                .asJsonObject
                .getAsJsonObject("playlist")
                ?.getAsJsonArray("trackIds")
                ?.drop(offset)
                ?.take(limit)
                ?.mapNotNull { it.asJsonObject.get("id")?.asLong }
                .orEmpty()
        }.getOrDefault(emptyList())
        val c = ids.joinToString(prefix = "[", postfix = "]") { """{"id":$it}""" }

        val songRequest = originalRequest.newBuilder()
            .url(originalRequest.url.newBuilder().encodedPath("/api/v3/song/detail").query(null).build())
            .post(mapOf("c" to c).toFormBody())
            .build()
        return chain.proceed(songRequest)
    }

    private fun mapDirectRequest(path: String, query: Map<String, String>): DirectRequest? {
        return when (path) {
            "login/qr/key" -> DirectRequest(
                "/api/login/qrcode/unikey",
                mapOf("type" to 3),
                host = INTERFACE_PC_HOST,
                crypto = CryptoMode.EAPI_PC
            )
            "captcha/sent" -> DirectRequest(
                "/api/sms/captcha/sent",
                mapOf(
                    "ctcode" to (query["ctcode"] ?: "86"),
                    "secrete" to "music_middleuser_pclogin",
                    "cellphone" to query.required("phone")
                ),
                crypto = CryptoMode.WEAPI
            )
            "login/cellphone" -> DirectRequest(
                "/api/w/login/cellphone",
                mapOf(
                    "type" to "1",
                    "https" to "true",
                    "phone" to query.required("phone"),
                    "countrycode" to (query["countrycode"] ?: "86"),
                    "captcha" to query.required("captcha"),
                    "remember" to "true",
                    "secureCaptcha" to (query["sca"] ?: "")
                ),
                crypto = CryptoMode.WEAPI
            )
            "login/qr/check" -> DirectRequest(
                "/api/login/qrcode/client/login",
                mapOf("key" to query.required("key"), "type" to 3),
                host = INTERFACE_PC_HOST,
                crypto = CryptoMode.EAPI_PC
            )
            "login/status", "user/account" -> DirectRequest(
                "/api/w/nuser/account/get",
                emptyMap(),
                crypto = CryptoMode.WEAPI
            )
            "recommend/songs" -> DirectRequest("/api/v3/discovery/recommend/songs")
            "recommend/resource" -> DirectRequest("/api/v1/discovery/recommend/resource")
            "song/url/v1" -> {
                val level = query["level"] ?: "standard"
                val data = linkedMapOf<String, Any?>(
                    "ids" to "[${query.required("id")}]",
                    "level" to level,
                    "encodeType" to if (level == "dolby") "mp4" else "flac"
                )
                if (level == "sky") {
                    data["immerseType"] = "c51"
                }
                DirectRequest(
                    "/api/song/enhance/player/url/v1",
                    data,
                    host = INTERFACE3_HOST,
                    crypto = CryptoMode.EAPI_SONG_URL
                )
            }
            "lyric" -> DirectRequest(
                "/api/song/lyric",
                mapOf(
                    "id" to query.required("id"),
                    "tv" to "-1",
                    "lv" to "-1",
                    "rv" to "-1",
                    "kv" to "-1",
                    "_nmclfl" to "1"
                )
            )
            "playlist/detail" -> DirectRequest(
                "/api/v6/playlist/detail",
                mapOf("id" to query.required("id"), "n" to "100000", "s" to (query["s"] ?: "8"))
            )
            "song/detail" -> DirectRequest(
                "/api/v3/song/detail",
                mapOf("c" to query.required("c"))
            )
            "artists" -> DirectRequest(
                "/api/artist/${query.required("id")}",
                mapOf("id" to query.required("id"))
            )
            "artist/songs" -> DirectRequest(
                "/api/v1/artist/songs",
                mapOf(
                    "id" to query.required("id"),
                    "private_cloud" to "true",
                    "work_type" to "1",
                    "limit" to (query["limit"] ?: "50"),
                    "offset" to (query["offset"] ?: "0"),
                    "order" to (query["order"] ?: "hot")
                )
            )
            "artist/album" -> DirectRequest(
                "/api/artist/albums/${query.required("id")}",
                mapOf(
                    "limit" to (query["limit"] ?: "30"),
                    "offset" to (query["offset"] ?: "0"),
                    "total" to "true"
                )
            )
            "album" -> DirectRequest(
                "/api/v1/album/${query.required("id")}",
                mapOf("id" to query.required("id"))
            )
            "playlist/hot" -> DirectRequest("/api/playlist/hottags")
            "top/playlist" -> DirectRequest(
                "/api/playlist/list",
                mapOf(
                    "cat" to (query["cat"] ?: "全部"),
                    "order" to (query["order"] ?: "hot"),
                    "limit" to (query["limit"] ?: "50"),
                    "offset" to (query["offset"] ?: "0"),
                    "total" to "true"
                )
            )
            "toplist" -> DirectRequest("/api/toplist")
            "banner" -> DirectRequest(
                "/api/v2/banner/get",
                mapOf("clientType" to bannerClientType(query["type"]))
            )
            "cloudsearch" -> DirectRequest(
                "/api/cloudsearch/pc",
                mapOf(
                    "s" to query.required("keywords"),
                    "type" to (query["type"] ?: "1"),
                    "limit" to (query["limit"] ?: "30"),
                    "offset" to (query["offset"] ?: "0"),
                    "total" to "true"
                )
            )
            "search/suggest" -> {
                val type = query["type"].orEmpty()
                DirectRequest(
                    if (type == "mobile") "/api/search/suggest/keyword" else "/api/search/suggest/web",
                    mapOf("s" to query.required("keywords"))
                )
            }
            "user/playlist" -> DirectRequest(
                "/api/user/playlist",
                mapOf(
                    "uid" to query.required("uid"),
                    "limit" to (query["limit"] ?: "1000"),
                    "offset" to (query["offset"] ?: "0"),
                    "includeVideo" to "true"
                )
            )
            "playlist/subscribe" -> DirectRequest(
                if (query["t"] == "1") "/api/playlist/subscribe" else "/api/playlist/unsubscribe",
                mapOf("id" to query.required("id"))
            )
            "playlist/tracks" -> DirectRequest(
                "/api/playlist/manipulate/tracks",
                mapOf(
                    "op" to (query["op"] ?: "add"),
                    "pid" to query.required("pid"),
                    "trackIds" to "[${query.required("tracks")}]",
                    "imme" to "true"
                )
            )
            "like" -> DirectRequest(
                "/api/song/like",
                mapOf(
                    "trackId" to query.required("id"),
                    "like" to (query["like"] ?: "true"),
                    "alg" to "itembased",
                    "time" to "3"
                )
            )
            "likelist" -> DirectRequest("/api/song/like/get", mapOf("uid" to query.required("uid")))
            "record/recent/playlist" -> DirectRequest(
                "/api/play-record/playlist/list",
                mapOf(
                    "limit" to (query["limit"] ?: "20"),
                    "offset" to (query["offset"] ?: "0"),
                    "total" to "true"
                ),
                crypto = CryptoMode.WEAPI
            )
            "record/recent/song" -> DirectRequest(
                "/api/play-record/song/list",
                mapOf(
                    "limit" to (query["limit"] ?: "100"),
                    "offset" to (query["offset"] ?: "0"),
                    "total" to "true"
                ),
                crypto = CryptoMode.WEAPI
            )
            "user/record" -> DirectRequest(
                "/api/v1/play/record",
                mapOf(
                    "uid" to query.required("uid"),
                    "type" to (query["type"] ?: "1")
                ),
                crypto = CryptoMode.WEAPI
            )
            "comment/music" -> DirectRequest(
                "/api/v1/resource/comments/R_SO_4_${query.required("id")}",
                mapOf(
                    "rid" to query.required("id"),
                    "limit" to (query["limit"] ?: "20"),
                    "offset" to (query["offset"] ?: "0"),
                    "beforeTime" to (query["before"] ?: "0")
                )
            )
            "playmode/intelligence/list" -> DirectRequest(
                "/api/playmode/intelligence/list",
                mapOf(
                    "songId" to query.required("id"),
                    "type" to "fromPlayOne",
                    "playlistId" to query.required("pid"),
                    "startMusicId" to (query["sid"] ?: query.required("id")),
                    "count" to (query["count"] ?: "20")
                ),
                host = API_HOST
            )
            "scrobble" -> {
                val id = query.required("id")
                val sourceId = query["sourceid"]?.takeIf { it.isNotEmpty() && it != "0" }.orEmpty()
                val action = query["action"] ?: "play"
                val logs = if (action == "startplay") {
                    listOf(
                        linkedMapOf(
                            "action" to "startplay",
                            "json" to linkedMapOf(
                                "id" to id,
                                "type" to "song",
                                "mainsite" to "1",
                                "mainsiteWeb" to "1",
                                "content" to "id=$sourceId"
                            )
                        )
                    )
                } else {
                    listOf(
                        linkedMapOf(
                            "action" to "play",
                            "json" to linkedMapOf(
                                "download" to 0,
                                "end" to "playend",
                                "id" to id,
                                "sourceId" to sourceId,
                                "time" to (query["time"] ?: "0"),
                                "type" to "song",
                                "wifi" to (query["wifi"]?.toIntOrNull() ?: 0),
                                "source" to "list",
                                "mainsite" to "1",
                                "mainsiteWeb" to "1",
                                "content" to "id=$sourceId"
                            )
                        )
                    )
                }
                DirectRequest(
                    "/api/feedback/weblog",
                    mapOf("logs" to GsonUtils.toJson(logs).orEmpty()),
                    host = CLIENT_LOG_HOST,
                    crypto = CryptoMode.EAPI_OSX
                )
            }
            else -> null
        }
    }

    private fun persistRotatedCookie(baseCookie: String, response: Response) {
        if (baseCookie.isEmpty()) return
        val updates = parseSetCookies(response.headers("Set-Cookie"))
        if (updates.isEmpty()) return
        if (!updates.containsKey("MUSIC_U") && !updates.containsKey("__csrf")) return
        val current = AccountPreference.cookie
        if (current.isBlank()) return
        val merged = NeteaseDeviceIdentity.mergeCookie(current, updates)
        if (merged != current) {
            AccountPreference.cookie = merged
        }
    }

    private fun Response.injectSetCookieToJson(): Response {
        val bodyString = body?.string().orEmpty()
        val setCookie = parseSetCookies(headers("Set-Cookie"))
            .entries
            .joinToString("; ") { "${it.key}=${it.value}" }
        val json = runCatching {
            JsonParser.parseString(bodyString).asJsonObject
        }.getOrElse {
            JsonObject().apply { addProperty("raw", bodyString) }
        }
        if (setCookie.isNotEmpty()) {
            json.addProperty("cookie", setCookie)
        }
        return newBuilder()
            .body(GsonUtils.toJson(json).toResponseBody(JSON))
            .build()
    }

    private fun Response.wrapBodyAsData(): Response {
        val bodyString = body?.string().orEmpty()
        val raw = runCatching {
            JsonParser.parseString(bodyString).asJsonObject
        }.getOrElse {
            JsonObject().apply { addProperty("raw", bodyString) }
        }
        val json = JsonObject().apply {
            addProperty("code", raw.get("code")?.asInt ?: code)
            add("data", raw)
        }
        return newBuilder()
            .body(GsonUtils.toJson(json).toResponseBody(JSON))
            .build()
    }

    private fun parseSetCookies(setCookies: List<String>): LinkedHashMap<String, String> {
        val result = linkedMapOf<String, String>()
        setCookies.forEach { line ->
            line.split(Regex(",(?=\\s*[A-Za-z0-9_\\-]+=)")).forEach { part ->
                val item = part.trim().substringBefore(';')
                val index = item.indexOf('=')
                if (index > 0) {
                    val name = item.substring(0, index).trim()
                    val value = item.substring(index + 1).trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        result[name] = value
                    }
                }
            }
        }
        return result
    }

    private fun syntheticJsonResponse(request: Request, json: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(json.toResponseBody(JSON))
            .build()
    }

    private fun createQrCodeJson(key: String): String {
        val qrUrl = "https://music.163.com/login?codekey=${URLEncoder.encode(key, "UTF-8")}"
        return """{"code":200,"data":{"qrurl":"$qrUrl"}}"""
    }

    private fun bannerClientType(type: String?): String {
        return when (type) {
            "1" -> "android"
            "2" -> "iphone"
            "3" -> "ipad"
            else -> "pc"
        }
    }

    private enum class CryptoMode {
        NONE,
        WEAPI,
        EAPI_PC,
        EAPI_OSX,
        EAPI_SONG_URL
    }

    private data class DirectRequest(
        val path: String,
        val data: Map<String, Any?> = emptyMap(),
        val host: String = MUSIC_HOST,
        val crypto: CryptoMode = CryptoMode.NONE
    )

    companion object {
        private const val MUSIC_HOST = "music.163.com"
        private const val API_HOST = "interface.music.163.com"
        private const val INTERFACE3_HOST = "interface3.music.163.com"
        private const val INTERFACE_PC_HOST = "interfacepc.music.163.com"
        private const val CLIENT_LOG_HOST = "clientlog.music.163.com"
        private const val WEB_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0"
        private const val PC_CLIENT_UA =
            "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/3.1.29.205117"
        private const val OSX_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

private fun okhttp3.HttpUrl.queryMap(): Map<String, String> {
    return queryParameterNames.associateWith { queryParameter(it).orEmpty() }
}

private fun Map<String, Any?>.toFormBody(): FormBody {
    val builder = FormBody.Builder()
    forEach { (key, value) ->
        if (value != null) {
            builder.add(key, value.toString())
        }
    }
    return builder.build()
}

private fun Map<String, Any?>.required(name: String): String {
    return this[name]?.toString()?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("missing required query: $name")
}
