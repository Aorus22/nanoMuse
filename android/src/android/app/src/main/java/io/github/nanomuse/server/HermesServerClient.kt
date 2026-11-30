package io.github.nanomuse.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class HermesAuthException(message: String = "Unauthorized") : IOException(message)

class HermesApiException(val statusCode: Int, message: String) : IOException(message)

/**
 * Direct HTTP + WebSocket client for the nanoMuse / Hermes backend (`nanomuse/server/api.py`).
 *
 * Security invariants:
 * - Bearer credentials are sent only via `Authorization: Bearer <token>` on REST requests and in
 *   the first WebSocket frame (`{"kind": "auth", "token": ...}`), never in URL query parameters.
 * - Credentials and `Authorization` headers are never logged.
 */
class HermesServerClient(
    private val baseUrlProvider: () -> String,
    private val tokenProvider: () -> String,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    interface WsHandle {
        fun close()
    }

    interface WsListener {
        fun onConnected()
        fun onDisconnected()
        fun onAuthError()
        fun onGone()
        fun onMessage(frame: JSONObject)
    }

    suspend fun health(): HermesHealth = withContext(Dispatchers.IO) {
        val obj = getJson("/api/health")
        HermesHealth(
            ok = obj.optBoolean("ok", false),
            version = obj.optString("version", ""),
            auth = obj.optBoolean("auth", true),
        )
    }

    suspend fun state(): HermesStateSnapshot = withContext(Dispatchers.IO) {
        HermesStateSnapshot.fromJson(getJson("/api/state"))
    }

    suspend fun threads(): List<HermesThreadMeta> = withContext(Dispatchers.IO) {
        HermesThreadMeta.listFromJson(getJsonArray("/api/threads"))
    }

    suspend fun createThread(title: String): HermesThreadMeta = withContext(Dispatchers.IO) {
        val body = JSONObject().put("title", title)
        HermesThreadMeta.fromJson(postJson("/api/threads", body))
    }

    suspend fun renameThread(threadId: String, title: String): HermesThreadMeta = withContext(Dispatchers.IO) {
        val body = JSONObject().put("title", title)
        HermesThreadMeta.fromJson(requestJson("PATCH", "/api/threads/${enc(threadId)}", body))
    }

    suspend fun deleteThread(threadId: String): Unit = withContext(Dispatchers.IO) {
        requestJson("DELETE", "/api/threads/${enc(threadId)}", null)
    }

    suspend fun clearThread(threadId: String): Unit = withContext(Dispatchers.IO) {
        postJson("/api/threads/${enc(threadId)}/clear", JSONObject())
    }

    suspend fun events(
        threadId: String,
        limit: Int = 200,
        before: String? = null,
    ): Triple<HermesThreadMeta?, List<HermesTimelineEvent>, Boolean> = withContext(Dispatchers.IO) {
        val qs = buildString {
            append("?limit=").append(limit)
            if (!before.isNullOrBlank()) {
                append("&before=").append(URLEncoder.encode(before, "UTF-8"))
            }
        }
        val obj = getJson("/api/threads/${enc(threadId)}/events$qs")
        val meta = obj.optJSONObject("thread")?.let { HermesThreadMeta.fromJson(it) }
        val events = HermesTimelineEvent.listFromJson(obj.optJSONArray("events"))
        val hasMore = obj.optBoolean("has_more", false)
        Triple(meta, events, hasMore)
    }

    suspend fun send(
        threadId: String,
        text: String,
        language: String = "",
    ): Pair<HermesTimelineEvent?, HermesThreadMeta?> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("text", text)
            .put("files", JSONArray())
            .put("language", language)
        val obj = postJson("/api/threads/${enc(threadId)}/send", body)
        val ev = obj.optJSONObject("event")?.let { HermesTimelineEvent.fromJson(it) }
        val meta = obj.optJSONObject("thread")?.let { HermesThreadMeta.fromJson(it) }
        ev to meta
    }

    suspend fun stopThread(threadId: String): Boolean = withContext(Dispatchers.IO) {
        val obj = postJson("/api/threads/${enc(threadId)}/stop", JSONObject())
        obj.optBoolean("ok", true)
    }

    suspend fun decideApproval(
        approvalId: String,
        approved: Boolean,
        scope: String = "once",
        reason: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("approved", approved)
            .put("scope", scope)
            .put("reason", reason)
        val obj = postJson("/api/approvals/${enc(approvalId)}", body)
        obj.optBoolean("ok", true)
    }

    suspend fun activity(limit: Int = 100): HermesActivitySnapshot = withContext(Dispatchers.IO) {
        HermesActivitySnapshot.fromJson(getJson("/api/activity?n=$limit"))
    }

    suspend fun reminders(): List<HermesReminderItem> = withContext(Dispatchers.IO) {
        val obj = getJson("/api/upcoming")
        HermesReminderItem.listFromJson(obj.optJSONArray("reminders"))
    }

    suspend fun memories(): List<HermesMemoryItem> = withContext(Dispatchers.IO) {
        HermesMemoryItem.listFromJson(getJsonArray("/api/memory"))
    }

    suspend fun feedPosts(): HermesFeedPostsSnapshot = withContext(Dispatchers.IO) {
        HermesFeedPostsSnapshot.fromJson(getJson("/api/feed/posts"))
    }

    suspend fun updateFeedInstructions(
        instructions: String? = null,
        daily: Boolean? = null,
        time: String? = null,
    ): HermesFeedPostsSnapshot = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (instructions != null) put("instructions", instructions)
            if (daily != null) put("daily", daily)
            if (time != null) put("time", time)
        }
        HermesFeedPostsSnapshot.fromJson(requestJson("PUT", "/api/feed/instructions", body))
    }

    suspend fun refreshFeedPosts(): HermesFeedPostsSnapshot = withContext(Dispatchers.IO) {
        HermesFeedPostsSnapshot.fromJson(postJson("/api/feed/posts/refresh", JSONObject()))
    }

    suspend fun toggleFeedLike(postId: String): HermesFeedPost? = withContext(Dispatchers.IO) {
        val obj = postJson("/api/feed/posts/${enc(postId)}/like", JSONObject())
        obj.optJSONObject("post")?.let { HermesFeedPost.fromJson(it) }
    }

    suspend fun deleteFeedPost(postId: String): Boolean = withContext(Dispatchers.IO) {
        val obj = requestJson("DELETE", "/api/feed/posts/${enc(postId)}", null)
        obj.optBoolean("ok", true)
    }

    fun connectWs(listener: WsListener): WsHandle {
        val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "hermes-ws-timer").apply { isDaemon = true }
        }
        var closed = false
        var attempt = 0
        var activeWs: WebSocket? = null
        var retryFuture: ScheduledFuture<*>? = null

        fun scheduleReconnect() {
            if (closed) return
            val delayMs = (500L * (1L shl attempt.coerceAtMost(5))).coerceAtMost(15_000L)
            attempt++
            retryFuture?.cancel(false)
            retryFuture = scheduler.schedule({
                if (!closed) {
                    val url = HermesServerConfig.wsUrl(baseUrlProvider())
                    if (url.isNotBlank()) {
                        val req = Request.Builder().url(url).build()
                        // Open handled by outer open()
                        activeWs = httpClient.newWebSocket(req, createSocketListener(
                            onOpened = { ws ->
                                val tok = tokenProvider().trim()
                                if (tok.isNotEmpty()) {
                                    ws.send(JSONObject().put("kind", "auth").put("token", tok).toString())
                                }
                                attempt = 0
                                listener.onConnected()
                            },
                            onFrame = { listener.onMessage(it) },
                            onClosedCode = { code ->
                                listener.onDisconnected()
                                when (code) {
                                    WS_UNAUTHORIZED -> {
                                        closed = true
                                        listener.onAuthError()
                                    }
                                    WS_GONE -> {
                                        closed = true
                                        listener.onGone()
                                    }
                                    else -> scheduleReconnect()
                                }
                            },
                            onFailed = {
                                listener.onDisconnected()
                                scheduleReconnect()
                            },
                        ))
                    }
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        }

        fun openNow() {
            if (closed) return
            val url = HermesServerConfig.wsUrl(baseUrlProvider())
            if (url.isBlank()) return
            val req = Request.Builder().url(url).build()
            activeWs = httpClient.newWebSocket(req, createSocketListener(
                onOpened = { ws ->
                    val tok = tokenProvider().trim()
                    if (tok.isNotEmpty()) {
                        ws.send(JSONObject().put("kind", "auth").put("token", tok).toString())
                    }
                    attempt = 0
                    listener.onConnected()
                },
                onFrame = { listener.onMessage(it) },
                onClosedCode = { code ->
                    listener.onDisconnected()
                    when (code) {
                        WS_UNAUTHORIZED -> {
                            closed = true
                            listener.onAuthError()
                        }
                        WS_GONE -> {
                            closed = true
                            listener.onGone()
                        }
                        else -> scheduleReconnect()
                    }
                },
                onFailed = {
                    listener.onDisconnected()
                    scheduleReconnect()
                },
            ))
        }

        openNow()

        return object : WsHandle {
            override fun close() {
                closed = true
                retryFuture?.cancel(false)
                activeWs?.close(1000, "bye")
                activeWs = null
                scheduler.shutdownNow()
            }
        }
    }

    private fun createSocketListener(
        onOpened: (WebSocket) -> Unit,
        onFrame: (JSONObject) -> Unit,
        onClosedCode: (Int) -> Unit,
        onFailed: () -> Unit,
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            onOpened(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > MAX_WS_FRAME_CHARS) {
                runCatching { webSocket.close(1009, "too_large") }
                return
            }
            val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
            onFrame(obj)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(1000, null) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            onClosedCode(code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            if (code == 401 || code == 403) {
                onClosedCode(WS_UNAUTHORIZED)
            } else {
                onFailed()
            }
        }
    }

    private fun getJson(path: String): JSONObject = requestJson("GET", path, null)

    private fun getJsonArray(path: String): JSONArray {
        val raw = executeRaw("GET", path, null)
        return JSONArray(raw)
    }

    private fun postJson(path: String, body: JSONObject): JSONObject = requestJson("POST", path, body)

    private fun requestJson(method: String, path: String, body: JSONObject?): JSONObject {
        val raw = executeRaw(method, path, body)
        return if (raw.isBlank()) JSONObject() else JSONObject(raw)
    }

    private fun executeRaw(method: String, path: String, body: JSONObject?): String {
        val base = HermesServerConfig.normalizeUrl(baseUrlProvider())
        if (base.isEmpty()) throw IOException("Server URL is not configured.")
        val builder = Request.Builder().url("$base$path")
        val bearer = tokenProvider().trim()
        if (bearer.isNotEmpty()) {
            builder.header("Authorization", "Bearer $bearer")
        }
        if (body != null) {
            builder.method(method, body.toString().toRequestBody(JSON_MEDIA))
        } else if (method == "POST" || method == "PUT" || method == "PATCH") {
            builder.method(method, "{}".toRequestBody(JSON_MEDIA))
        } else {
            builder.method(method, null)
        }
        httpClient.newCall(builder.build()).execute().use { res ->
            if (res.code == 401) throw HermesAuthException()
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: if (res.code >= 500) "Server error (${res.code})" else "Request failed (${res.code})"
                throw HermesApiException(res.code, detail)
            }
            return text
        }
    }

    private fun enc(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    companion object {
        const val WS_UNAUTHORIZED = 4401
        const val WS_GONE = 4404
        private const val MAX_WS_FRAME_CHARS = 4 * 1024 * 1024
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
