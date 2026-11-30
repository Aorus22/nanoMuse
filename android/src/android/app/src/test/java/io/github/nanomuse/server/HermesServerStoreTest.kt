package io.github.nanomuse.server

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesServerStoreTest {

    @Test
    fun `hello parses hermes engine and feature flags`() {
        val frame = JSONObject()
            .put("kind", "hello")
            .put(
                "state",
                JSONObject()
                    .put("version", "0.20.0")
                    .put("engine", "hermes")
                    .put(
                        "features",
                        JSONObject()
                            .put("cloud", true)
                            .put("devices", true)
                            .put("ideas", false)
                            .put("avatar_studio", false)
                            .put("live_vnc", true),
                    )
                    .put(
                        "threads",
                        JSONArray().put(
                            JSONObject().put("id", "main").put("title", "Main"),
                        ),
                    )
                    .put("pending_approvals", JSONArray()),
            )

        val next = HermesServerReducer.applyWsFrame(HermesServerState(), frame)
        assertTrue(next.loaded)
        assertEquals(HermesEngine.HERMES, next.engine)
        assertFalse(next.features.ideas)
        assertFalse(next.features.avatarStudio)
        assertTrue(next.features.liveVnc)
        assertEquals(1, next.threads.size)
        assertEquals("main", next.activeThread)
    }

    @Test
    fun `stream_start delta reasoning_delta stream_end and matching assistant event deduplicate cleanly`() {
        var state = HermesServerReducer.applyEventsLoaded(
            HermesServerState(),
            "main",
            emptyList(),
            hasMore = false,
        )

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "stream_start")
                .put("thread", "main")
                .put("id", "a_1"),
        )
        assertEquals("a_1", state.activeStream?.id)

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "reasoning_delta")
                .put("thread", "main")
                .put("id", "a_1")
                .put("text", "Checking "),
        )
        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "delta")
                .put("thread", "main")
                .put("id", "a_1")
                .put("text", "Hello world"),
        )
        assertEquals("Checking ", state.activeStream?.reasoning)
        assertEquals("Hello world", state.activeStream?.text)

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "stream_end")
                .put("thread", "main")
                .put("id", "a_1"),
        )
        assertTrue(state.activeStream?.ended == true)

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "event")
                .put(
                    "event",
                    JSONObject()
                        .put("id", "a_1")
                        .put("type", "assistant")
                        .put("thread", "main")
                        .put("ts", "2026-11-30T12:00:00Z")
                        .put("text", "Hello world")
                        .put("reasoning", "Checking "),
                ),
        )
        assertNull(state.activeStream)
        assertEquals(1, state.activeEvents.size)
        val msg = state.activeEvents.first() as HermesTimelineEvent.Assistant
        assertEquals("Hello world", msg.text)
        assertEquals("Checking ", msg.reasoning)
    }

    @Test
    fun `tool event maps running and ok update status`() {
        var state = HermesServerReducer.applyEventsLoaded(
            HermesServerState(),
            "main",
            emptyList(),
            hasMore = false,
        )

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "event")
                .put(
                    "event",
                    JSONObject()
                        .put("id", "t_1")
                        .put("type", "tool")
                        .put("thread", "main")
                        .put("ts", "2026-11-30T12:00:01Z")
                        .put("tool", "terminal")
                        .put("summary", "Running ls")
                        .put("status", "running"),
                ),
        )
        assertEquals(HermesToolStatus.RUNNING, (state.activeEvents.first() as HermesTimelineEvent.Tool).status)

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "update")
                .put(
                    "event",
                    JSONObject()
                        .put("id", "t_1")
                        .put("type", "tool")
                        .put("thread", "main")
                        .put("ts", "2026-11-30T12:00:02Z")
                        .put("tool", "terminal")
                        .put("summary", "Listed files")
                        .put("status", "ok")
                        .put("output", "README.md"),
                ),
        )
        assertEquals(1, state.activeEvents.size)
        val updated = state.activeEvents.first() as HermesTimelineEvent.Tool
        assertEquals(HermesToolStatus.OK, updated.status)
        assertEquals("README.md", updated.output)
    }

    @Test
    fun `approval event is tracked in pendingApprovals and removed when decided`() {
        var state = HermesServerReducer.applyEventsLoaded(
            HermesServerState(),
            "main",
            emptyList(),
            hasMore = false,
        )
        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "event")
                .put(
                    "event",
                    JSONObject()
                        .put("id", "ap_1")
                        .put("type", "approval")
                        .put("thread", "main")
                        .put("ts", "2026-11-30T12:00:03Z")
                        .put("tool", "terminal")
                        .put("summary", "Run rm -rf")
                        .put("status", "pending"),
                ),
        )
        assertEquals(1, state.pendingApprovals.size)

        state = HermesServerReducer.applyWsFrame(
            state,
            JSONObject()
                .put("kind", "update")
                .put(
                    "event",
                    JSONObject()
                        .put("id", "ap_1")
                        .put("type", "approval")
                        .put("thread", "main")
                        .put("ts", "2026-11-30T12:00:04Z")
                        .put("tool", "terminal")
                        .put("summary", "Run rm -rf")
                        .put("status", "approved")
                        .put("scope", "once"),
                ),
        )
        assertEquals(0, state.pendingApprovals.size)
    }

    @Test
    fun `activity snapshot parses tool calls and merges with live timeline events without duplicates`() {
        val snapJson = JSONObject()
            .put("ts", "2026-11-30T12:10:00Z")
            .put(
                "tool_calls",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "hm_10_tc_0")
                            .put("call_id", "call_1")
                            .put("ts", "2026-11-30T12:05:00Z")
                            .put("thread_id", "main")
                            .put("tool", "browser_navigate")
                            .put("title", "Open browser to Google")
                            .put("summary", "Opened browser and loaded Google")
                            .put("status", "ok"),
                    )
                    .put(
                        JSONObject()
                            .put("id", "t_live")
                            .put("ts", "2026-11-30T12:06:00Z")
                            .put("thread_id", "main")
                            .put("tool", "terminal")
                            .put("title", "ls -la")
                            .put("summary", "old summary")
                            .put("status", "ok"),
                    ),
            )
        val snap = HermesActivitySnapshot.fromJson(snapJson)
        assertEquals(2, snap.toolCalls.size)

        val liveEvent = HermesTimelineEvent.Tool(
            id = "t_live",
            ts = "2026-11-30T12:06:00Z",
            thread = "main",
            tool = "terminal",
            title = "ls -la",
            summary = "fresh output",
            output = "fresh output",
            status = HermesToolStatus.OK,
        )
        val state = HermesServerState(
            threads = listOf(HermesThreadMeta(id = "main", title = "Main")),
            events = mapOf("main" to listOf(liveEvent)),
            activityTools = snap.toolCalls,
        )
        val merged = state.mergedActivityTools
        assertEquals(2, merged.size)
        assertEquals("t_live", merged[0].id)
        assertEquals("fresh output", merged[0].summary)
        assertEquals("hm_10_tc_0", merged[1].id)
        assertEquals("browser_navigate", merged[1].tool)
    }

    @Test
    fun `reminder and memory models parse hermes payloads`() {
        val remArr = JSONArray().put(
            JSONObject()
                .put("id", "cron_1")
                .put("name", "Morning Digest")
                .put("text", "Summarize inbox")
                .put("repeat", "0 9 * * *")
                .put("status", "active"),
        )
        val reminders = HermesReminderItem.listFromJson(remArr)
        assertEquals(1, reminders.size)
        assertTrue(reminders.first().isActive)
        assertEquals("0 9 * * *", reminders.first().repeat)

        val memArr = JSONArray().put(
            JSONObject()
                .put("id", "hm_mem_1")
                .put("content", "User prefers dark mode")
                .put("source", "MEMORY.md"),
        )
        val memories = HermesMemoryItem.listFromJson(memArr)
        assertEquals(1, memories.size)
        assertEquals("MEMORY.md", memories.first().source)
    }

    @Test
    fun `feed posts snapshot parses posts and settings`() {
        val obj = JSONObject()
            .put("instructions", "Fokus Linux & AI")
            .put("daily", true)
            .put("time", "08:30")
            .put(
                "posts",
                JSONArray().put(
                    JSONObject()
                        .put("id", "fp_123")
                        .put("title", "Ringkasan Hermes")
                        .put("body", "Plugin feed aktif.")
                        .put("category", "research")
                        .put("liked", true)
                        .put("created_at", "2026-11-30T14:00:00Z"),
                ),
            )
        val snap = HermesFeedPostsSnapshot.fromJson(obj)
        assertEquals("Fokus Linux & AI", snap.instructions)
        assertEquals("08:30", snap.time)
        assertTrue(snap.daily)
        assertEquals(1, snap.posts.size)
        assertTrue(snap.posts.first().liked)
        assertEquals("research", snap.posts.first().category)
    }
}
