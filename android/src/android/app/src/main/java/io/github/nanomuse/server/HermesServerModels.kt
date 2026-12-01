package io.github.nanomuse.server

import org.json.JSONArray
import org.json.JSONObject

enum class HermesEngine(val wire: String) {
    NATIVE("native"),
    HERMES("hermes");

    companion object {
        fun from(raw: String?): HermesEngine =
            if (raw.equals("hermes", ignoreCase = true)) HERMES else NATIVE
    }
}

data class HermesFeatures(
    val cloud: Boolean = true,
    val sync: Boolean = true,
    val devices: Boolean = true,
    val contacts: Boolean = true,
    val calendar: Boolean = true,
    val avatarStudio: Boolean = true,
    val ideas: Boolean = true,
    val liveVnc: Boolean = false,
) {
    fun isEnabled(key: String, default: Boolean = true): Boolean = when (key) {
        "cloud" -> cloud
        "sync" -> sync
        "devices" -> devices
        "contacts" -> contacts
        "calendar" -> calendar
        "avatar_studio" -> avatarStudio
        "ideas" -> ideas
        "live_vnc" -> liveVnc
        else -> default
    }

    companion object {
        fun fromJson(obj: JSONObject?): HermesFeatures {
            if (obj == null) return HermesFeatures()
            return HermesFeatures(
                cloud = obj.optBoolean("cloud", true),
                sync = obj.optBoolean("sync", true),
                devices = obj.optBoolean("devices", true),
                contacts = obj.optBoolean("contacts", true),
                calendar = obj.optBoolean("calendar", true),
                avatarStudio = obj.optBoolean("avatar_studio", true),
                ideas = obj.optBoolean("ideas", true),
                liveVnc = obj.optBoolean("live_vnc", false),
            )
        }
    }
}

data class HermesProfile(
    val name: String = "nanoMuse",
    val role: String = "",
) {
    companion object {
        fun fromJson(obj: JSONObject?): HermesProfile? {
            if (obj == null) return null
            return HermesProfile(
                name = obj.optString("name", "nanoMuse").ifBlank { "nanoMuse" },
                role = obj.optString("role", ""),
            )
        }
    }
}

data class HermesStatus(
    val state: String = "idle",
    val detail: String = "",
    val thread: String = MAIN_THREAD,
) {
    val isWorking: Boolean get() = state == "working"
    val isWaiting: Boolean get() = state == "waiting"

    companion object {
        const val MAIN_THREAD = "main"

        fun fromJson(obj: JSONObject?): HermesStatus {
            if (obj == null) return HermesStatus()
            return HermesStatus(
                state = obj.optString("state", "idle"),
                detail = obj.optString("detail", ""),
                thread = obj.optString("thread", MAIN_THREAD).ifBlank { MAIN_THREAD },
            )
        }
    }
}

data class HermesThreadMeta(
    val id: String,
    val title: String,
    val createdAt: String = "",
    val updatedAt: String = "",
) {
    val isMain: Boolean get() = id == HermesStatus.MAIN_THREAD

    companion object {
        fun fromJson(obj: JSONObject): HermesThreadMeta = HermesThreadMeta(
            id = obj.optString("id"),
            title = obj.optString("title", ""),
            createdAt = obj.optString("created_at", ""),
            updatedAt = obj.optString("updated_at", ""),
        )

        fun listFromJson(arr: JSONArray?): List<HermesThreadMeta> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(fromJson(it)) }
                }
            }
        }
    }
}

data class HermesStream(
    val id: String,
    val text: String = "",
    val reasoning: String = "",
    val ended: Boolean = false,
)

enum class HermesToolStatus {
    RUNNING,
    OK,
    ERROR,
    BLOCKED;

    companion object {
        fun from(raw: String?): HermesToolStatus = when (raw?.lowercase()) {
            "ok", "success" -> OK
            "error", "failed" -> ERROR
            "blocked" -> BLOCKED
            else -> RUNNING
        }
    }
}

sealed interface HermesTimelineEvent {
    val id: String
    val ts: String
    val thread: String
    val source: String

    data class User(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "user",
        val text: String,
    ) : HermesTimelineEvent

    data class Assistant(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val text: String,
        val reasoning: String = "",
        val quiet: Boolean = false,
        val modelUsed: String = "",
    ) : HermesTimelineEvent

    data class Tool(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val tool: String,
        val title: String = "",
        val summary: String = "",
        val argsJson: String = "",
        val status: HermesToolStatus = HermesToolStatus.RUNNING,
        val output: String = "",
        val error: String = "",
    ) : HermesTimelineEvent

