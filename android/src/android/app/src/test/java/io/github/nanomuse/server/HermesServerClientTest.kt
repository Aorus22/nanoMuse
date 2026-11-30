package io.github.nanomuse.server

import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HermesServerClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun `normalizeUrl and wsUrl handle http https and bare host`() {
        assertEquals("https://muse-hermes.nadif.dev", HermesServerConfig.normalizeUrl("muse-hermes.nadif.dev/"))
        assertEquals("wss://muse-hermes.nadif.dev/ws", HermesServerConfig.wsUrl("muse-hermes.nadif.dev/"))
        assertEquals("ws://127.0.0.1:8788/ws", HermesServerConfig.wsUrl("http://127.0.0.1:8788/"))
    }

    @Test
    fun `rest requests send bearer header and never query param`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":true,"version":"0.20.0","auth":true}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":true}"""),
        )

        val base = server.url("/").toString().trimEnd('/')
        val cred = "test-cred-123"
        val client = HermesServerClient(
            baseUrlProvider = { base },
            tokenProvider = { cred },
        )

        val health = client.health()
        assertTrue(health.ok)
        assertEquals("0.20.0", health.version)

        val req1 = server.takeRequest()
        assertEquals("/api/health", req1.path)
        assertEquals("Bearer $cred", req1.getHeader("Authorization"))
        assertFalse(req1.path.orEmpty().contains("token="))

        assertTrue(client.decideApproval("ap_42", approved = true, scope = "once"))
        val req2 = server.takeRequest()
        assertEquals("/api/approvals/ap_42", req2.path)
        val body = JSONObject(req2.body.readUtf8())
        assertTrue(body.getBoolean("approved"))
        assertEquals("once", body.getString("scope"))
    }

    @Test
    fun `websocket sends auth in first frame and receives hello`() {
        val authReceived = CountDownLatch(1)
        val helloReceived = CountDownLatch(1)
        var capturedAuthFrame: JSONObject? = null

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = JSONObject(text)
                    if (obj.optString("kind") == "auth") {
                        capturedAuthFrame = obj
                        authReceived.countDown()
                        webSocket.send(
                            JSONObject()
                                .put("kind", "hello")
                                .put("state", JSONObject().put("engine", "hermes").put("version", "0.20.0"))
                                .toString(),
                        )
                        webSocket.close(1000, "done")
                    }
                }
            }),
        )

        val base = server.url("/").toString().trimEnd('/')
        val cred = "ws-cred-456"
        val client = HermesServerClient(
            baseUrlProvider = { base },
            tokenProvider = { cred },
        )

        val handle = client.connectWs(object : HermesServerClient.WsListener {
            override fun onConnected() {}
            override fun onDisconnected() {}
            override fun onAuthError() {}
            override fun onGone() {}
            override fun onMessage(frame: JSONObject) {
                if (frame.optString("kind") == "hello") {
                    helloReceived.countDown()
                }
            }
        })

        try {
            assertTrue(authReceived.await(5, TimeUnit.SECONDS))
            assertTrue(helloReceived.await(5, TimeUnit.SECONDS))
            val req = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("/ws", req?.path)
            assertFalse(req?.path.orEmpty().contains("token="))
            assertEquals("auth", capturedAuthFrame?.optString("kind"))
            assertEquals(cred, capturedAuthFrame?.optString("token"))
        } finally {
            handle.close()
        }
    }
}
