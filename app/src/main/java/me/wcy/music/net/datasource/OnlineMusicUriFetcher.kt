package me.wcy.music.net.datasource

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.runBlocking
import me.wcy.music.discover.DiscoverApi
import me.wcy.music.common.bean.SongData
import me.wcy.music.source.ThirdPartyMusicInfo
import me.wcy.music.source.ThirdPartySourceDebugLogger
import me.wcy.music.source.ThirdPartySourceRuntime
import me.wcy.music.storage.preference.ConfigPreferences
import me.wcy.music.utils.getSimpleArtist
import top.wangchenyan.common.net.apiCall

/**
 * Created by wangchenyan.top on 2024/3/26.
 */
object OnlineMusicUriFetcher {
    private const val TAG = "OnlineMusicUriFetcher"
    private const val MAX_METADATA_CACHE_SIZE = 1000

    private val songMetadataCache = mutableMapOf<Long, ThirdPartyMusicInfo>()

    fun fetchPlayUrl(uri: Uri): String {
        uri.getQueryParameter("playUrl")?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        val songId = uri.getQueryParameter("id")?.toLongOrNull() ?: return uri.toString()
        return runBlocking {
            fetchPlayUrl(uri, songId)
        }
    }

    fun rememberSongs(songs: List<SongData>) {
        if (songs.isEmpty()) return
        synchronized(songMetadataCache) {
            songs.forEach { song ->
                if (song.id > 0) {
                    songMetadataCache[song.id] = ThirdPartyMusicInfo(
                        id = song.id,
                        name = song.name,
                        singer = song.getSimpleArtist(),
                        albumName = song.al.name,
                        interval = song.dt
                    )
                }
            }
            if (songMetadataCache.size > MAX_METADATA_CACHE_SIZE) {
                val overflow = songMetadataCache.size - MAX_METADATA_CACHE_SIZE
                songMetadataCache.keys.take(overflow).forEach { songMetadataCache.remove(it) }
            }
        }
    }

    suspend fun fetchNeteasePlayUrl(songId: Long, preferredLevel: String): String {
        return fetchPlayUrl(songId, preferredLevel)
    }

    private suspend fun fetchPlayUrl(songId: Long, preferredLevel: String): String {
        NeteaseSoundQuality.fallbackLevels(preferredLevel).forEach { level ->
            val res = apiCall {
                DiscoverApi.get().getSongUrl(songId, level)
            }
            if (res.isSuccessWithData()) {
                val data = res.getDataOrThrow().firstOrNull()
                val url = data?.url.orEmpty()
                if (url.isNotEmpty() && NeteaseSoundQuality.accepts(level, data?.level.orEmpty())) {
                    return url
                }
            }
        }
        return ""
    }

    private suspend fun fetchPlayUrl(uri: Uri, songId: Long): String {
        if (ConfigPreferences.thirdPartySourceEnabled) {
            val info = uri.toThirdPartyMusicInfo(songId)
            Log.i(TAG, "third-party source resolving id=$songId name=${info.name} artist=${info.singer}")
            ThirdPartySourceDebugLogger.log(
                "resolve_start",
                mapOf(
                    "songId" to songId,
                    "name" to info.name,
                    "artist" to info.singer,
                    "album" to info.albumName,
                    "durationMs" to info.interval
                )
            )
            val result = ThirdPartySourceRuntime.fetchMusicUrl(info)
            result
                .onSuccess { url ->
                    val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
                    Log.i(TAG, "third-party source resolved id=$songId host=$host length=${url.length}")
                    ThirdPartySourceDebugLogger.logUrl(
                        "resolve_success",
                        url,
                        mapOf("songId" to songId)
                    )
                }
                .onFailure { error ->
                    Log.e(TAG, "third-party source failed id=$songId name=${info.name}: ${error.message}", error)
                    ThirdPartySourceDebugLogger.log(
                        "resolve_failed",
                        mapOf(
                            "songId" to songId,
                            "errorType" to error.javaClass.simpleName,
                            "errorMessage" to error.message.orEmpty()
                        )
                    )
                }
            val thirdPartyUrl = result.getOrNull()
            if (!thirdPartyUrl.isNullOrEmpty()) {
                return thirdPartyUrl
            }
            // 第三方音源拿不到链接时（例如会员歌曲需要音源侧 token）回退到内置接口，
            // 否则播放器会直接抛 "Request song url error"。
            Log.w(TAG, "third-party source returned no url for id=$songId, fallback to built-in api")
            ThirdPartySourceDebugLogger.log(
                "resolve_fallback_builtin",
                mapOf("songId" to songId)
            )
        }
        return fetchPlayUrl(songId, ConfigPreferences.playSoundQuality)
    }

    private fun Uri.toThirdPartyMusicInfo(songId: Long): ThirdPartyMusicInfo {
        val fallback = synchronized(songMetadataCache) { songMetadataCache[songId] }
        return ThirdPartyMusicInfo(
            id = songId,
            name = getQueryParameter("name").orEmpty().ifBlank { fallback?.name.orEmpty() },
            singer = getQueryParameter("artist").orEmpty().ifBlank { fallback?.singer.orEmpty() },
            albumName = getQueryParameter("album").orEmpty().ifBlank { fallback?.albumName.orEmpty() },
            interval = getQueryParameter("duration")?.toLongOrNull() ?: fallback?.interval ?: 0L
        )
    }
}