    data class Approval(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val tool: String,
        val summary: String = "",
        val risk: String = "moderate",
        val reasons: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
        val purpose: String = "",
        val target: String = "",
        val grantOptions: List<String> = listOf("once", "conversation", "session", "always"),
        val argsJson: String = "",
        val status: String = "pending",
        val scope: String = "",
    ) : HermesTimelineEvent {
        val isPending: Boolean get() = status == "pending"
    }

    data class Question(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val text: String,
        val status: String = "pending",
        val answer: String = "",
    ) : HermesTimelineEvent

    data class Notice(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val level: String = "info",
        val text: String,
        val code: String = "",
        val detail: String = "",
    ) : HermesTimelineEvent

    data class Hold(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val tool: String,
        val status: String,
        val reason: String = "",
    ) : HermesTimelineEvent

    data class Artifact(
        override val id: String,
        override val ts: String,
        override val thread: String,
        override val source: String = "",
        val path: String,
        val name: String,
        val action: String = "",
    ) : HermesTimelineEvent

    companion object {
        fun fromJson(obj: JSONObject): HermesTimelineEvent? {
            val id = obj.optString("id")
            if (id.isBlank()) return null
            val rawTs = obj.opt("ts")
            val ts = when (rawTs) {
                is Number -> java.time.Instant.ofEpochMilli((rawTs.toDouble() * 1000.0).toLong()).toString()
                is String -> rawTs
                else -> ""
            }
            val thread = obj.optString("thread", HermesStatus.MAIN_THREAD).ifBlank { HermesStatus.MAIN_THREAD }
            val source = obj.optString("source", "")
            return when (obj.optString("type")) {
                "user" -> User(
                    id = id,
                    ts = ts,
                    thread = thread,
                    source = source,
                    text = obj.optString("text", ""),
                )
                "assistant" -> Assistant(
                    id = id,
                    ts = ts,
                    thread = thread,
                    source = source,
                    text = obj.optString("text", ""),
                    reasoning = obj.optString("reasoning", ""),
                    quiet = obj.optBoolean("quiet", false),
                    modelUsed = obj.optString("model_used", ""),
                )
                "tool" -> {
                    val argsObj = obj.optJSONObject("args")
                    Tool(
                        id = id,
                        ts = ts,
                        thread = thread,
                        source = source,
                        tool = obj.optString("tool", "tool"),
                        title = obj.optString("title", ""),
                        summary = obj.optString("summary", ""),
                        argsJson = if (argsObj != null && argsObj.length() > 0) argsObj.toString(2) else "",
                        status = HermesToolStatus.from(obj.optString("status", "running")),
                        output = obj.optString("output", ""),
                        error = obj.optString("error", ""),
                    )
                }
                "approval" -> {
                    val argsObj = obj.optJSONObject("args")
                    Approval(
                        id = id,
                        ts = ts,
                        thread = thread,
                        source = source,
                        tool = obj.optString("tool", ""),
                        summary = obj.optString("summary", ""),
                        risk = obj.optString("risk", "moderate"),
                        reasons = stringList(obj.optJSONArray("reasons")),
                        warnings = stringList(obj.optJSONArray("warnings")),
                        purpose = obj.optString("purpose", ""),
                        target = obj.optString("target", ""),
                        grantOptions = stringList(obj.optJSONArray("grant_options")).ifEmpty {
                            listOf("once", "conversation", "session", "always")
                        },
                        argsJson = if (argsObj != null && argsObj.length() > 0) argsObj.toString(2) else "",
                        status = obj.optString("status", "pending"),
                        scope = obj.optString("scope", ""),
                    )
                }
                "question" -> Question(
                    id = id,
                    ts = ts,
                    thread = thread,
                    source = source,
                    text = obj.optString("text", ""),
                    status = obj.optString("status", "pending"),
                    answer = obj.optString("answer", ""),
                )
                "notice" -> Notice(
                    id = id,
                    ts = ts,
                    thread = thread,
                    source = source,
                    level = obj.optString("level", "info"),
                    text = obj.optString("text", ""),
                    code = obj.optString("code", ""),
                    detail = obj.optString("detail", ""),
                )
                "hold" -> Hold(
                    id = id,
                    ts = ts,
                    thread = thread,
                    source = source,
                    tool = obj.optString("tool", ""),
                    status = obj.optString("status", ""),
                    reason = obj.optString("reason", ""),
                )
                "artifact" -> Artifact(
                    id = id,
                    ts = ts,
                    thread = thread,
                    source = source,
                    path = obj.optString("path", ""),
                    name = obj.optString("name", ""),
                    action = obj.optString("action", ""),
                )
                else -> null
            }
        }

        fun listFromJson(arr: JSONArray?): List<HermesTimelineEvent> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(::add) }
                }
            }
        }

        private fun stringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }
    }
}

