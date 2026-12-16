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
import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.ToolResult
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.Socket
import java.net.URL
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
        val answer = AcpAnswerSession(address, "m", streaming = true, { EgressDecision.Allowed }, 5_000)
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
        val e = assertFailsWith<RemoteCallException> { AcpAnswerSession(address, "m", false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q") }
        assertEquals(RemoteFailure.Unauthorized, e.failure)
    }

    @Test
    fun `no grant connects to nothing`() = runTest {
        server.close()
        val denied = EgressDecision.Denied(setOf(EgressPayload.QUERY_TEXT), emptySet())
        assertFailsWith<EgressDeniedException> { AcpAnswerSession(address, "m", false, { denied }, 5_000).answer("i", emptyList(), "q") }
    }

    @Test
    fun `nobody on the port is unreachable`() = runTest {
        server.close()
        val e = assertFailsWith<RemoteCallException> { AcpAnswerSession(address, "m", false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q") }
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
        val asking = launch(Dispatchers.Default) { AcpAnswerSession(address, "m", true, { EgressDecision.Allowed }, 60_000).answer("i", emptyList(), "q") }
        assertTrue(prompted.await(5, TimeUnit.SECONDS))
        asking.cancelAndJoin()
        bridge.join(5_000)
        assertFalse(bridge.isAlive)
    }

    @Test
    fun `a stored address that climbs out of its folder or leaves the device is not reached`() = runTest {
        server.soTimeout = 300
        listOf("tcp://127.0.0.1:${server.localPort}/home/../etc", "tcp://10.0.0.2:${server.localPort}/home").forEach { stored ->
            val e = assertFailsWith<RemoteCallException> { AcpAnswerSession(stored, "m", false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q") }
            assertTrue(e.failure is RemoteFailure.Failed)
        }
        assertFailsWith<SocketTimeoutException> { server.accept() }
    }

    @Test
    fun `an agent that offers no models is listed by the name it gives`() = runTest {
        agent { request ->
            val id = request.getInt("id")
            if (request.getString("method") == "initialize") listOf(result(id, """{"agentInfo":{"name":"gemini-cli","title":"Gemini CLI"},"agentCapabilities":{}}"""))
            else listOf(result(id, """{"sessionId":"s1"}"""))
        }
        val listed = AcpAnswerSession.list(address, 5_000).single()
        assertEquals("gemini-cli", listed.id)
        assertEquals("Gemini CLI", listed.name)
        assertTrue(listed.readsImages == null)
    }

    @Test
    fun `the models a session offers are listed, grouped or not`() = runTest {
        agent { request ->
            val id = request.getInt("id")
            if (request.getString("method") == "initialize") listOf(result(id, "{}"))
            else listOf(result(id, """{"sessionId":"s1","configOptions":[{"id":"mode","category":"mode","options":[{"value":"ask"}]},""" +
                """{"id":"model","category":"model","type":"select","currentValue":"a","options":[{"group":"g","name":"G","options":[{"value":"a","name":"A"},{"value":"b","name":"B"}]}]}]}"""))
        }
        assertEquals(listOf("a" to "A", "b" to "B"), AcpAnswerSession.list(address, 5_000).map { it.id to it.name })
    }

    @Test
    fun `a session is switched to the chosen model, with the option or the older call`() = runTest {
        val options = """{"sessionId":"s1","configOptions":[{"id":"model","category":"model","currentValue":"a","options":[{"value":"a"},{"value":"b"}]}]}"""
        agent { request ->
            val id = request.getInt("id")
            when (request.getString("method")) {
                "initialize" -> listOf(result(id, "{}"))
                "session/new" -> listOf(result(id, options))
                "session/prompt" -> listOf(update("ok"), result(id, """{"stopReason":"end_turn"}"""))
                else -> listOf(result(id, "{}"))
            }
        }
        AcpAnswerSession(address, "b", false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q")
        val set = received.single { it.optString("method") == "session/set_config_option" }.getJSONObject("params")
        assertEquals("model" to "b", set.getString("configId") to set.getString("value"))

        val older = JSONObject("""{"sessionId":"s1","models":{"availableModels":[{"modelId":"x","name":"X"},{"modelId":"y"}],"currentModelId":"y"}}""")
        val models = checkNotNull(AcpConnection.models(older))
        assertEquals(null, models.configId)
        assertEquals(listOf("x" to "X", "y" to null), models.choices)
        assertEquals("y", models.current)
    }

    @Test
    fun `a model the session does not offer leaves the agent's own`() = runTest {
        agent { request ->
            val id = request.getInt("id")
            when (request.getString("method")) {
                "session/new" -> listOf(result(id, """{"sessionId":"s1","configOptions":[{"id":"model","category":"model","currentValue":"a","options":[{"value":"a"}]}]}"""))
                "session/prompt" -> listOf(result(id, """{"stopReason":"end_turn"}"""))
                else -> listOf(result(id, "{}"))
            }
        }
        AcpAnswerSession(address, "gemini-cli", false, { EgressDecision.Allowed }, 5_000).answer("i", emptyList(), "q")
        assertEquals(listOf("initialize", "session/new", "session/prompt"), received.map { it.optString("method") })
    }

    @Test
    fun `an agent reaches the library's tools through the app's MCP server, and each result goes back on the next step`() = runBlocking {
        val seen = mutableListOf<String>()
        var mcpServers = JSONArray()
        val bridge = thread {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                val writer = socket.getOutputStream().bufferedWriter()
                fun send(line: String) = writer.apply { write(line + "\n"); flush() }
                while (true) {
                    val request = JSONObject(reader.readLine() ?: break)
                    val id = request.getInt("id")
                    when (request.getString("method")) {
                        "initialize" -> send(result(id, """{"agentCapabilities":{"mcpCapabilities":{"http":true}}}"""))
                        "session/new" -> {
                            mcpServers = request.getJSONObject("params").getJSONArray("mcpServers")
                            send(result(id, """{"sessionId":"s1"}"""))
                        }
                        else -> {
                            val mcp = mcpServers.getJSONObject(0)
                            val url = mcp.getString("url")
                            val auth = mcp.getJSONArray("headers").getJSONObject(0).getString("value")
                            seen += request.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text")
                            seen += post(url, null, modern(1, "tools/list", "{}")).first.toString()
                            seen += fromPage(url, auth)
                            seen += JSONObject(post(url, auth, modern(1, "server/discover", "{}")).second).getJSONObject("result").getJSONArray("supportedVersions").getString(0)
                            seen += post(url, auth, modern(2, "tools/list", "{}"), mapOf("Mcp-Method" to "tools/call")).let { "${it.first} " + JSONObject(it.second).getJSONObject("error").getInt("code") }
                            seen += post(url, auth, modern(2, "tools/list", "{}", "2026-01-01")).let { "${it.first} " + JSONObject(it.second).getJSONObject("error").getInt("code") }
                            seen += post(url, auth, modern(2, "nope", "{}")).first.toString()
                            seen += JSONObject(post(url, auth, rpc(3, "initialize", """{"protocolVersion":"2025-06-18"}""")).second).getJSONObject("result").getString("protocolVersion")
                            seen += post(url, auth, """{"jsonrpc":"2.0","method":"notifications/initialized"}""").first.toString()
                            seen += JSONObject(post(url, auth, modern(4, "tools/list", "{}")).second).getJSONObject("result").getJSONArray("tools").getJSONObject(0).getString("name")
                            send(update("Let me look. "))
                            Thread.sleep(300)
                            val found = JSONObject(post(url, auth, modern(5, "tools/call", """{"name":"search","arguments":{"q":"cat"}}"""), mapOf("Mcp-Name" to "=?base64?c2VhcmNo?=")).second)
                            send(update("Found " + found.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")))
                            send(result(id, """{"stopReason":"end_turn"}"""))
                        }
                    }
                }
            }
        }
        val tools = listOf(AgentTool("search", "Finds photos.", """{"type":"object","properties":{"q":{"type":"string"}}}"""))
        AcpToolSession(address, "m", { EgressDecision.Allowed }, 10_000).use { session ->
            val question = AgentMessage.Question("Any cats?")
            val first = session.step("Use the tools.", tools, listOf(question))
            val call = first.calls.single()
            assertEquals("search" to "cat", call.name to call.arguments["q"])
            val second = session.step("Use the tools.", tools, listOf(question, first, AgentMessage.Results(listOf(ToolResult(call.id, "search", "3 cats")))))
            assertEquals("Found 3 cats", second.text)
            assertTrue(second.calls.isEmpty())
        }
        bridge.join(5_000)
        assertEquals(
            listOf("Use the tools.\n\nAny cats?", "401", "403", "2026-07-28", "400 -32020", "400 -32022", "404", "2025-06-18", "202", "search"),
            seen,
        )
        assertEquals("127.0.0.1", URI(mcpServers.getJSONObject(0).getString("url")).host)
    }

    @Test
    fun `an agent without MCP over HTTP answers without tools`() = runBlocking {
        agent { request ->
            val id = request.getInt("id")
            when (request.getString("method")) {
                "initialize" -> listOf(result(id, "{}"))
                "session/new" -> listOf(result(id, """{"sessionId":"s1"}"""))
                else -> listOf(update("No tools here."), result(id, """{"stopReason":"end_turn"}"""))
            }
        }
        val reply = AcpToolSession(address, "m", { EgressDecision.Allowed }, 5_000).use {
            it.step("i", listOf(AgentTool("search", "d", "{}")), listOf(AgentMessage.Question("q")))
        }
        assertEquals("No tools here.", reply.text)
        assertEquals(0, received[1].getJSONObject("params").getJSONArray("mcpServers").length())
    }

    private fun rpc(id: Int, method: String, params: String) = """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""

    /** A request as an MCP 2026-07-28 client sends it: the version in `_meta` and the version and method in headers. */
    private fun modern(id: Int, method: String, params: String, version: String = "2026-07-28"): String {
        val body = JSONObject(params).put("_meta", JSONObject().put("io.modelcontextprotocol/protocolVersion", version))
        return JSONObject(rpc(id, method, "{}")).put("params", body).toString()
    }

    /** A request a web page sends; HttpURLConnection will not set Origin, so it goes over a plain socket. */
    private fun fromPage(url: String, auth: String): String = URI(url).let { uri ->
        Socket(uri.host, uri.port).use { socket ->
            socket.getOutputStream().write("POST /mcp HTTP/1.1\r\nHost: ${uri.host}\r\nOrigin: https://example.com\r\nAuthorization: $auth\r\nContent-Length: 0\r\n\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readLine().split(' ')[1]
        }
    }

    private fun post(url: String, auth: String?, body: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json, text/event-stream")
        auth?.let { connection.setRequestProperty("Authorization", it) }
        val message = JSONObject(body)
        message.optJSONObject("params")?.optJSONObject("_meta")?.let {
            connection.setRequestProperty("MCP-Protocol-Version", it.getString("io.modelcontextprotocol/protocolVersion"))
            connection.setRequestProperty("Mcp-Method", message.getString("method"))
        }
        headers.forEach(connection::setRequestProperty)
        connection.outputStream.use { it.write(body.toByteArray()) }
        val code = connection.responseCode
        return code to ((if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty())
    }
}
