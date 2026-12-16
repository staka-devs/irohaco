package dev.irohaco.infrastructure.remote

import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.RemoteFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ACP against an agent in the test that answers line by line, as a bridge in Termux would pass its stdio on. */
@RunWith(RobolectricTestRunner::class)
class AcpAgentTest {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val address = "tcp://127.0.0.1:${server.localPort}/home/agent"
    private val received = mutableListOf<JSONObject>()

    /** Answers each request with what [reply] gives for it; a reply of several lines sends each, and reads one line after each `?`. */
    private fun agent(reply: (JSONObject) -> List<String>) = thread {
        server.accept().use { socket ->
            val reader = socket.getInputStream().bufferedReader()
            val writer = socket.getOutputStream().bufferedWriter()
            while (true) {
                val line = reader.readLine() ?: break
                val request = JSONObject(line).also { synchronized(received) { received += it } }
                reply(request).forEach { out ->
                    if (out == "?") synchronized(received) { received += JSONObject(reader.readLine()) } else writer.write(out + "\n")
                    writer.flush()
                }
            }
        }
    }

    @After
    fun tearDown() = server.close()

    private fun result(id: Any, result: String) = """{"jsonrpc":"2.0","id":$id,"result":$result}"""

    private fun update(text: String, kind: String = "agent_message_chunk") =
        """{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":{"sessionUpdate":"$kind","content":{"type":"text","text":"$text"}}}}"""

    @Test
    fun `a question is one session, the answer streams, and a permission the agent asks is refused`() = runTest {
        agent { request ->
            val id = request.getInt("id")
            when (request.getString("method")) {
                "initialize" -> listOf(result(id, """{"protocolVersion":1,"agentCapabilities":{"promptCapabilities":{"image":true}}}"""))
                "session/new" -> listOf(result(id, """{"sessionId":"s1"}"""))
                else -> listOf(
                    update("thinking", "agent_thought_chunk"),
                    """{"jsonrpc":"2.0","id":"p1","method":"session/request_permission","params":{"sessionId":"s1","options":[{"optionId":"ok","kind":"allow_once"}]}}""",
                    "?",
                    update("Hel"),
                    update("lo"),
                    result(id, """{"stopReason":"end_turn"}"""),
                )
            }
        }
        val seen = mutableListOf<String>()
        val answer = AcpAnswerSession(address, streaming = true, { EgressDecision.Allowed }, 5_000)
            .answer("Be brief.", listOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)), "What?") { seen += it }

        assertEquals("Hello", answer)
        assertEquals(listOf("Hel", "Hello"), seen)
        val methods = received.map { it.optString("method") }
        assertEquals(listOf("initialize", "session/new", "session/prompt", ""), methods)
        assertEquals("/home/agent", received[1].getJSONObject("params").getString("cwd"))
        val prompt = received[2].getJSONObject("params").getJSONArray("prompt")
        assertEquals("Be brief.\n\nWhat?", prompt.getJSONObject(0).getString("text"))
        assertEquals("image/jpeg", prompt.getJSONObject(1).getString("mimeType"))
        assertEquals("cancelled", received[3].getJSONObject("result").getJSONObject("outcome").getString("outcome"))
        assertEquals(false, received[0].getJSONObject("params").getJSONObject("clientCapabilities").getBoolean("terminal"))
    }

    @Test
    fun `an agent that is not signed in is unauthorized`() = runTest {
        agent { request ->
            val id = request.getInt("id")
            if (request.getString("method") == "initialize") listOf(result(id, "{}"))
            else listOf("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32000,"message":"Authentication required"}}""")
        }
        val e = assertFailsWith<RemoteCallException> { AcpAnswerSession(address, false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q") }
        assertEquals(RemoteFailure.Unauthorized, e.failure)
    }

    @Test
    fun `no grant connects to nothing`() = runTest {
        server.close()
        val denied = EgressDecision.Denied(setOf(EgressPayload.QUERY_TEXT), emptySet())
        assertFailsWith<EgressDeniedException> { AcpAnswerSession(address, false, { denied }, 5_000).answer("i", emptyList(), "q") }
    }

    @Test
    fun `nobody on the port is unreachable`() = runTest {
        server.close()
        val e = assertFailsWith<RemoteCallException> { AcpAnswerSession(address, false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q") }
        assertEquals(RemoteFailure.Unreachable, e.failure)
    }

    @Test
    fun `stopping the answer closes the connection, so the bridge ends the agent`() = runBlocking {
        val prompted = CountDownLatch(1)
        val bridge = agent { request ->
            val id = request.getInt("id")
            when (request.getString("method")) {
                "initialize" -> listOf(result(id, "{}"))
                "session/new" -> listOf(result(id, """{"sessionId":"s1"}"""))
                else -> emptyList<String>().also { prompted.countDown() }
            }
        }
        val asking = launch(Dispatchers.Default) { AcpAnswerSession(address, true, { EgressDecision.Allowed }, 60_000).answer("i", emptyList(), "q") }
        assertTrue(prompted.await(5, TimeUnit.SECONDS))
        asking.cancelAndJoin()
        bridge.join(5_000)
        assertFalse(bridge.isAlive)
    }

    @Test
    fun `a stored address that climbs out of its folder or leaves the device is not reached`() = runTest {
        server.soTimeout = 300
        listOf("tcp://127.0.0.1:${server.localPort}/home/../etc", "tcp://10.0.0.2:${server.localPort}/home").forEach { stored ->
            val e = assertFailsWith<RemoteCallException> { AcpAnswerSession(stored, false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q") }
            assertTrue(e.failure is RemoteFailure.Failed)
        }
        assertFailsWith<SocketTimeoutException> { server.accept() }
    }

    @Test
    fun `the agent is listed by the name it gives`() = runTest {
        agent { request -> listOf(result(request.getInt("id"), """{"agentInfo":{"name":"gemini-cli","title":"Gemini CLI"},"agentCapabilities":{}}""")) }
        val listed = AcpAnswerSession.list(address, 5_000).single()
        assertEquals("gemini-cli", listed.id)
        assertEquals("Gemini CLI", listed.name)
        assertTrue(listed.readsImages == null)
    }
}
