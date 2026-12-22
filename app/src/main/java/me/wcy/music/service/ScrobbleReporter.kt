package me.wcy.music.service

import top.wangchenyan.common.utils.GsonUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.wcy.music.account.AccountPreference
import me.wcy.music.discover.DiscoverApi
import me.wcy.music.storage.preference.ConfigPreferences

/**
 * 听歌记录上报（「最近播放」/「听歌排行」/ 推荐反馈）。
 *
 * 官方通道：eapi + os=osx 身份打 clientlog.music.163.com/eapi/feedback/weblog。
 * - startplay：开始播放时上报，进入「最近播放」
 * - play：自然结束或播放进度 >= 80% 时上报，累计「听歌排行」
 *
 * 上报失败时保留在本地队列，下次启动或再次上报时重试。
 */
object ScrobbleReporter {
    private const val MAX_PENDING = 100

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var loaded = false
    private var flushing = false
    private val pending = mutableListOf<Pending>()

    fun reportStart(songId: Long, sourceId: Long) {
        enqueue(Pending(action = "startplay", id = songId, time = 0L, sourceId = sourceId))
    }

    fun reportPlay(songId: Long, sourceId: Long, seconds: Long) {
        if (seconds <= 0L) return
        enqueue(Pending(action = "play", id = songId, time = seconds, sourceId = sourceId))
    }

    fun flush() {
        if (AccountPreference.cookie.isBlank()) return
        synchronized(lock) {
            if (flushing) return
            flushing = true
        }
        scope.launch {
            var sentAny = false
            try {
                while (true) {
                    val item = synchronized(lock) {
                        ensureLoadedLocked()
                        pending.firstOrNull()
                    } ?: break
                    val result = runCatching {
                        DiscoverApi.get().scrobble(
                            id = item.id,
                            time = item.time,
                            sourceId = item.sourceId,
                            action = item.action,
                            wifi = item.wifi
                        )
                    }.getOrNull()
                    if (result?.get("code")?.asInt != 200) {
                        break
                    }
                    synchronized(lock) {
                        if (pending.firstOrNull() == item) {
                            pending.removeAt(0)
                        }
                        persistLocked()
                    }
                    sentAny = true
                }
            } finally {
                synchronized(lock) {
                    flushing = false
                }
            }
            if (sentAny && synchronized(lock) { ensureLoadedLocked(); pending.isNotEmpty() }) {
                flush()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            loaded = true
            pending.clear()
            persistLocked()
        }
    }

    private fun enqueue(item: Pending) {
        if (AccountPreference.cookie.isBlank()) return
        if (item.id <= 0L) return
        synchronized(lock) {
            ensureLoadedLocked()
            pending.add(item)
            while (pending.size > MAX_PENDING) {
                pending.removeAt(0)
            }
            persistLocked()
        }
        flush()
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val json = ConfigPreferences.pendingScrobbles
        if (json.isNotBlank()) {
            runCatching {
                GsonUtils.fromJsonList(json, Pending::class.java)
            }.getOrNull()?.let { pending.addAll(it) }
        }
    }

    private fun persistLocked() {
        ConfigPreferences.pendingScrobbles = GsonUtils.toJson(pending).orEmpty()
    }

    private data class Pending(
        val action: String = "play",
        val id: Long = 0L,
        val time: Long = 0L,
        val sourceId: Long = 0L,
        val wifi: Int = 0
    )
}
