package dev.irohaco.core.application

import dev.irohaco.core.contracts.CredentialStore
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.EgressPolicy
import dev.irohaco.core.contracts.ImageModelSettings
import dev.irohaco.core.contracts.ImageSaver
import dev.irohaco.core.contracts.ImageSession
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.MadeImages
import dev.irohaco.core.contracts.ModelCapability.INPUT_IMAGE
import dev.irohaco.core.contracts.ModelCapability.INPUT_TEXT
import dev.irohaco.core.contracts.ModelCapability.OUTPUT_IMAGE
import dev.irohaco.core.contracts.ModelCapability.OUTPUT_TEXT
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteImageSessions
import dev.irohaco.core.contracts.RemoteModel
import dev.irohaco.core.contracts.RemoteModelStore
import dev.irohaco.core.contracts.RemoteProtocol
import dev.irohaco.core.contracts.TaskType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Images are made only by a model that made the sample picture, after consent and the policy, with exactly what goes (ADR-0032). */
class MakeImagesTest {
    private val drawer = RemoteModel("draw", "c", "gpt-image", "GPT Image", setOf(INPUT_TEXT, INPUT_IMAGE, OUTPUT_IMAGE))
    private val wordsOnly = RemoteModel("words", "c", "flux", "Flux", setOf(INPUT_TEXT, OUTPUT_IMAGE))
    private val chat = RemoteModel("chat", "c", "gpt", "GPT", setOf(INPUT_TEXT, INPUT_IMAGE, OUTPUT_TEXT))
    private val models = MutableStateFlow(listOf(chat, drawer, wordsOnly))
    private val store = object : RemoteModelStore {
        override val models = this@MakeImagesTest.models
        override suspend fun model(profileId: String) = models.value.firstOrNull { it.profileId == profileId }
        override suspend fun connection(id: String) = RemoteConnection(id, RemoteProtocol.OPENAI_IMAGES, "https://api.openai.com/v1")
        override suspend fun credentialRef(connectionId: String) = "ref"
        override suspend fun addModel(model: RemoteModel) = Unit
        override suspend fun removeModel(profileId: String) = Unit
    }
    private val credentials = object : CredentialStore {
        override fun save(secret: String) = "ref"
        override fun read(ref: String) = "key"
        override fun delete(ref: String) = Unit
    }
    private val asked = mutableListOf<Triple<TaskType, Set<EgressPayload>, Set<String>>>()
    private var allowed = true
    private val policy = object : EgressPolicy {
        override suspend fun authorize(task: TaskType, profileId: String, payloads: Set<EgressPayload>, assetIds: Set<String>): EgressDecision {
            asked += Triple(task, payloads, assetIds)
            return if (allowed) EgressDecision.Allowed else EgressDecision.Denied(payloads, emptySet())
        }
    }
    private val picked = MutableStateFlow<String?>(null)
    private val settings = object : ImageModelSettings {
        override val imageModel = picked
        override suspend fun setImageModel(id: String) { picked.value = id }
    }
    private val read = mutableListOf<String>()
    private val reader = object : IndexImageReader {
        override suspend fun read(contentUri: String) = byteArrayOf(9).also { read += contentUri }
        override suspend fun readFrame(contentUri: String, timestampMs: Long) = error("no frames")
    }
    private val sent = mutableListOf<Pair<String, Int>>()

    /** Like the real session: it asks first, and sends only when allowed. */
    private val sessions = RemoteImageSessions { _, _, model, authorize ->
        ImageSession { prompt, sources ->
            val decision = authorize()
            if (decision is EgressDecision.Denied) throw EgressDeniedException(decision)
            sent += "${model.profileId}:$prompt" to sources.size
            MadeImages(listOf(byteArrayOf(1, 2)))
        }
    }
    private val saved = mutableListOf<ByteArray>()
    private val make = MakeImages(store, credentials, sessions, policy, settings, reader, ImageSaver { saved += it; "content://saved/1" })

    private suspend fun agreed(prompt: String, source: MakeImages.Source? = null): MakeImages.Result {
        (make.make(prompt, source) as? MakeImages.Result.NeedsConsent)?.agree?.invoke()
        return make.make(prompt, source)
    }

    @Test
    fun `only models that made the sample picture are offered, the first until one is picked`() = runTest {
        assertEquals(listOf("draw", "words"), make.models.first().map { it.profileId })
        assertEquals("draw", make.chosen.first())
        make.choose("words")
        assertEquals("words", make.chosen.first())
        assertEquals(listOf("GPT Image", "Flux"), make.choices.first().all.map { it.name })
    }

    @Test
    fun `nothing goes before the user agrees, and then only the words`() = runTest {
        val first = make.make("a cat", null)
        assertIs<MakeImages.Result.NeedsConsent>(first)
        assertEquals(setOf(EgressPayload.QUERY_TEXT), first.payloads)
        assertTrue(sent.isEmpty())
        first.agree()
        val made = assertIs<MakeImages.Result.Made>(make.make("a cat", null))
        assertEquals(1, made.images.size)
        assertEquals(listOf("draw:a cat" to 0), sent)
        assertTrue(asked.all { it == Triple(TaskType.IMAGE_GENERATE, setOf(EgressPayload.QUERY_TEXT), emptySet<String>()) })
    }

    @Test
    fun `changing a photo sends it, checked as that file`() = runTest {
        assertIs<MakeImages.Result.Made>(agreed("make it snow", MakeImages.Source.Photo("a-1", "content://a-1")))
        assertEquals(listOf("content://a-1"), read)
        assertEquals(listOf("draw:make it snow" to 1), sent)
        assertEquals(Triple(TaskType.IMAGE_EDIT, setOf(EgressPayload.QUERY_TEXT, EgressPayload.IMAGE_PIXELS), setOf("a-1")), asked.last())
    }

    @Test
    fun `changing a made image sends it as it came, tied to no photo`() = runTest {
        assertIs<MakeImages.Result.Made>(agreed("make it snow", MakeImages.Source.Made(byteArrayOf(9))))
        assertTrue(read.isEmpty())
        assertEquals(listOf("draw:make it snow" to 1), sent)
        assertEquals(Triple(TaskType.IMAGE_EDIT, setOf(EgressPayload.QUERY_TEXT, EgressPayload.IMAGE_PIXELS), emptySet<String>()), asked.last())
    }

    @Test
    fun `a model that cannot take a photo is not sent one`() = runTest {
        make.choose("words")
        assertIs<MakeImages.Result.CannotEdit>(make.make("make it snow", MakeImages.Source.Photo("a-1", "content://a-1")))
        assertTrue(read.isEmpty() && sent.isEmpty())
    }

    @Test
    fun `a refusal sends nothing and is not tried elsewhere`() = runTest {
        allowed = false
        val failed = assertIs<MakeImages.Result.Failed>(agreed("a cat"))
        assertIs<EgressDeniedException>(failed.cause)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `without an image model there is nothing to send to`() = runTest {
        models.value = listOf(chat)
        assertIs<MakeImages.Result.NoModel>(make.make("a cat", null))
    }

    @Test
    fun `saving hands the image to the library`() = runTest {
        assertEquals("content://saved/1", make.save(byteArrayOf(5)))
        assertEquals(listOf(5.toByte()), saved.single().toList())
    }
}
