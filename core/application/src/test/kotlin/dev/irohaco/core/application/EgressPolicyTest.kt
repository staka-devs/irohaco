package dev.irohaco.core.application

import dev.irohaco.core.contracts.CapabilityProbe
import dev.irohaco.core.contracts.ConnectionStore
import dev.irohaco.core.contracts.CredentialStore
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressGrant
import dev.irohaco.core.contracts.EgressGrantStore
import dev.irohaco.core.contracts.EgressPayload.IMAGE_PIXELS
import dev.irohaco.core.contracts.EgressPayload.QUERY_TEXT
import dev.irohaco.core.contracts.EgressPayload.USER_ANNOTATIONS
import dev.irohaco.core.contracts.ModelCapability
import dev.irohaco.core.contracts.ProbedModel
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteModel
import dev.irohaco.core.contracts.RemoteModelStore
import dev.irohaco.core.contracts.RemoteProtocol
import dev.irohaco.core.contracts.TaskType
import dev.irohaco.core.contracts.TaskType.IMAGE_INDEX
import dev.irohaco.core.contracts.TaskType.RAG
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import dev.irohaco.core.contracts.agentFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Nothing leaves the device unless each kind of content has its own grant for the task (ADR-0002, API-007, AC-009). */
class EgressPolicyTest {
    private val profiles = mapOf("gpt" to "openai")
    private val store = object : EgressGrantStore {
        override val connections = emptyFlow<List<RemoteConnection>>()
        override val grants = MutableStateFlow(emptySet<EgressGrant>())
        var kept = emptySet<String>()

        override suspend fun granted(profileId: String, task: TaskType) =
            grants.value.filter { it.connectionId == profiles[profileId] && it.task == task }.map { it.payload }.toSet()

        override suspend fun blocked(assetIds: Set<String>) = assetIds intersect kept

        override suspend fun set(grant: EgressGrant, allowed: Boolean) {
            grants.value = if (allowed) grants.value + grant else grants.value - grant
        }
    }
    private val policy = GrantedEgressPolicy(store)
    private val rows = mutableMapOf<String, String>() // connection id to key reference
    private val connectionStore = object : ConnectionStore {
        var failing = false

        override suspend fun add(id: String, protocol: RemoteProtocol, baseUrl: String, credentialRef: String) {
            check(!failing)
            rows[id] = credentialRef
        }

        override suspend fun remove(id: String) = rows.remove(id)
    }
    private val keys = mutableMapOf<String, String>()
    private val credentials = object : CredentialStore {
        override fun save(secret: String) = "ref${keys.size}".also { keys[it] = secret }
        override fun read(ref: String) = keys[ref]
        override fun delete(ref: String) {
            keys.remove(ref)
        }
    }
    private val models = mutableListOf<RemoteModel>()
    private val modelStore = object : RemoteModelStore {
        override val models = MutableStateFlow(emptyList<RemoteModel>())
        override suspend fun model(profileId: String) = this@EgressPolicyTest.models.firstOrNull { it.profileId == profileId }
        override suspend fun connection(id: String) = rows[id]?.let { RemoteConnection(id, RemoteProtocol.OPENAI_CHAT, "https://api.openai.com/v1") }
        override suspend fun credentialRef(connectionId: String) = rows[connectionId]
        override suspend fun addModel(model: RemoteModel) {
            this@EgressPolicyTest.models += model
        }
        override suspend fun removeModel(profileId: String) {
            this@EgressPolicyTest.models.removeAll { it.profileId == profileId }
        }
    }
    private var probed = emptyList<String>()
    private val probe = CapabilityProbe { _, key, model ->
        probed = listOf(key, model)
        ProbedModel(setOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_TEXT))
    }
    private var ids = 0
    private val manage = ManageEgress(store, connectionStore, credentials, { "c${ids++}" }, modelStore, probe)

    @Test
    fun `an embedding format is offered the search and index jobs, a chat format the questions, an image format the images`() {
        assertEquals(setOf(TaskType.SEARCH_QUERY, IMAGE_INDEX, TaskType.VIDEO_INDEX), ManageEgress.offeredFor(RemoteProtocol.GEMINI_EMBED_CONTENT).keys)
        assertEquals(setOf(RAG), ManageEgress.offeredFor(RemoteProtocol.ANTHROPIC_MESSAGES).keys)
        assertEquals(ManageEgress.offered.getValue(RAG), ManageEgress.offeredFor(RemoteProtocol.OPENAI_CHAT).getValue(RAG))
        assertEquals(setOf(TaskType.IMAGE_GENERATE, TaskType.IMAGE_EDIT), ManageEgress.offeredFor(RemoteProtocol.OPENROUTER_IMAGES).keys)
        assertEquals(setOf(RAG), ManageEgress.offeredFor(RemoteProtocol.OPENAI_RESPONSES).keys)
    }

    @Test
    fun `with no grants nothing is sent`() = runTest {
        assertEquals(EgressDecision.Denied(setOf(QUERY_TEXT, IMAGE_PIXELS), emptySet()), policy.authorize(RAG, "gpt", setOf(QUERY_TEXT, IMAGE_PIXELS), emptySet()))
    }

    @Test
    fun `each payload needs its own grant for the task`() = runTest {
        manage.set(EgressGrant("openai", RAG, QUERY_TEXT), true)
        manage.set(EgressGrant("openai", IMAGE_INDEX, IMAGE_PIXELS), true)
        // The image grant is for indexing, so a question with images is still refused, naming what is missing.
        assertEquals(EgressDecision.Denied(setOf(IMAGE_PIXELS), emptySet()), policy.authorize(RAG, "gpt", setOf(QUERY_TEXT, IMAGE_PIXELS), emptySet()))
        manage.set(EgressGrant("openai", RAG, IMAGE_PIXELS), true)
        assertEquals(EgressDecision.Allowed, policy.authorize(RAG, "gpt", setOf(QUERY_TEXT, IMAGE_PIXELS), emptySet()))
    }

    @Test
    fun `a grant taken back refuses the next request`() = runTest {
        manage.set(EgressGrant("openai", RAG, USER_ANNOTATIONS), true)
        assertEquals(EgressDecision.Allowed, policy.authorize(RAG, "gpt", setOf(USER_ANNOTATIONS), emptySet()))
        manage.set(EgressGrant("openai", RAG, USER_ANNOTATIONS), false)
        assertEquals(EgressDecision.Denied(setOf(USER_ANNOTATIONS), emptySet()), policy.authorize(RAG, "gpt", setOf(USER_ANNOTATIONS), emptySet()))
    }

    @Test
    fun `a photo kept from sending is refused even with grants`() = runTest {
        manage.set(EgressGrant("openai", RAG, IMAGE_PIXELS), true)
        store.kept = setOf("private")
        assertEquals(EgressDecision.Denied(emptySet(), setOf("private")), policy.authorize(RAG, "gpt", setOf(IMAGE_PIXELS), setOf("private", "beach")))
    }

    @Test
    fun `another connection's grants do not count`() = runTest {
        manage.set(EgressGrant("anthropic", RAG, QUERY_TEXT), true)
        assertEquals(EgressDecision.Denied(setOf(QUERY_TEXT), emptySet()), policy.authorize(RAG, "gpt", setOf(QUERY_TEXT), emptySet()))
    }

    @Test
    fun `a connection keeps only the key's reference, and removing it removes the key`() = runTest {
        manage.add(RemoteProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1/", " secret-key ")
        assertEquals(mapOf("c0" to "ref0"), rows)
        assertEquals("secret-key", keys["ref0"])
        manage.remove("c0")
        assertTrue(rows.isEmpty() && keys.isEmpty())
    }

    @Test
    fun `a connection that cannot be saved leaves no key behind`() = runTest {
        connectionStore.failing = true
        assertFailsWith<IllegalStateException> { manage.add(RemoteProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "k") }
        assertTrue(keys.isEmpty())
    }

    @Test
    fun `only http and https URLs with a host are taken, and plain http is told apart`() = runTest {
        assertEquals(ManageEgress.UrlKind.HTTPS, ManageEgress.urlKind("https://api.openai.com/v1"))
        assertEquals(ManageEgress.UrlKind.PLAIN_HTTP, ManageEgress.urlKind("http://192.168.1.20:8080/v1"))
        assertEquals(ManageEgress.UrlKind.INVALID, ManageEgress.urlKind("ftp://example.com"))
        assertEquals(ManageEgress.UrlKind.INVALID, ManageEgress.urlKind("api.openai.com"))
        assertFailsWith<IllegalArgumentException> { manage.add(RemoteProtocol.OPENAI_CHAT, "not a url", "k") }
        assertFailsWith<IllegalArgumentException> { manage.add(RemoteProtocol.OPENAI_CHAT, "https://api.openai.com/v1", " ") }
    }

    @Test
    fun `an agent is reached only on this device's own port and keeps no key, and only the agent's format takes that address`() = runTest {
        val agent = "tcp://127.0.0.1:8765/data/data/com.termux/files/home"
        assertEquals(ManageEgress.UrlKind.LOCAL_AGENT, ManageEgress.urlKind(agent))
        assertEquals(ManageEgress.UrlKind.INVALID, ManageEgress.urlKind("tcp://192.168.1.20:8765"))
        assertEquals(ManageEgress.UrlKind.INVALID, ManageEgress.urlKind("tcp://127.0.0.1"))
        assertTrue(ManageEgress.fits(RemoteProtocol.ACP, agent, "", plainAccepted = false))
        assertFalse(ManageEgress.fits(RemoteProtocol.OPENAI_CHAT, agent, "k", plainAccepted = true))
        assertFalse(ManageEgress.fits(RemoteProtocol.ACP, "https://api.openai.com/v1", "k", plainAccepted = true))
        manage.add(RemoteProtocol.ACP, agent, "")
        assertFailsWith<IllegalArgumentException> { manage.add(RemoteProtocol.ACP, "tcp://10.0.0.2:8765", "") }
    }

    @Test
    fun `an agent's working folder is a plain absolute path, and nothing climbs out of it`() = runTest {
        assertEquals("/data/data/com.termux/files/home", agentFolder("tcp://127.0.0.1:8765/data/data/com.termux/files/home/"))
        assertEquals("/", agentFolder("tcp://127.0.0.1:8765"))
        assertEquals("/", agentFolder("tcp://127.0.0.1:8765/"))
        listOf(
            "/home/../etc", "/home/%2e%2e/etc", "/home/%2E%2E", "/..", "/home/./x", "/home//x", "/home%5C..%5Cetc", "/home%00", "/home%0A",
            "/home?x=1", "/home#x",
        ).forEach { path ->
            assertNull(agentFolder("tcp://127.0.0.1:8765$path"), path)
            assertEquals(ManageEgress.UrlKind.INVALID, ManageEgress.urlKind("tcp://127.0.0.1:8765$path"), path)
        }
        assertFailsWith<IllegalArgumentException> { manage.add(RemoteProtocol.ACP, "tcp://127.0.0.1:8765/home/../../", "") }
    }

    @Test
    fun `a model is tested with the connection's key and kept with what the test found`() = runTest {
        manage.add(RemoteProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "secret-key")
        assertEquals(setOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_TEXT), manage.addModel("c0", " gpt-x ", ""))
        assertEquals(listOf("secret-key", "gpt-x"), probed)
        assertEquals(RemoteModel("c1", "c0", "gpt-x", "gpt-x", setOf(ModelCapability.INPUT_TEXT, ModelCapability.OUTPUT_TEXT)), models.single())
        manage.removeModel("c1")
        assertTrue(models.isEmpty())
    }
}