data class HermesStateSnapshot(
    val version: String = "",
    val engine: HermesEngine = HermesEngine.NATIVE,
    val features: HermesFeatures = HermesFeatures(),
    val profile: HermesProfile? = null,
    val status: HermesStatus = HermesStatus(),
    val threads: List<HermesThreadMeta> = emptyList(),
    val pendingApprovals: List<HermesTimelineEvent.Approval> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JSONObject): HermesStateSnapshot {
            val approvals = HermesTimelineEvent.listFromJson(obj.optJSONArray("pending_approvals"))
                .filterIsInstance<HermesTimelineEvent.Approval>()
            return HermesStateSnapshot(
                version = obj.optString("version", ""),
                engine = HermesEngine.from(obj.optString("engine", "native")),
                features = HermesFeatures.fromJson(obj.optJSONObject("features")),
                profile = HermesProfile.fromJson(obj.optJSONObject("profile")),
                status = HermesStatus.fromJson(obj.optJSONObject("status")),
                threads = HermesThreadMeta.listFromJson(obj.optJSONArray("threads")),
                pendingApprovals = approvals,
            )
        }
    }
}

data class HermesHealth(
    val ok: Boolean,
    val version: String,
    val auth: Boolean,
)

data class HermesActivityToolCall(
    val id: String,
    val callId: String = "",
    val ts: String = "",
    val threadId: String = HermesStatus.MAIN_THREAD,
    val sessionTitle: String = "",
    val tool: String = "tool",
    val title: String = "",
    val summary: String = "",
    val argsJson: String = "",
    val output: String = "",
    val status: HermesToolStatus = HermesToolStatus.OK,
) {
    val dedupKey: String get() = callId.ifBlank { id }

    companion object {
        fun fromJson(obj: JSONObject): HermesActivityToolCall? {
            val id = obj.optString("id").ifBlank { obj.optString("call_id") }
            if (id.isBlank()) return null
            val tool = obj.optString("tool", "tool").ifBlank { "tool" }
            val title = obj.optString("title", "").ifBlank { tool }
            val argsObj = obj.optJSONObject("args")
            val argsStr = if (argsObj != null && argsObj.length() > 0) argsObj.toString(2) else ""
            return HermesActivityToolCall(
                id = id,
                callId = obj.optString("call_id", ""),
                ts = obj.optString("ts", ""),
                threadId = obj.optString("thread_id", HermesStatus.MAIN_THREAD).ifBlank { HermesStatus.MAIN_THREAD },
                sessionTitle = obj.optString("session_title", ""),
                tool = tool,
                title = title,
                summary = obj.optString("summary", ""),
                argsJson = argsStr,
                output = obj.optString("output", ""),
                status = HermesToolStatus.from(obj.optString("status", "ok")),
            )
        }

        fun listFromJson(arr: JSONArray?): List<HermesActivityToolCall> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(::add) }
                }
            }
        }

        fun fromToolEvent(ev: HermesTimelineEvent.Tool, sessionTitle: String = ""): HermesActivityToolCall {
            val title = ev.title.ifBlank { ev.summary.ifBlank { ev.tool } }
            val summary = ev.output.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                ?: ev.error.ifBlank { ev.summary }
            return HermesActivityToolCall(
                id = ev.id,
                callId = "",
                ts = ev.ts,
                threadId = ev.thread,
                sessionTitle = sessionTitle,
                tool = ev.tool,
                title = title,
                summary = summary,
                argsJson = ev.argsJson,
                output = ev.output.ifBlank { ev.error },
                status = ev.status,
            )
        }
    }
}

data class HermesActivityTurn(
    val id: String,
    val ts: String = "",
    val threadId: String = HermesStatus.MAIN_THREAD,
    val sessionTitle: String = "",
    val title: String = "",
    val subtitle: String = "",
    val reply: String = "",
    val status: String = "completed",
    val category: String = "general",
    val steps: List<HermesActivityToolCall> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JSONObject): HermesActivityTurn? {
            val id = obj.optString("id")
            if (id.isBlank()) return null
            return HermesActivityTurn(
                id = id,
                ts = obj.optString("ts", ""),
                threadId = obj.optString("thread_id", HermesStatus.MAIN_THREAD).ifBlank { HermesStatus.MAIN_THREAD },
                sessionTitle = obj.optString("session_title", ""),
                title = obj.optString("title", ""),
                subtitle = obj.optString("subtitle", ""),
                reply = obj.optString("reply", ""),
                status = obj.optString("status", "completed"),
                category = obj.optString("category", "general"),
                steps = HermesActivityToolCall.listFromJson(obj.optJSONArray("steps")),
            )
        }

        fun listFromJson(arr: JSONArray?): List<HermesActivityTurn> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(::add) }
                }
            }
        }
    }
}

