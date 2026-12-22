package me.wcy.music.service

import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.wcy.music.account.service.UserServiceModule.Companion.userService
import me.wcy.music.discover.DiscoverApi
import me.wcy.music.discover.playlist.detail.bean.HeartModeItemData
import me.wcy.music.mine.MineApi
import me.wcy.music.storage.db.MusicDatabase
import me.wcy.music.storage.preference.ConfigPreferences
import me.wcy.music.utils.getDuration
import me.wcy.music.utils.getSongId
import me.wcy.music.utils.getSourcePlaylistId
import me.wcy.music.utils.isLocal
import me.wcy.music.utils.toMediaItem
import me.wcy.music.utils.toSongEntity
import top.wangchenyan.common.CommonApp
import top.wangchenyan.common.ext.toUnMutable
import top.wangchenyan.common.ext.toast

/**
 * Created by wangchenyan.top on 2024/3/27.
 */
class PlayerControllerImpl(
    private val player: MediaController,
    private val db: MusicDatabase,
) : PlayerController, CoroutineScope by MainScope() {

    override val mediaController: MediaController
        get() = player

    private val _playlist = MutableStateFlow(emptyList<MediaItem>())
    override val playlist = _playlist.toUnMutable()

    private val _currentSong = MutableStateFlow<MediaItem?>(null)
    override val currentSong = _currentSong.toUnMutable()

    private val _playState = MutableStateFlow<PlayState>(PlayState.Idle)
    override val playState = _playState.toUnMutable()

    private val _playProgress = MutableStateFlow<Long>(0)
    override val playProgress = _playProgress.toUnMutable()

    private val _bufferingPercent = MutableStateFlow(0)
    override val bufferingPercent = _bufferingPercent.toUnMutable()

    private val _playMode = MutableStateFlow(PlayMode.valueOf(ConfigPreferences.playMode))
    override val playMode: StateFlow<PlayMode> = _playMode

    private val _heartModeEnabled = MutableStateFlow(false)
    override val heartModeEnabled = _heartModeEnabled.toUnMutable()

    private var audioSessionId = 0
    private var heartModeSession: HeartModeSession? = null
    private var heartModeAppendJob: Job? = null
    private var appOpenSongId: Long = 0
    private var progressJob: Job? = null
    private val restoreJob: Job

    private var playSessionMediaId: String? = null
    private var playSessionSongId: Long = 0
    private var playSessionSourceId: Long = 0
    private var playSessionDurationMs: Long = 0
    private var playSessionListenedMs: Long = 0
    private var playSessionLastPositionMs: Long = 0
    private var playSessionStartedReported = false
    private var playSessionPlayReported = false

    init {
        player.playWhenReady = false
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                super.onPlaybackStateChanged(playbackState)
                when (playbackState) {
                    Player.STATE_IDLE -> {
                        finishScrobbleSession()
                        resetScrobbleSession()
                        stopProgressUpdates(reset = true)
                        _playState.value = PlayState.Idle
                        _playProgress.value = 0
                        _bufferingPercent.value = 0
                    }

                    Player.STATE_BUFFERING -> {
                        stopProgressUpdates(reset = false)
                        _playState.value = PlayState.Preparing
                    }

                    Player.STATE_READY -> {
                        _playState.value = if (player.isPlaying) PlayState.Playing else PlayState.Pause
                        updateProgressUpdates(player.isPlaying)
                    }

                    Player.STATE_ENDED -> {
                        finishScrobbleSession()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                super.onIsPlayingChanged(isPlaying)
                if (player.playbackState == Player.STATE_READY) {
                    _playState.value = if (isPlaying) PlayState.Playing else PlayState.Pause
                    updateProgressUpdates(isPlaying)
                    if (isPlaying) {
                        startScrobbleSessionIfNeeded()
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                super.onPositionDiscontinuity(oldPosition, newPosition, reason)
                _playProgress.value = player.currentPosition
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                    oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                    newPosition.positionMs < oldPosition.positionMs
                ) {
                    finishScrobbleSession()
                    resetScrobbleSession()
                } else if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    playSessionLastPositionMs = newPosition.positionMs
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                super.onMediaItemTransition(mediaItem, reason)
                finishScrobbleSession()
                resetScrobbleSession()
                mediaItem ?: return
                val playlist = _playlist.value
                val current = playlist.find { it.mediaId == mediaItem.mediaId }
                _currentSong.value = current
                maybeAppendHeartModeSongs(current)
            }

            @OptIn(UnstableApi::class)
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                super.onAudioSessionIdChanged(audioSessionId)
                this@PlayerControllerImpl.audioSessionId = audioSessionId
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)
                stop()
                toast("播放失败(${error.errorCodeName},${error.localizedMessage})")
            }
        })
        setPlayMode(PlayMode.valueOf(ConfigPreferences.playMode))

        restoreJob = launch(Dispatchers.Main.immediate) {
            val playlist = withContext(Dispatchers.IO) {
                db.playlistDao()
                    .queryAll()
                    .onEach {
                        // 兼容老版本数据库
                        if (it.uri.isEmpty()) {
                            it.uri = it.path
                        }
                    }
                    .map { it.toMediaItem() }
            }
            if (playlist.isNotEmpty()) {
                _playlist.value = playlist
                player.setMediaItems(playlist)
                val currentSongId = ConfigPreferences.currentSongId
                if (currentSongId.isNotEmpty()) {
                    val currentSongIndex = playlist.indexOfFirst {
                        it.mediaId == currentSongId
                    }.coerceAtLeast(0)
                    _currentSong.value = playlist[currentSongIndex]
                    player.seekTo(currentSongIndex, 0)
                }
            }
        }

        launch(Dispatchers.Main.immediate) {
            restoreJob.join()
            appOpenSongId = _currentSong.value?.getSongId() ?: 0
            _currentSong.collectLatest {
                ConfigPreferences.currentSongId = it?.mediaId ?: ""
            }
        }

        // 界面重新订阅进度时立即刷新一次，避免后台 5 秒节流造成进度滞后
        launch(Dispatchers.Main.immediate) {
            _playProgress.subscriptionCount.collect { count ->
                if (count > 0) {
                    _playProgress.value = player.currentPosition
                }
            }
        }
    }

    @MainThread
    override fun addAndPlay(song: MediaItem) {
        stopHeartModeSession()
        launch(Dispatchers.Main.immediate) {
            restoreJob.join()
            val newPlaylist = _playlist.value.toMutableList()
            val index = newPlaylist.indexOfFirst { it.mediaId == song.mediaId }
            if (index >= 0) {
                newPlaylist[index] = song
                player.replaceMediaItem(index, song)
            } else {
                newPlaylist.add(song)
                player.addMediaItem(song)
            }
            withContext(Dispatchers.IO) {
                db.playlistDao().clear()
                db.playlistDao().insertAll(newPlaylist.map { it.toSongEntity() })
            }
            _playlist.value = newPlaylist
            play(song.mediaId)
        }
    }

    @MainThread
    override fun replaceAll(songList: List<MediaItem>, song: MediaItem) {
        replaceAll(songList, song, true)
    }

    @MainThread
    override fun replaceAll(songList: List<MediaItem>, song: MediaItem, playWhenReady: Boolean) {
        stopHeartModeSession()
        replaceAllInternal(songList, song, playWhenReady)
    }

    @MainThread
    override fun startHeartMode(seedSong: MediaItem, playlistId: Long) {
        stopHeartModeSession()
        val seedSongId = seedSong.getSongId()
        if (seedSongId <= 0 || playlistId <= 0) {
            toast("心动模式参数无效")
            return
        }
        heartModeAppendJob = launch(Dispatchers.Main.immediate) {
            restoreJob.join()
            kotlin.runCatching {
                val anchorId = withContext(Dispatchers.IO) {
                    resolveHeartModeAnchor(seedSongId)
                }
                val songs = withContext(Dispatchers.IO) {
                    DiscoverApi.get()
                        .getHeartModeSongs(anchorId, playlistId, sid = anchorId, count = HEART_MODE_FETCH_COUNT)
                        .data
                        .let(::filterHeartModeItems)
                        .map { it.songInfo }
                        .filter { it.id > 0 }
                        .distinctBy { it.id }
                        .map { it.toMediaItem(playlistId) }
                }
                if (songs.isEmpty()) {
                    throw IllegalStateException("没有拿到心动推荐")
                }
                val sessionSongs = listOf(seedSong) + songs.filterNot { it.mediaId == seedSong.mediaId }
                heartModeSession = HeartModeSession(playlistId, anchorId, anchorId)
                _heartModeEnabled.value = true
                if (_currentSong.value?.mediaId == seedSong.mediaId) {
                    replaceUpcomingInternal(
                        songs.filterNot { it.mediaId == seedSong.mediaId },
                        playlistId
                    )
                } else {
                    replaceAllInternal(sessionSongs, seedSong, playWhenReady = true, keepHeartMode = true)
                }
            }.onFailure {
                stopHeartModeSession()
                toast(it.message ?: "心动模式失败")
            }
        }
    }

    private suspend fun replaceUpcomingInternal(upcomingSongs: List<MediaItem>, playlistId: Long) {
        restoreJob.join()
        val current = _currentSong.value ?: return
        val playlist = _playlist.value
        val currentIndex = playlist.indexOfFirst { it.mediaId == current.mediaId }
        if (currentIndex < 0) return

        val nextSongs = upcomingSongs.distinctBy { it.mediaId }
        val merged = playlist.take(currentIndex + 1) + nextSongs
        val removeFrom = currentIndex + 1
        if (player.mediaItemCount > removeFrom) {
            player.removeMediaItems(removeFrom, player.mediaItemCount)
        }
        player.addMediaItems(nextSongs)
        _playlist.value = merged
        withContext(Dispatchers.IO) {
            db.playlistDao().clear()
            db.playlistDao().insertAll(merged.map { it.toSongEntity() })
        }
    }

    private fun replaceAllInternal(
        songList: List<MediaItem>,
        song: MediaItem,
        playWhenReady: Boolean,
        keepHeartMode: Boolean = false
    ) {
        launch(Dispatchers.Main.immediate) {
            if (!keepHeartMode) {
                stopHeartModeSession()
            }
            restoreJob.join()
            withContext(Dispatchers.IO) {
                db.playlistDao().clear()
                db.playlistDao().insertAll(songList.map { it.toSongEntity() })
            }
            player.setMediaItems(songList)
            _playlist.value = songList
            _currentSong.value = song
            playInternal(song.mediaId, playWhenReady)
        }
    }

    @MainThread
    override fun play(mediaId: String) {
        launch(Dispatchers.Main.immediate) {
            restoreJob.join()
            playInternal(mediaId, true)
        }
    }

    private fun playInternal(mediaId: String, playWhenReady: Boolean) {
        val playlist = _playlist.value
        if (playlist.isEmpty()) {
            return
        }
        val index = playlist.indexOfFirst { it.mediaId == mediaId }
        if (index < 0) {
            return
        }

        stop()
        player.seekTo(index, 0)
        player.prepare()
        if (playWhenReady) {
            player.play()
        } else {
            player.pause()
        }

        _currentSong.value = playlist[index]
        _playProgress.value = 0
        _bufferingPercent.value = 0
        resetScrobbleSession()
    }

    @MainThread
    override fun delete(song: MediaItem) {
        launch(Dispatchers.Main.immediate) {
            restoreJob.join()
            val playlist = _playlist.value.toMutableList()
            val index = playlist.indexOfFirst { it.mediaId == song.mediaId }
            if (index < 0) return@launch
            if (playlist.size == 1) {
                clearPlaylist()
            } else {
                playlist.removeAt(index)
                _playlist.value = playlist
                withContext(Dispatchers.IO) {
                    db.playlistDao().delete(song.toSongEntity())
                }
                player.removeMediaItem(index)
            }
        }
    }

    @MainThread
    override fun clearPlaylist() {
        stopHeartModeSession()
        launch(Dispatchers.Main.immediate) {
            restoreJob.join()
            withContext(Dispatchers.IO) {
                db.playlistDao().clear()
            }
            stop()
            player.clearMediaItems()
            _playlist.value = emptyList()
            _currentSong.value = null
        }
    }

    @MainThread
    override fun playPause() {
        if (restoreJob.isCompleted.not()) {
            launch(Dispatchers.Main.immediate) {
                restoreJob.join()
                playPause()
            }
            return
        }
        if (player.mediaItemCount == 0) return
        when (player.playbackState) {
            Player.STATE_IDLE -> {
                player.prepare()
                player.play()
                _playState.value = PlayState.Preparing
            }

            Player.STATE_BUFFERING -> {
                stop()
            }

            Player.STATE_READY -> {
                if (player.isPlaying) {
                    player.pause()
                    _playState.value = PlayState.Pause
                } else {
                    player.play()
                    _playState.value = PlayState.Playing
                }
            }

            Player.STATE_ENDED -> {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }
    }

    @MainThread
    override fun next() {
        if (restoreJob.isCompleted.not()) {
            launch(Dispatchers.Main.immediate) {
                restoreJob.join()
                next()
            }
            return
        }
        if (player.mediaItemCount == 0) return
        _playProgress.value = 0
        _bufferingPercent.value = 0
        player.seekToNextMediaItem()
        player.prepare()
        player.play()
    }

    @MainThread
    override fun prev() {
        if (restoreJob.isCompleted.not()) {
            launch(Dispatchers.Main.immediate) {
                restoreJob.join()
                prev()
            }
            return
        }
        if (player.mediaItemCount == 0) return
        _playProgress.value = 0
        _bufferingPercent.value = 0
        player.seekToPreviousMediaItem()
        player.prepare()
        player.play()
    }

    @MainThread
    override fun seekTo(msec: Int) {
        if (restoreJob.isCompleted.not()) {
            launch(Dispatchers.Main.immediate) {
                restoreJob.join()
                seekTo(msec)
            }
            return
        }
        if (player.playbackState == Player.STATE_READY) {
            player.seekTo(msec.toLong())
            _playProgress.value = msec.toLong()
        }
    }

    @MainThread
    override fun getAudioSessionId(): Int {
        return audioSessionId
    }

    @MainThread
    override fun setPlayMode(mode: PlayMode) {
        ConfigPreferences.playMode = mode.value
        _playMode.value = mode
        when (mode) {
            PlayMode.Loop -> {
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = false
            }

            PlayMode.Shuffle -> {
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = true
            }

            PlayMode.Single -> {
                player.repeatMode = Player.REPEAT_MODE_ONE
                player.shuffleModeEnabled = false
            }
        }
    }

    @MainThread
    override fun stop() {
        finishScrobbleSession()
        resetScrobbleSession()
        player.stop()
        stopProgressUpdates(reset = true)
        _playState.value = PlayState.Idle
    }

    private fun updateProgressUpdates(isPlaying: Boolean) {
        if (isPlaying) {
            startProgressUpdates()
        } else {
            _playProgress.value = player.currentPosition
            stopProgressUpdates(reset = false)
        }
    }

    private fun startProgressUpdates() {
        if (progressJob?.isActive == true) return
        progressJob = launch(Dispatchers.Main.immediate) {
            while (true) {
                val position = player.currentPosition
                val hasUi = _playProgress.subscriptionCount.value > 0
                if (hasUi) {
                    _playProgress.value = position
                }
                updateScrobble(position)
                // 界面不可见时降低到 5 秒一次，减少后台唤醒
                delay(if (hasUi) 1000L else 5000L)
            }
        }
    }

    private fun stopProgressUpdates(reset: Boolean) {
        progressJob?.cancel()
        progressJob = null
        if (reset) {
            _playProgress.value = 0
        }
    }

    /**
     * 根据设置解析心动模式的拉取锚点
     * - current: 当前播放歌曲（默认）
     * - app_open: 应用打开时（上次会话恢复）的歌曲
     * - favorite_random: 我喜欢的音乐歌单中的随机歌曲
     */
    private suspend fun resolveHeartModeAnchor(seedSongId: Long): Long {
        return when (ConfigPreferences.heartModeAnchor) {
            "app_open" -> appOpenSongId.takeIf { it > 0 } ?: seedSongId
            "favorite_random" -> runCatching {
                val uid = CommonApp.app.userService().getUserId()
                if (uid > 0) {
                    MineApi.get().getMyLikeSongList(uid).ids.randomOrNull()
                } else {
                    null
                }
            }.getOrNull() ?: seedSongId
            else -> seedSongId
        }
    }

    private fun maybeAppendHeartModeSongs(current: MediaItem?) {
        val session = heartModeSession ?: return
        current ?: return
        if (heartModeAppendJob?.isActive == true) return
        val playlist = _playlist.value
        val currentIndex = playlist.indexOfFirst { it.mediaId == current.mediaId }
        if (currentIndex < 0) return
        if (playlist.size - currentIndex - 1 > HEART_MODE_APPEND_THRESHOLD) return

        val seedSongId = session.seedSongId
        val lastMusicId = session.lastMusicId
        if (seedSongId <= 0 || lastMusicId <= 0) return
        heartModeAppendJob = launch(Dispatchers.Main.immediate) {
            kotlin.runCatching {
                val newSongs = withContext(Dispatchers.IO) {
                    DiscoverApi.get()
                        .getHeartModeSongs(
                            seedSongId,
                            session.playlistId,
                            sid = lastMusicId,
                            count = HEART_MODE_FETCH_COUNT
                        )
                        .data
                        .let(::filterHeartModeItems)
                        .map { it.songInfo }
                        .filter { it.id > 0 }
                }
                val lastId = newSongs.lastOrNull()?.id
                val distinctSongs = newSongs
                    .distinctBy { it.id }
                    .map { it.toMediaItem(session.playlistId) }
                val existingIds = _playlist.value.mapTo(mutableSetOf()) { it.mediaId }
                distinctSongs.filterNot { it.mediaId in existingIds } to lastId
            }.onSuccess { (appendList, lastId) ->
                // 无论是否还有新歌，都推进翻页游标，避免下一轮重复拉同一批
                if (lastId != null && lastId > 0) {
                    val sessionNow = heartModeSession
                    if (sessionNow != null) {
                        sessionNow.lastMusicId = lastId
                    }
                }
                if (appendList.isEmpty()) {
                    // 当前锚点的推荐池已翻完：以当前播放歌曲为锚重新开始一轮
                    val currentSongId = _currentSong.value?.getSongId() ?: return@onSuccess
                    val sessionNow = heartModeSession
                    if (sessionNow != null && currentSongId > 0) {
                        sessionNow.seedSongId = currentSongId
                        sessionNow.lastMusicId = currentSongId
                    }
                    return@onSuccess
                }
                val merged = _playlist.value + appendList
                _playlist.value = merged
                appendList.forEach { player.addMediaItem(it) }
                withContext(Dispatchers.IO) {
                    db.playlistDao().clear()
                    db.playlistDao().insertAll(merged.map { it.toSongEntity() })
                }
            }
        }
    }

    private fun stopHeartModeSession() {
        heartModeSession = null
        heartModeAppendJob?.cancel()
        heartModeAppendJob = null
        _heartModeEnabled.value = false
    }
    /**
     * 根据设置过滤推荐列表：
     * - standard（标准模式/强相关）：只保留 recommended = false 的强相关推荐，
     *   过滤掉探索类算法（mae/tiger 多兴趣向量召回）带来的风格跳跃；
     * - explore（探索模式/弱相关）：保留全部推荐。
     * 过滤后为空则退回全量，避免队列断供。
     */
    private fun filterHeartModeItems(items: List<HeartModeItemData>): List<HeartModeItemData> {
        if (ConfigPreferences.heartModeStyle != "standard") {
            return items
        }
        val related = items.filterNot { it.recommended }
        return related.ifEmpty { items }
    }


    private fun startScrobbleSessionIfNeeded() {
        val current = _currentSong.value ?: return
        if (current.isLocal()) return
        val songId = current.getSongId()
        if (songId <= 0) return
        val duration = current.mediaMetadata.getDuration()
        if (duration <= 0) return
        if (playSessionMediaId != current.mediaId) {
            resetScrobbleSession()
            playSessionMediaId = current.mediaId
            playSessionSongId = songId
            playSessionSourceId = current.getSourcePlaylistId().takeIf { it > 0 } ?: 0L
            playSessionDurationMs = duration
            playSessionLastPositionMs = player.currentPosition
        }
        if (!playSessionStartedReported) {
            playSessionStartedReported = true
            ScrobbleReporter.reportStart(playSessionSongId, playSessionSourceId)
        }
    }

    private fun updateScrobble(position: Long) {
        val current = _currentSong.value ?: return
        if (current.isLocal()) return
        startScrobbleSessionIfNeeded()
        if (playSessionMediaId != current.mediaId) return
        if (playSessionDurationMs <= 0) return

        val delta = position - playSessionLastPositionMs
        playSessionLastPositionMs = position
        if (delta in 1..SCROBBLE_MAX_TICK_MS) {
            playSessionListenedMs += delta
        }

        val duration = playSessionDurationMs
        val reachedThreshold = position >= duration * 8 / 10 || position >= duration - 1000
        val listenedEnough = playSessionListenedMs >= minOf(duration / 2, SCROBBLE_MIN_LISTEN_MS)
        if (!playSessionPlayReported && reachedThreshold && listenedEnough) {
            playSessionPlayReported = true
            ScrobbleReporter.reportPlay(
                playSessionSongId,
                playSessionSourceId,
                (playSessionListenedMs / 1000).coerceAtLeast(1L)
            )
        }
    }

    private fun finishScrobbleSession() {
        if (playSessionPlayReported || playSessionMediaId == null) return
        val duration = playSessionDurationMs
        if (duration <= 0) return
        val listenedEnough = playSessionListenedMs >= minOf(duration / 2, SCROBBLE_MIN_LISTEN_MS)
        val reachedThreshold = playSessionLastPositionMs >= duration * 8 / 10 ||
            playSessionLastPositionMs >= duration - 1000
        if (listenedEnough && reachedThreshold) {
            playSessionPlayReported = true
            ScrobbleReporter.reportPlay(
                playSessionSongId,
                playSessionSourceId,
                (playSessionListenedMs / 1000).coerceAtLeast(1L)
            )
        }
    }

    private fun resetScrobbleSession() {
        playSessionMediaId = null
        playSessionSongId = 0
        playSessionSourceId = 0
        playSessionDurationMs = 0
        playSessionListenedMs = 0
        playSessionLastPositionMs = 0
        playSessionStartedReported = false
        playSessionPlayReported = false
    }

    private data class HeartModeSession(
        val playlistId: Long,
        var seedSongId: Long,
        var lastMusicId: Long,
    )

    private companion object {
        private const val HEART_MODE_FETCH_COUNT = 30
        private const val HEART_MODE_APPEND_THRESHOLD = 3
        private const val SCROBBLE_MAX_TICK_MS = 7_000L
        private const val SCROBBLE_MIN_LISTEN_MS = 30_000L
    }
}
