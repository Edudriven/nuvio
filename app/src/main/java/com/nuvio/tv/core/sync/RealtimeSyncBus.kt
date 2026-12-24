package com.nuvio.tv.core.sync

import android.util.Log
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.domain.model.AuthState
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "RealtimeSyncBus"
private const val REALTIME_SYNC_EVENT = "sync_changed"

enum class RealtimeSyncScope(val wireName: String) {
    ADDONS("addons"),
    PLUGINS("plugins"),
    LIBRARY("library"),
    WATCH_PROGRESS("watch_progress"),
    WATCHED_ITEMS("watched_items"),
    PROFILES("profiles"),
    PROFILE_SETTINGS("profile_settings"),
    COLLECTIONS("collections"),
    HOME_CATALOG_SETTINGS("home_catalog_settings"),
    ALL("all"),
    ;

    companion object {
        fun fromWireName(raw: String?): RealtimeSyncScope? =
            entries.firstOrNull { it.wireName == raw }
    }
}

data class RealtimeSyncSignal(
    val scope: RealtimeSyncScope,
    val profileId: Int? = null,
)

@Singleton
class RealtimeSyncBus @Inject constructor(
    private val supabaseClient: SupabaseClient,
    private val authManager: AuthManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val localSenderId = UUID.randomUUID().toString()
    private val isForeground = MutableStateFlow(false)

    private val _incomingSignals = MutableSharedFlow<RealtimeSyncSignal>(extraBufferCapacity = 64)
    val incomingSignals: SharedFlow<RealtimeSyncSignal> = _incomingSignals.asSharedFlow()

    private var activeUserId: String? = null
    private var activeChannel: RealtimeChannel? = null
    private var listenJob: Job? = null

    init {
        scope.launch {
            combine(authManager.authState, isForeground) { auth, foreground ->
                if (!foreground) {
                    null
                } else {
                    (auth as? AuthState.FullAccount)?.userId?.trim()?.takeIf { it.isNotEmpty() }
                }
            }.collectLatest { targetUserId ->
                updateSubscription(targetUserId)
            }
        }
    }

    fun setForeground(foreground: Boolean) {
        isForeground.value = foreground
    }

    fun notifyPushed(syncScope: RealtimeSyncScope, profileId: Int? = null) {
        val channel = synchronized(lock) { activeChannel } ?: return
        if (channel.status.value != RealtimeChannel.Status.SUBSCRIBED) return

        val payload = buildJsonObject {
            put("scope", JsonPrimitive(syncScope.wireName))
            if (profileId != null) {
                put("profileId", JsonPrimitive(profileId))
            }
            put("sender", JsonPrimitive(localSenderId))
        }

        scope.launch {
            runCatching {
                channel.broadcast(REALTIME_SYNC_EVENT, payload)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Log.d(TAG, "Realtime broadcast failed for ${syncScope.wireName}: ${error.message}")
            }
        }
    }

    private suspend fun updateSubscription(targetUserId: String?) {
        val previousToClose: Pair<RealtimeChannel?, Job?>? = synchronized(lock) {
            if (activeUserId == targetUserId) {
                null
            } else {
                val oldChannel = activeChannel
                val oldJob = listenJob
                activeUserId = targetUserId
                activeChannel = null
                listenJob = null
                oldChannel to oldJob
            }
        }

        if (previousToClose != null) {
            previousToClose.second?.cancel()
            runCatching { previousToClose.first?.unsubscribe() }
            runCatching {
                previousToClose.first?.let { supabaseClient.realtime.removeChannel(it) }
            }
        }

        if (targetUserId == null) return

        runCatching {
            val channel = supabaseClient.channel("nuvio-sync:$targetUserId") {
                broadcast {
                    receiveOwnBroadcasts = false
                    acknowledgeBroadcasts = false
                }
            }
            val job = scope.launch {
                channel.broadcastFlow<JsonObject>(REALTIME_SYNC_EVENT).collect { payload ->
                    val sender = payload["sender"]?.jsonPrimitive?.contentOrNull
                    if (sender == localSenderId) return@collect
                    val syncScope = RealtimeSyncScope.fromWireName(
                        payload["scope"]?.jsonPrimitive?.contentOrNull,
                    ) ?: return@collect
                    val profileId = payload["profileId"]?.jsonPrimitive?.intOrNull
                    _incomingSignals.tryEmit(RealtimeSyncSignal(syncScope, profileId))
                }
            }
            synchronized(lock) {
                if (activeUserId != targetUserId) {
                    job.cancel()
                    return@runCatching
                }
                activeChannel = channel
                listenJob = job
            }
            channel.subscribe(blockUntilSubscribed = false)
            Log.i(TAG, "Subscribed to realtime sync channel for user=$targetUserId")
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "Failed to subscribe to realtime sync channel", error)
        }
    }
}