data class HermesActivitySnapshot(
    val toolCalls: List<HermesActivityToolCall> = emptyList(),
    val turns: List<HermesActivityTurn> = emptyList(),
    val pending: List<HermesTimelineEvent.Approval> = emptyList(),
    val ts: String = "",
) {
    companion object {
        fun fromJson(obj: JSONObject): HermesActivitySnapshot {
            val tools = HermesActivityToolCall.listFromJson(obj.optJSONArray("tool_calls"))
            val turns = HermesActivityTurn.listFromJson(obj.optJSONArray("turns"))
            val pending = HermesTimelineEvent.listFromJson(obj.optJSONArray("pending"))
                .filterIsInstance<HermesTimelineEvent.Approval>()
            return HermesActivitySnapshot(
                toolCalls = tools,
                turns = turns,
                pending = pending,
                ts = obj.optString("ts", ""),
            )
        }
    }
}

data class HermesReminderItem(
    val id: String,
    val name: String = "",
    val text: String = "",
    val kind: String = "routine",
    val at: String = "",
    val repeat: String = "",
    val status: String = "active",
    val lastRun: String = "",
) {
    val isActive: Boolean get() = status.equals("active", ignoreCase = true)

    companion object {
        fun fromJson(obj: JSONObject): HermesReminderItem? {
            val id = obj.optString("id").ifBlank { obj.optString("name") }
            if (id.isBlank()) return null
            return HermesReminderItem(
                id = id,
                name = obj.optString("name", id),
                text = obj.optString("text", ""),
                kind = obj.optString("kind", "routine"),
                at = obj.optString("at", ""),
                repeat = obj.optString("repeat", ""),
                status = obj.optString("status", "active"),
                lastRun = obj.optString("last_run", ""),
            )
        }

        fun listFromJson(arr: JSONArray?): List<HermesReminderItem> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(::add) }
                }
            }
        }
    }
}

data class HermesMemoryItem(
    val id: String,
    val content: String,
    val category: String = "memory",
    val source: String = "",
    val updatedAt: String = "",
) {
    companion object {
        fun fromJson(obj: JSONObject): HermesMemoryItem? {
            val id = obj.optString("id")
            val content = obj.optString("content", "").trim()
            if (id.isBlank() || content.isBlank()) return null
            return HermesMemoryItem(
                id = id,
                content = content,
                category = obj.optString("category", "memory"),
                source = obj.optString("source", ""),
                updatedAt = obj.optString("updated_at", ""),
            )
        }

        fun listFromJson(arr: JSONArray?): List<HermesMemoryItem> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(::add) }
                }
            }
        }
    }
}

data class HermesFeedPost(
    val id: String,
    val title: String,
    val body: String,
    val category: String = "summary",
    val icon: String = "sparkles",
    val tags: List<String> = emptyList(),
    val sourceThread: String = "",
    val sourcePrompt: String = "",
    val sourceChannel: String = "hermes",
    val liked: Boolean = false,
    val createdAt: String = "",
) {
    companion object {
        fun fromJson(obj: JSONObject): HermesFeedPost? {
            val id = obj.optString("id")
            val title = obj.optString("title", "").trim()
            val body = obj.optString("body", "").trim()
            if (id.isBlank() || (title.isBlank() && body.isBlank())) return null
            val tagsArr = obj.optJSONArray("tags")
            val tags = buildList {
                if (tagsArr != null) {
                    for (i in 0 until tagsArr.length()) {
                        val t = tagsArr.optString(i).trim()
                        if (t.isNotEmpty()) add(t)
                    }
                }
            }
            return HermesFeedPost(
                id = id,
                title = title.ifBlank { "Feed" },
                body = body,
                category = obj.optString("category", "summary"),
                icon = obj.optString("icon", "sparkles"),
                tags = tags,
                sourceThread = obj.optString("source_thread", ""),
                sourcePrompt = obj.optString("source_prompt", ""),
                sourceChannel = obj.optString("source_channel", "hermes"),
                liked = obj.optBoolean("liked", false),
                createdAt = obj.optString("created_at", obj.optString("ts", "")),
            )
        }

        fun listFromJson(arr: JSONArray?): List<HermesFeedPost> {
            if (arr == null) return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(::add) }
                }
            }
        }
    }
}

data class HermesFeedPostsSnapshot(
    val posts: List<HermesFeedPost> = emptyList(),
    val instructions: String = "",
    val daily: Boolean = true,
    val time: String = "08:00",
    val generatedAt: String = "",
    val error: String = "",
) {
    companion object {
        fun fromJson(obj: JSONObject): HermesFeedPostsSnapshot = HermesFeedPostsSnapshot(
            posts = HermesFeedPost.listFromJson(obj.optJSONArray("posts")),
            instructions = obj.optString("instructions", ""),
            daily = obj.optBoolean("daily", true),
            time = obj.optString("time", "08:00").ifBlank { "08:00" },
            generatedAt = obj.optString("generated_at", ""),
            error = obj.optString("error", ""),
        )
    }
}

