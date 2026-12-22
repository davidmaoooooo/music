package me.wcy.music.net

import android.net.Uri
import me.wcy.music.consts.FilePath
import me.wcy.music.storage.preference.ConfigPreferences
import java.io.File

object MusicCacheManager {
    private val cacheDir: File
        get() = File(FilePath.songCache)

    fun isMusicCacheAllowed(): Boolean {
        return getLimitBytes() > 0L
    }

    fun clear() {
        runCatching { cacheDir.deleteRecursively() }
        cacheDir.mkdirs()
        runCatching { HttpClient.okHttpClient.cache?.evictAll() }
    }

    fun getCachedSongFile(uri: Uri): File? {
        return getCachedSongFile(getSongId(uri))
    }

    fun getCachedSongFile(songId: String?): File? {
        val id = songId ?: return null
        val file = File(songCacheDir(), "$id.audio")
        return file.takeIf { it.exists() && it.length() > 0 }
    }

    fun getSongTempFile(uri: Uri): File? {
        return getSongTempFile(getSongId(uri))
    }

    fun getSongTempFile(songId: String?): File? {
        val id = songId ?: return null
        if (!isMusicCacheAllowed()) return null
        return File(songCacheDir(), "$id.audio.tmp")
    }

    fun getSongFinalFile(uri: Uri): File? {
        return getSongFinalFile(getSongId(uri))
    }

    fun getSongFinalFile(songId: String?): File? {
        val id = songId ?: return null
        return File(songCacheDir(), "$id.audio")
    }

    fun getCacheSizeBytes(): Long {
        return songCacheDir().size()
    }

    fun getLimitBytes(): Long {
        return ConfigPreferences.musicCacheLimitMb.toLongOrNull()?.coerceAtLeast(0L)
            ?.times(1024L)
            ?.times(1024L)
            ?: 200L * 1024L * 1024L
    }

    fun formatSize(bytes: Long): String {
        val mb = bytes / 1024.0 / 1024.0
        return String.format("%.1f MB", mb)
    }

    /** 缓存写入完成后按 LRU 淘汰最旧文件，避免缓存上限被永久占满。 */
    fun trimToLimit() {
        val limit = getLimitBytes()
        if (limit <= 0L) return
        val dir = songCacheDir()
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".audio") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= limit) return
        var remaining = files.size
        files.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= limit || remaining <= 1) return
            val length = file.length()
            if (file.delete()) {
                total -= length
                remaining--
            }
        }
    }

    private fun File.size(): Long {
        if (!exists()) return 0L
        if (isFile) return length()
        return listFiles()?.sumOf { it.size() } ?: 0L
    }

    private fun songCacheDir(): File {
        return cacheDir.apply { mkdirs() }
    }

    private fun getSongId(uri: Uri): String? {
        return uri.getQueryParameter("id") ?: uri.getQueryParameter("songId")
    }
}
