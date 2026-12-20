package com.homestock.data.remote

import android.util.Log
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

data class SyncEvent(
    val entity: String,
    val action: String,
    val id: Long,
)

/**
 * Persistent WebSocket with automatic reconnection (exponential backoff).
 * Emits [SyncEvent]s that the repository uses to refresh the local cache.
 *
 * Threading: OkHttp invokes listener callbacks on its own threads while
 * connect()/disconnect() come from the UI, so every mutable field is guarded
 * by [lock]. Callbacks from a socket that is no longer the current one (old
 * NAS address, replaced after a failure) are ignored.
 */
class RealtimeClient(
    private val scope: CoroutineScope,
    private val gson: Gson = Gson(),
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val lock = Any()

    // Guarded by [lock]; @Volatile so lock-free reads see fresh values.
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var currentUrl: String? = null
    @Volatile private var shouldReconnect = false
    @Volatile private var backoffMs = INITIAL_BACKOFF_MS
    private var reconnectJob: Job? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    val events = MutableSharedFlow<SyncEvent>(extraBufferCapacity = 32)

    fun connect(wsUrl: String) {
        synchronized(lock) {
            if (wsUrl == currentUrl && shouldReconnect && webSocket != null) return
            // New address (or nothing open): drop whatever was there so a
            // late callback from the old socket can't flip our state.
            val previous = webSocket
            webSocket = null
            reconnectJob?.cancel()
            reconnectJob = null
            currentUrl = wsUrl
            shouldReconnect = true
            backoffMs = INITIAL_BACKOFF_MS
            _connected.value = false
            previous?.cancel()
            openSocketLocked()
        }
    }

    fun disconnect() {
        synchronized(lock) {
            shouldReconnect = false
            reconnectJob?.cancel()
            reconnectJob = null
            val previous = webSocket
            webSocket = null
            _connected.value = false
            previous?.close(1000, "client closing")
        }
    }

    /** Must be called with [lock] held. */
    private fun openSocketLocked() {
        val url = currentUrl ?: return
        val request = runCatching { Request.Builder().url(url).build() }.getOrElse { e ->
            // Malformed NAS address: stay offline (no retry loop) until a
            // valid address is configured through connect().
            Log.w(TAG, "Invalid realtime URL $url: ${e.message}")
            return
        }
        val socket = runCatching { client.newWebSocket(request, Listener()) }.getOrElse { e ->
            Log.w(TAG, "Cannot open realtime socket: ${e.message}")
            scheduleReconnectLocked()
            return
        }
        webSocket = socket
    }

    /** Must be called with [lock] held. Keeps at most one pending reconnect. */
    private fun scheduleReconnectLocked() {
        if (!shouldReconnect) return
        if (reconnectJob?.isActive == true) return
        val wait = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        reconnectJob = scope.launch {
            delay(wait)
            synchronized(lock) {
                if (!isActive) return@launch
                reconnectJob = null
                if (shouldReconnect && webSocket == null) openSocketLocked()
            }
        }
    }

    private fun isCurrent(socket: WebSocket): Boolean = socket === webSocket

    /** The socket closed or failed: forget it and retry with backoff. */
    private fun onSocketGone(socket: WebSocket) {
        synchronized(lock) {
            if (!isCurrent(socket)) return
            webSocket = null
            _connected.value = false
            scheduleReconnectLocked()
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) {
                if (!isCurrent(webSocket)) return
                backoffMs = INITIAL_BACKOFF_MS
                _connected.value = true
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!isCurrent(webSocket)) return
            val event = runCatching { gson.fromJson(text, SyncEvent::class.java) }
                .getOrNull() ?: return
            events.tryEmit(event)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Acknowledge the server's close frame, then reconnect (a NAS
            // restart closes cleanly and must not leave us offline forever).
            runCatching { webSocket.close(1000, null) }
            onSocketGone(webSocket)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            onSocketGone(webSocket)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            onSocketGone(webSocket)
        }
    }

    private companion object {
        const val TAG = "RealtimeClient"
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
    }
}
