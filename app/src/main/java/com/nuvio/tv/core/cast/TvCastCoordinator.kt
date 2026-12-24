package com.nuvio.tv.core.cast

import android.os.Build
import android.os.Handler
import android.os.Looper
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.domain.model.AuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

interface TvCastPlayerHandle {
    fun currentStatus(deviceName: String): CastStatusResponse
    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekBy(deltaMs: Long)
    fun stop()
}

@Singleton
class TvCastCoordinator @Inject constructor(
    private val authManager: AuthManager,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _pendingPlayRequest = MutableStateFlow<CastPlayRequest?>(null)
    val pendingPlayRequest: StateFlow<CastPlayRequest?> = _pendingPlayRequest.asStateFlow()

    @Volatile
    private var activePlayer: TvCastPlayerHandle? = null

    @Volatile
    private var pendingSeekPositionMs: Long? = null

    @Volatile
    private var pendingSeekTargetKey: String? = null

    @Volatile
    private var pendingLaunchRequest: CastPlayRequest? = null

    @Volatile
    private var pendingLaunchAtMs: Long = 0L

    @Volatile
    var isMainActivityResumed: Boolean = false
        private set

    fun setMainActivityResumed(resumed: Boolean) {
        isMainActivityResumed = resumed
    }

    val deviceName: String
        get() = Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "Nuvio TV"

    fun currentAccountHash(): String? {
        val userId = (authManager.authState.value as? AuthState.FullAccount)?.userId ?: return null
        return castAccountHash(userId)
    }

    fun submitPlayRequest(request: CastPlayRequest) {
        val previousPlayer = activePlayer
        activePlayer = null
        if (previousPlayer != null) {
            mainHandler.post {
                runCatching { previousPlayer.pause() }
            }
        }
        pendingLaunchRequest = request
        pendingLaunchAtMs = android.os.SystemClock.elapsedRealtime()
        if (request.positionMs > 0L) {
            pendingSeekPositionMs = request.positionMs
            pendingSeekTargetKey = request.videoId ?: request.streamUrl ?: request.contentId
        } else {
            pendingSeekPositionMs = null
            pendingSeekTargetKey = null
        }
        _pendingPlayRequest.value = request
    }

    fun consumePlayRequest(): CastPlayRequest? {
        val current = _pendingPlayRequest.value
        if (current != null) {
            _pendingPlayRequest.value = null
        }
        return current
    }

    fun consumePendingSeekMs(videoId: String?, streamUrl: String?, contentId: String?): Long? {
        val seekMs = pendingSeekPositionMs ?: return null
        val targetKey = pendingSeekTargetKey
        if (targetKey == null || targetKey == videoId || targetKey == streamUrl || targetKey == contentId) {
            pendingSeekPositionMs = null
            pendingSeekTargetKey = null
            return seekMs
        }
        return null
    }

    fun registerPlayer(handle: TvCastPlayerHandle) {
        activePlayer = handle
        pendingLaunchRequest = null
    }

    fun unregisterPlayer(handle: TvCastPlayerHandle) {
        if (activePlayer === handle) {
            activePlayer = null
        }
    }

    fun getStatus(): CastStatusResponse {
        val handle = activePlayer
        if (handle == null) {
            val pending = pendingLaunchRequest
            if (pending != null && android.os.SystemClock.elapsedRealtime() - pendingLaunchAtMs < 30_000L) {
                val subtitle = if (pending.season != null && pending.episode != null) {
                    buildString {
                        append("S${pending.season} E${pending.episode}")
                        pending.episodeTitle?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                    }
                } else {
                    pending.episodeTitle?.takeIf { it.isNotBlank() }
                }
                return CastStatusResponse(
                    deviceName = deviceName,
                    isActive = true,
                    isPlaying = false,
                    title = pending.contentName?.takeIf { it.isNotBlank() } ?: pending.title,
                    subtitle = subtitle,
                    poster = pending.poster,
                    positionMs = pending.positionMs,
                    durationMs = 0L,
                    contentId = pending.contentId,
                    contentType = pending.contentType,
                    season = pending.season,
                    episode = pending.episode,
                )
            }
            pendingLaunchRequest = null
            return CastStatusResponse(deviceName = deviceName, isActive = false)
        }
        return runOnMainSync {
            handle.currentStatus(deviceName)
        } ?: CastStatusResponse(deviceName = deviceName, isActive = false)
    }

    fun handleControl(request: CastControlRequest): CastStatusResponse {
        val handle = activePlayer ?: return CastStatusResponse(deviceName = deviceName, isActive = false)
        runOnMainSync {
            when (request.action.lowercase()) {
                "play" -> handle.play()
                "pause" -> handle.pause()
                "toggle", "play_pause" -> handle.togglePlayPause()
                "seek_to" -> request.positionMs?.let { handle.seekTo(it.coerceAtLeast(0L)) }
                "seek_by" -> request.deltaMs?.let { handle.seekBy(it) }
                "stop" -> handle.stop()
            }
            Unit
        }
        return getStatus()
    }

    private fun <T> runOnMainSync(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).getOrNull()
        }
        val latch = CountDownLatch(1)
        var result: T? = null
        mainHandler.post {
            try {
                result = runCatching(block).getOrNull()
            } finally {
                latch.countDown()
            }
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        return result
    }
}
