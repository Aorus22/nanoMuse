package io.github.nanomuse.server

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

data class HermesServerState(
    val connected: Boolean = false,
    val loaded: Boolean = false,
    val authError: Boolean = false,
    val gone: Boolean = false,
    val error: String? = null,
    val version: String = "",
    val engine: HermesEngine = HermesEngine.NATIVE,
    val features: HermesFeatures = HermesFeatures(),
    val profile: HermesProfile? = null,
    val status: HermesStatus = HermesStatus(),
    val threads: List<HermesThreadMeta> = emptyList(),
    val activeThread: String = HermesStatus.MAIN_THREAD,
    val events: Map<String, List<HermesTimelineEvent>> = emptyMap(),
    val hasMore: Map<String, Boolean> = emptyMap(),
    val streams: Map<String, HermesStream> = emptyMap(),
    val pendingApprovals: List<HermesTimelineEvent.Approval> = emptyList(),
    val activityTools: List<HermesActivityToolCall> = emptyList(),
    val activityTurns: List<HermesActivityTurn> = emptyList(),
    val feedPosts: List<HermesFeedPost> = emptyList(),
    val feedInstructions: String = "",
    val feedDaily: Boolean = true,
    val feedTime: String = "08:00",
    val refreshingFeed: Boolean = false,
    val reminders: List<HermesReminderItem> = emptyList(),
    val memories: List<HermesMemoryItem> = emptyList(),
    val loadingProfileData: Boolean = false,
    val loadingThread: String? = null,
) {
    val activeEvents: List<HermesTimelineEvent> get() = events[activeThread].orEmpty()
    val activeStream: HermesStream? get() = streams[activeThread]
    val activeThreadMeta: HermesThreadMeta? get() = threads.firstOrNull { it.id == activeThread }
    val activeHasMore: Boolean get() = hasMore[activeThread] == true
    val isActiveThreadWorking: Boolean
        get() = (status.isWorking && status.thread == activeThread) || activeStream != null
    val mergedActivityTools: List<HermesActivityToolCall>
        get() = HermesServerReducer.mergeActivityTools(activityTools, events, threads)
    val mergedActivityTurns: List<HermesActivityTurn>
        get() = HermesServerReducer.mergeActivityTurns(activityTurns, events, threads)
}

/**
 * Pure state reducer mirroring `nanoMuse/web/src/store.tsx`.
 */
object HermesServerReducer {
    fun applyHello(state: HermesServerState, snapshot: HermesStateSnapshot): HermesServerState {
        val nextActive = if (snapshot.threads.any { it.id == state.activeThread }) {
            state.activeThread
        } else {
            HermesStatus.MAIN_THREAD
        }
        return state.copy(
            loaded = true,
            authError = false,
            error = null,
            version = snapshot.version,
            engine = snapshot.engine,
            features = snapshot.features,
            profile = snapshot.profile,
            status = snapshot.status,
            threads = snapshot.threads,
            activeThread = nextActive,
            streams = emptyMap(),
            pendingApprovals = snapshot.pendingApprovals,
        )
    }

    fun applyEventsLoaded(
        state: HermesServerState,
        threadId: String,
        incoming: List<HermesTimelineEvent>,
        hasMore: Boolean,
        prepend: Boolean = false,
    ): HermesServerState {
        val existing = state.events[threadId].orEmpty()
        val merged = if (prepend) {
            val incomingIds = incoming.mapTo(HashSet()) { it.id }
            incoming + existing.filter { it.id !in incomingIds }
        } else {
            incoming
        }
        return state.copy(
            events = state.events + (threadId to merged),
            hasMore = state.hasMore + (threadId to hasMore),
            loadingThread = if (state.loadingThread == threadId) null else state.loadingThread,
        )
    }

    fun applyWsFrame(state: HermesServerState, frame: JSONObject): HermesServerState {
        return when (frame.optString("kind")) {
            "hello" -> {
                val snapObj = frame.optJSONObject("state") ?: return state
                applyHello(state, HermesStateSnapshot.fromJson(snapObj))
            }
            "event", "update" -> {
                val evObj = frame.optJSONObject("event") ?: return state
                val ev = HermesTimelineEvent.fromJson(evObj) ?: return state
                val isNewEvent = frame.optString("kind") == "event"
                val nextStreams = if (ev is HermesTimelineEvent.Assistant && state.streams[ev.thread]?.id == ev.id) {
                    state.streams - ev.thread
                } else {
                    state.streams
                }
                val nextThreads = if (isNewEvent) {
                    state.threads.map { t ->
                        if (t.id == ev.thread && ev.ts.isNotBlank()) t.copy(updatedAt = ev.ts) else t
                    }
                } else {
                    state.threads
                }
                val existingList = state.events[ev.thread]
                val nextEvents = if (existingList != null) {
                    state.events + (ev.thread to upsertEvent(existingList, ev))
                } else {
                    state.events
                }
                val nextApprovals = if (ev is HermesTimelineEvent.Approval) {
                    upsertApproval(state.pendingApprovals, ev)
                } else {
                    state.pendingApprovals
                }
                state.copy(
                    streams = nextStreams,
                    threads = nextThreads,
                    events = nextEvents,
                    pendingApprovals = nextApprovals,
                )
            }
            "stream_start" -> {
                val thread = frame.optString("thread").ifBlank { HermesStatus.MAIN_THREAD }
                val id = frame.optString("id")
                if (id.isBlank()) return state
                state.copy(
                    streams = state.streams + (thread to HermesStream(id = id)),
                )
            }
            "delta" -> {
                val thread = frame.optString("thread").ifBlank { HermesStatus.MAIN_THREAD }
                val id = frame.optString("id")
                val text = frame.optString("text", "")
                if (id.isBlank() || text.isEmpty()) return state
                val current = state.streams[thread]
                val next = if (current != null && current.id == id) {
                    current.copy(text = current.text + text)
                } else {
                    HermesStream(id = id, text = text)
                }
                state.copy(streams = state.streams + (thread to next))
            }
            "reasoning_delta" -> {
                val thread = frame.optString("thread").ifBlank { HermesStatus.MAIN_THREAD }
                val id = frame.optString("id")
                val text = frame.optString("text", "")
                if (id.isBlank() || text.isEmpty()) return state
                val current = state.streams[thread]
                val next = if (current != null && current.id == id) {
                    current.copy(reasoning = current.reasoning + text)
                } else {
                    HermesStream(id = id, reasoning = text)
                }
                state.copy(streams = state.streams + (thread to next))
            }
            "stream_end" -> {
                val thread = frame.optString("thread").ifBlank { HermesStatus.MAIN_THREAD }
                val id = frame.optString("id")
                val discard = frame.optBoolean("discard", false)
                val current = state.streams[thread] ?: return state
                if (current.id != id) return state
                val nextStreams = if (discard || (current.text.isBlank() && current.reasoning.isBlank())) {
                    state.streams - thread
                } else {
                    state.streams + (thread to current.copy(ended = true))
                }
                state.copy(streams = nextStreams)
            }
            "status" -> {
                val stObj = frame.optJSONObject("status") ?: return state
                val st = HermesStatus.fromJson(stObj)
                val currentStream = state.streams[st.thread]
                val nextStreams = if (currentStream?.ended == true && !st.isWorking) {
                    state.streams - st.thread
                } else {
                    state.streams
                }
                state.copy(status = st, streams = nextStreams)
            }
            "thread" -> {
                val tObj = frame.optJSONObject("thread") ?: return state
                val meta = HermesThreadMeta.fromJson(tObj)
                if (meta.id.isBlank()) return state
                val idx = state.threads.indexOfFirst { it.id == meta.id }
                val nextThreads = if (idx >= 0) {
                    state.threads.toMutableList().apply { set(idx, meta) }
                } else {
                    state.threads + meta
                }
                state.copy(threads = nextThreads)
            }
            "thread_deleted" -> {
                val thread = frame.optString("thread")
                if (thread.isBlank()) return state
                state.copy(
                    events = state.events - thread,
                    streams = state.streams - thread,
                    threads = state.threads.filterNot { it.id == thread },
                    pendingApprovals = state.pendingApprovals.filterNot { it.thread == thread },
                    activeThread = if (state.activeThread == thread) HermesStatus.MAIN_THREAD else state.activeThread,
                )
            }
            "thread_cleared" -> {
                val thread = frame.optString("thread")
                if (thread.isBlank()) return state
                state.copy(
                    events = state.events + (thread to emptyList()),
                    streams = state.streams - thread,
                    pendingApprovals = state.pendingApprovals.filterNot { it.thread == thread },
                )
            }
            "event_removed" -> {
                val thread = frame.optString("thread")
                val id = frame.optString("id")
                val existing = state.events[thread] ?: return state
                state.copy(
                    events = state.events + (thread to existing.filterNot { it.id == id }),
                )
            }
            else -> state
        }
    }

    private fun upsertEvent(list: List<HermesTimelineEvent>, ev: HermesTimelineEvent): List<HermesTimelineEvent> {
        val idx = list.indexOfFirst { it.id == ev.id }
        if (idx >= 0) {
            return list.toMutableList().apply { set(idx, ev) }
        }
        return list + ev
    }

    private fun upsertApproval(
        list: List<HermesTimelineEvent.Approval>,
        ev: HermesTimelineEvent.Approval,
    ): List<HermesTimelineEvent.Approval> {
        val rest = list.filterNot { it.id == ev.id }
        return if (ev.isPending) rest + ev else rest
    }

    fun mergeActivityTools(
        remote: List<HermesActivityToolCall>,
        events: Map<String, List<HermesTimelineEvent>>,
        threads: List<HermesThreadMeta>,
    ): List<HermesActivityToolCall> {
        val threadTitles = threads.associate { it.id to it.title }
        val byKey = LinkedHashMap<String, HermesActivityToolCall>()

        // Live/loaded timeline tool events take priority for freshest status & output
        for ((threadId, list) in events) {
            val title = threadTitles[threadId].orEmpty()
            for (ev in list) {
                if (ev is HermesTimelineEvent.Tool) {
                    val item = HermesActivityToolCall.fromToolEvent(ev, sessionTitle = title)
                    byKey[item.dedupKey] = item
                }
            }
        }
        for (item in remote) {
            val key = item.dedupKey
            val existing = byKey[key]
            if (existing == null && byKey.values.none { it.id == item.id }) {
                byKey[key] = item
            }
        }
        return byKey.values.sortedByDescending { it.ts }
    }

    fun mergeActivityTurns(
        remote: List<HermesActivityTurn>,
        events: Map<String, List<HermesTimelineEvent>>,
        threads: List<HermesThreadMeta>,
    ): List<HermesActivityTurn> {
        val threadTitles = threads.associate { it.id to it.title }
        val byId = LinkedHashMap<String, HermesActivityTurn>()

        // Group each loaded thread's timeline by User turn -> its tool calls + assistant replies
        for ((threadId, list) in events) {
            val sTitle = threadTitles[threadId].orEmpty().ifBlank { if (threadId == HermesStatus.MAIN_THREAD) "Main" else threadId }
            var curUser: HermesTimelineEvent.User? = null
            val curTools = ArrayList<HermesActivityToolCall>()
            val curReplies = ArrayList<String>()
            var curTs = ""

            fun flush() {
                val u = curUser ?: return
                if (curTools.isEmpty() && curReplies.isEmpty()) return
                val promptTitle = u.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty().ifBlank { sTitle }
                val replyFull = curReplies.joinToString("\n\n").trim()
                val subtitle = replyFull.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    .ifBlank { if (curTools.isNotEmpty()) "${curTools.size} steps" else "" }
                val hasBrowser = curTools.any {
                    it.tool.contains("browser", ignoreCase = true) || it.tool.contains("web", ignoreCase = true)
                }
                val hasTerminal = curTools.any {
                    it.tool.contains("terminal", ignoreCase = true) || it.tool.contains("shell", ignoreCase = true)
                }
                val category = when {
                    hasBrowser -> "browser"
                    hasTerminal -> "terminal"
                    else -> "general"
                }
                val status = if (curTools.any { it.status == HermesToolStatus.RUNNING }) "running" else "completed"
                val turnId = "turn_${u.id}"
                byId[turnId] = HermesActivityTurn(
                    id = turnId,
                    ts = curTs.ifBlank { u.ts },
                    threadId = threadId,
                    sessionTitle = sTitle,
                    title = promptTitle.take(120),
                    subtitle = subtitle.take(160),
                    reply = replyFull.take(800),
                    status = status,
                    category = category,
                    steps = curTools.toList(),
                )
            }

            for (ev in list) {
                when (ev) {
                    is HermesTimelineEvent.User -> {
                        flush()
                        curUser = ev
                        curTools.clear()
                        curReplies.clear()
                        curTs = ev.ts
                    }
                    is HermesTimelineEvent.Tool -> {
                        if (curUser != null) {
                            if (ev.ts.isNotBlank()) curTs = ev.ts
                            curTools += HermesActivityToolCall.fromToolEvent(ev, sessionTitle = sTitle)
                        }
                    }
                    is HermesTimelineEvent.Assistant -> {
                        if (curUser != null) {
                            if (ev.ts.isNotBlank()) curTs = ev.ts
                            if (ev.text.isNotBlank()) curReplies += ev.text.trim()
                        }
                    }
                    else -> Unit
                }
            }
            flush()
        }

        for (r in remote) {
            if (r.id !in byId) {
                byId[r.id] = r
            }
        }
        return byId.values.sortedByDescending { it.ts }
    }
}

/**
 * Process-level store for Direct Server Mode (`HermesServerClient` + `HermesServerReducer`).
 */
object HermesServerStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(HermesServerState())
    val state: StateFlow<HermesServerState> = _state.asStateFlow()

    private var appContext: Context? = null
    private var wsHandle: HermesServerClient.WsHandle? = null
    private var activeUrl: String = ""

    private val client: HermesServerClient by lazy {
        HermesServerClient(
            baseUrlProvider = { appContext?.let { HermesServerConfig.serverUrl(it) }.orEmpty() },
            tokenProvider = { appContext?.let { HermesServerConfig.token(it) }.orEmpty() },
        )
    }

    fun ensureConnected(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val cfg = HermesServerConfig.current(ctx)
        if (!cfg.isConfigured) {
            disconnect()
            return
        }
        if (wsHandle != null && activeUrl == cfg.serverUrl) return
        reconnect(ctx)
    }

    fun reconnect(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        wsHandle?.close()
        wsHandle = null
        val cfg = HermesServerConfig.refresh(ctx)
        if (!cfg.isConfigured) {
            _state.value = HermesServerState()
            activeUrl = ""
            return
        }
        activeUrl = cfg.serverUrl
        _state.update { it.copy(authError = false, gone = false, error = null) }
        wsHandle = client.connectWs(object : HermesServerClient.WsListener {
            override fun onConnected() {
                _state.update { it.copy(connected = true, authError = false, error = null) }
            }

            override fun onDisconnected() {
                _state.update { it.copy(connected = false) }
            }

            override fun onAuthError() {
                _state.update { it.copy(connected = false, authError = true) }
            }

            override fun onGone() {
                _state.update { it.copy(connected = false, gone = true) }
            }

            override fun onMessage(frame: JSONObject) {
                var snapshotForPrefs: HermesStateSnapshot? = null
                _state.update { prev ->
                    val next = HermesServerReducer.applyWsFrame(prev, frame)
                    if (frame.optString("kind") == "hello") {
                        frame.optJSONObject("state")?.let { snapshotForPrefs = HermesStateSnapshot.fromJson(it) }
                    }
                    next
                }
                snapshotForPrefs?.let { snap ->
                    HermesServerConfig.updateRuntimeCapabilities(ctx, snap.engine, snap.features)
                    val active = _state.value.activeThread
                    if (_state.value.events[active] == null) {
                        loadThreadEvents(active)
                    }
                }
                if (frame.optString("kind") == "feed_posts") {
                    refreshFeed()
                }
            }
        })
        refreshState()
    }

    fun disconnect() {
        wsHandle?.close()
        wsHandle = null
        activeUrl = ""
        _state.value = HermesServerState()
    }

    fun refreshState() {
        val ctx = appContext ?: return
        if (!HermesServerConfig.current(ctx).isConfigured) return
        scope.launch {
            runCatching { client.state() }
                .onSuccess { snap ->
                    HermesServerConfig.updateRuntimeCapabilities(ctx, snap.engine, snap.features)
                    _state.update { HermesServerReducer.applyHello(it, snap) }
                    val active = _state.value.activeThread
                    if (_state.value.events[active] == null) {
                        loadThreadEvents(active)
                    }
                }
                .onFailure { err ->
                    val isAuth = err is HermesAuthException
                    _state.update {
                        it.copy(
                            authError = isAuth || it.authError,
                            error = if (isAuth) null else err.message,
                        )
                    }
                }
        }
    }

    fun selectThread(threadId: String) {
        val target = threadId.ifBlank { HermesStatus.MAIN_THREAD }
        _state.update { it.copy(activeThread = target) }
        if (_state.value.events[target] == null) {
            loadThreadEvents(target)
        }
    }

    fun loadThreadEvents(threadId: String, before: String? = null) {
        val prepend = !before.isNullOrBlank()
        _state.update { it.copy(loadingThread = threadId, error = null) }
        scope.launch {
            runCatching { client.events(threadId, limit = 200, before = before) }
                .onSuccess { (_, events, hasMore) ->
                    _state.update {
                        HermesServerReducer.applyEventsLoaded(
                            state = it,
                            threadId = threadId,
                            incoming = events,
                            hasMore = hasMore,
                            prepend = prepend,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            loadingThread = if (it.loadingThread == threadId) null else it.loadingThread,
                            error = err.message,
                        )
                    }
                }
        }
    }

    fun createThread(title: String = "", onCreated: (HermesThreadMeta) -> Unit = {}) {
        scope.launch {
            runCatching { client.createThread(title) }
                .onSuccess { meta ->
                    _state.update { st ->
                        val nextThreads = if (st.threads.any { it.id == meta.id }) st.threads else st.threads + meta
                        st.copy(threads = nextThreads, activeThread = meta.id, error = null)
                    }
                    loadThreadEvents(meta.id)
                    onCreated(meta)
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    fun renameThread(threadId: String, title: String) {
        scope.launch {
            runCatching { client.renameThread(threadId, title) }
                .onSuccess { meta ->
                    _state.update { st ->
                        st.copy(threads = st.threads.map { if (it.id == meta.id) meta else it })
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    fun deleteThread(threadId: String) {
        scope.launch {
            runCatching { client.deleteThread(threadId) }
                .onSuccess {
                    _state.update { st ->
                        st.copy(
                            events = st.events - threadId,
                            streams = st.streams - threadId,
                            threads = st.threads.filterNot { it.id == threadId },
                            pendingApprovals = st.pendingApprovals.filterNot { it.thread == threadId },
                            activeThread = if (st.activeThread == threadId) HermesStatus.MAIN_THREAD else st.activeThread,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    fun clearThread(threadId: String) {
        scope.launch {
            runCatching { client.clearThread(threadId) }
                .onSuccess {
                    _state.update { st ->
                        st.copy(
                            events = st.events + (threadId to emptyList()),
                            streams = st.streams - threadId,
                            pendingApprovals = st.pendingApprovals.filterNot { it.thread == threadId },
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    fun sendMessage(threadId: String, text: String, language: String = "") {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _state.update { it.copy(error = null) }
        scope.launch {
            runCatching { client.send(threadId, trimmed, language) }
                .onSuccess { (ev, meta) ->
                    _state.update { st ->
                        var next = st
                        if (ev != null) {
                            val currentList = next.events[threadId].orEmpty()
                            if (currentList.none { it.id == ev.id }) {
                                next = next.copy(events = next.events + (threadId to (currentList + ev)))
                            }
                        }
                        if (meta != null) {
                            next = next.copy(
                                threads = next.threads.map { if (it.id == meta.id) meta else it },
                            )
                        }
                        next
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    fun stopThread(threadId: String) {
        scope.launch {
            runCatching { client.stopThread(threadId) }
                .onFailure { err -> _state.update { it.copy(error = err.message) } }
        }
    }

    fun refreshActivity(limit: Int = 100) {
        val ctx = appContext ?: return
        if (!HermesServerConfig.current(ctx).isConfigured) return
        scope.launch {
            runCatching { client.activity(limit = limit) }
                .onSuccess { snap ->
                    _state.update { st ->
                        st.copy(
                            activityTools = snap.toolCalls,
                            activityTurns = snap.turns,
                            pendingApprovals = if (snap.pending.isNotEmpty()) snap.pending else st.pendingApprovals,
                        )
                    }
                }
        }
    }

    fun refreshProfileData() {
        val ctx = appContext ?: return
        if (!HermesServerConfig.current(ctx).isConfigured) return
        _state.update { it.copy(loadingProfileData = true) }
        scope.launch {
            val activityResult = runCatching { client.activity(limit = 100) }.getOrNull()
            val remindersResult = runCatching { client.reminders() }.getOrNull()
            val memoriesResult = runCatching { client.memories() }.getOrNull()
            _state.update { st ->
                st.copy(
                    activityTools = activityResult?.toolCalls ?: st.activityTools,
                    activityTurns = activityResult?.turns ?: st.activityTurns,
                    pendingApprovals = if (!activityResult?.pending.isNullOrEmpty()) activityResult!!.pending else st.pendingApprovals,
                    reminders = remindersResult ?: st.reminders,
                    memories = memoriesResult ?: st.memories,
                    loadingProfileData = false,
                )
            }
        }
    }

    fun refreshFeed() {
        val ctx = appContext ?: return
        if (!HermesServerConfig.current(ctx).isConfigured) return
        scope.launch {
            runCatching { client.feedPosts() }
                .onSuccess { snap ->
                    _state.update { st ->
                        st.copy(
                            feedPosts = snap.posts,
                            feedInstructions = snap.instructions,
                            feedDaily = snap.daily,
                            feedTime = snap.time,
                        )
                    }
                }
        }
    }

    fun triggerWriteFeedNow() {
        val ctx = appContext ?: return
        if (!HermesServerConfig.current(ctx).isConfigured) return
        _state.update { it.copy(refreshingFeed = true, error = null) }
        scope.launch {
            runCatching { client.refreshFeedPosts() }
                .onSuccess { snap ->
                    _state.update { st ->
                        st.copy(
                            feedPosts = snap.posts,
                            feedInstructions = snap.instructions,
                            feedDaily = snap.daily,
                            feedTime = snap.time,
                            refreshingFeed = false,
                            error = snap.error.ifBlank { null },
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(refreshingFeed = false, error = err.message) }
                }
        }
    }

    fun saveFeedInstructions(instructions: String, daily: Boolean, time: String) {
        val ctx = appContext ?: return
        if (!HermesServerConfig.current(ctx).isConfigured) return
        scope.launch {
            runCatching { client.updateFeedInstructions(instructions = instructions, daily = daily, time = time) }
                .onSuccess { snap ->
                    _state.update { st ->
                        st.copy(
                            feedPosts = snap.posts,
                            feedInstructions = snap.instructions,
                            feedDaily = snap.daily,
                            feedTime = snap.time,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    fun toggleFeedLike(postId: String) {
        scope.launch {
            runCatching { client.toggleFeedLike(postId) }
                .onSuccess { updated ->
                    if (updated != null) {
                        _state.update { st ->
                            st.copy(feedPosts = st.feedPosts.map { if (it.id == updated.id) updated else it })
                        }
                    }
                }
        }
    }

    fun deleteFeedPost(postId: String) {
        scope.launch {
            runCatching { client.deleteFeedPost(postId) }
                .onSuccess { ok ->
                    if (ok) {
                        _state.update { st ->
                            st.copy(feedPosts = st.feedPosts.filterNot { it.id == postId })
                        }
                    }
                }
        }
    }

    fun decideApproval(
        approvalId: String,
        approved: Boolean,
        scopeChoice: String = "once",
        reason: String = "",
    ) {
        scope.launch {
            runCatching { client.decideApproval(approvalId, approved, scopeChoice, reason) }
                .onSuccess {
                    _state.update { st ->
                        val nextStatus = if (approved) "approved" else "denied"
                        val nextEvents = st.events.mapValues { (_, list) ->
                            list.map { ev ->
                                if (ev is HermesTimelineEvent.Approval && ev.id == approvalId) {
                                    ev.copy(status = nextStatus, scope = scopeChoice)
                                } else {
                                    ev
                                }
                            }
                        }
                        st.copy(
                            events = nextEvents,
                            pendingApprovals = st.pendingApprovals.filterNot { it.id == approvalId },
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    suspend fun testConnection(serverUrl: String, token: String): Result<HermesStateSnapshot> {
        val normalized = HermesServerConfig.normalizeUrl(serverUrl)
        if (normalized.isBlank()) return Result.failure(IllegalArgumentException("Server URL is empty"))
        val probe = HermesServerClient(
            baseUrlProvider = { normalized },
            tokenProvider = { token.trim() },
        )
        return runCatching {
            probe.health()
            probe.state()
        }
    }
}
