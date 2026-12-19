package dev.irohaco.core.application

import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.AiBackend
import dev.irohaco.core.contracts.Album
import dev.irohaco.core.contracts.AnswerModelSettings
import dev.irohaco.core.contracts.AnswerRuntime
import dev.irohaco.core.contracts.AnswerSession
import dev.irohaco.core.contracts.CapabilityProbe
import dev.irohaco.core.contracts.CollectionsStore
import dev.irohaco.core.contracts.CredentialStore
import dev.irohaco.core.contracts.EgressDecision
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.EgressPolicy
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.InferredPlace
import dev.irohaco.core.contracts.ModelArtifact
import dev.irohaco.core.contracts.ModelCapability
import dev.irohaco.core.contracts.PlaceEvidenceStore
import dev.irohaco.core.contracts.PlaceMatch
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteModel
import dev.irohaco.core.contracts.RemoteModelStore
import dev.irohaco.core.contracts.RemoteProtocol
import dev.irohaco.core.contracts.RemoteSessions
import dev.irohaco.core.contracts.SpaceState
import dev.irohaco.core.contracts.Tag
import dev.irohaco.core.contracts.TaskType
import dev.irohaco.core.contracts.TextIndexStore
import dev.irohaco.core.contracts.TextMatch
import dev.irohaco.core.contracts.TimedPoint
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.contracts.TimelineLabel
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.TimelineReader
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolSession
import dev.irohaco.core.contracts.VectorHit
import dev.irohaco.core.contracts.VectorSearchStore
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.domain.MediaKind
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** A remote model looks the library up with tools before it answers (ADR-0034). */
class AskWithToolsTest {
    private val day = 86_400_000L
    private val catalog = listOf(
        TimelineItem("beach", MediaKind.IMAGE, "content://beach", 20_000 * day),
        TimelineItem("cake", MediaKind.IMAGE, "content://cake", 20_001 * day),
        TimelineItem("old", MediaKind.IMAGE, "content://old", 19_000 * day),
    )
    private val space = testSpace("a", SpaceState.READY, isDefault = true, prefix = null)
    private val vectors = object : VectorSearchStore {
        override fun spaces() = flowOf(listOf(space))
        override suspend fun space(spaceId: String) = space
        override suspend fun setDefault(spaceId: String) = false
        override suspend fun markStale(spaceIds: List<String>) {}
        override suspend fun nearest(spaceId: String, query: FloatArray, limit: Int) = listOf(VectorHit("beach", null, 0.5f))
        override suspend fun coverage(spaceId: String) = 1f
        override suspend fun vectorOf(spaceId: String, assetId: String) = null
    }
    private val texts = object : TextIndexStore {
        override suspend fun recordOcr(targetId: String, revisionDigest: String, text: String, engineRevision: String) {}
        override suspend fun search(query: String, limit: Int) = listOf(TextMatch("cake", null, "Grandma's 80th birthday", fromMemo = true))
        override suspend fun textIn(assetId: String) = "HAPPY BIRTHDAY".takeIf { assetId == "cake" }
    }
    private val collections = object : CollectionsStore {
        override fun tags(place: String?) = flowOf(emptyList<Tag>())
        override fun tagsOf(assetId: String) = flowOf(listOf(Tag("t", "family", 1)))
        override suspend fun albumsOf(assetId: String) = listOf("2024")
        override suspend fun addTag(assetIds: Collection<String>, name: String) = Unit
        override suspend fun removeTag(assetId: String, tagId: String) = Unit
        override suspend fun deleteTag(tagId: String) = Unit
        override fun albums(place: String?) = flowOf(emptyList<Album>())
        override suspend fun createAlbum(title: String) = ""
        override suspend fun addToAlbum(albumId: String, assetIds: List<String>) = Unit
    }
    private val search = SearchMedia(SearchByMeaning(vectors, embedText = { floatArrayOf(1f) }, modelDigest = "d"), SearchText(texts), { ids, _, _ -> catalog.filter { it.assetId in ids } }, { it })
    private val timeline = object : TimelineReader {
        override suspend fun count(query: TimelineQuery) = page(query, 0, Int.MAX_VALUE).size
        override suspend fun page(query: TimelineQuery, offset: Int, limit: Int) =
            catalog.filter { (query.takenFromMs == null || it.sortTimeMs >= query.takenFromMs!!) && (query.takenUntilMs == null || it.sortTimeMs < query.takenUntilMs!!) }
        override suspend fun indexOf(query: TimelineQuery, assetId: String) = null
        override suspend fun between(query: TimelineQuery, fromMs: Long, untilMs: Long) = emptyList<TimelineItem>()
        override suspend fun labels(query: TimelineQuery) = emptyList<TimelineLabel>()
        override fun changes() = emptyFlow<Unit>()
    }
    private val places = object : PlaceEvidenceStore {
        override suspend fun unnamedAreas(limit: Int) = emptyList<GeoPoint>()
        override suspend fun nameArea(area: GeoPoint, name: String) {}
        override suspend fun locatedTimes() = emptyList<TimedPoint>()
        override suspend fun unlocatedTimes() = emptyList<Pair<String, Long>>()
        override suspend fun replaceInferred(places: List<InferredPlace>) {}
        override suspend fun placeNames(includeInferred: Boolean) = listOf("Naha")
        override suspend fun filesAt(names: Collection<String>, includeInferred: Boolean, limit: Int) = emptyList<PlaceMatch>()
        override suspend fun placesOf(assetIds: Collection<String>) =
            mapOf("beach" to PlaceMatch("beach", "Naha", inferred = false), "cake" to PlaceMatch("cake", "Naha", inferred = true)).filterKeys { it in assetIds }
    }
    private val images = object : IndexImageReader {
        override suspend fun read(contentUri: String) = contentUri.toByteArray()
        override suspend fun readFrame(contentUri: String, timestampMs: Long) = contentUri.toByteArray()
    }
    private fun tools() = LibraryTools(
        search, timeline, places, images, zone = ZoneOffset.UTC, collections = collections, text = texts,
        codes = { listOf("https://example.com/menu") },
        now = { ZonedDateTime.of(2026, 12, 15, 9, 0, 0, 0, ZoneOffset.UTC) },
    )

    private val claude = RemoteModel("claude", "anthropic", "claude-x", "Claude", RemoteAnswering.NEEDED + ModelCapability.TOOLS)

    /** The model's replies, one per step; it is given every message so far each time. */
    private var script: (Int) -> AgentMessage.Reply = { AgentMessage.Reply("ANSWER: no idea\nKNOWN: no", emptyList(), "[]") }
    private val seen = mutableListOf<List<AgentMessage>>()
    private val sentWith = mutableListOf<Set<EgressPayload>>()
    private val instructions = mutableListOf<String>()
    private var memosAllowed = true

    private val policy = object : EgressPolicy {
        override suspend fun authorize(task: TaskType, profileId: String, payloads: Set<EgressPayload>, assetIds: Set<String>): EgressDecision {
            val ungranted = payloads.filter { it == EgressPayload.USER_ANNOTATIONS && !memosAllowed }.toSet()
            return if (ungranted.isEmpty()) EgressDecision.Allowed else EgressDecision.Denied(ungranted, emptySet())
        }
    }
    private val sessions = object : RemoteSessions {
        override fun open(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend () -> EgressDecision): AnswerSession = error("unused")
        override fun openTools(connection: RemoteConnection, apiKey: String, model: RemoteModel, authorize: suspend () -> EgressDecision) = object : ToolSession {
            override suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply {
                check(authorize() == EgressDecision.Allowed)
                instructions += instruction
                seen += messages.toList()
                return script(seen.size)
            }
        }
    }
    private val remote = RemoteAnswering(
        object : RemoteModelStore {
            override val models = flowOf(listOf(claude))
            override suspend fun model(profileId: String) = claude.takeIf { it.profileId == profileId }
            override suspend fun connection(id: String) = RemoteConnection(id, RemoteProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1")
            override suspend fun credentialRef(connectionId: String) = "ref"
            override suspend fun addModel(model: RemoteModel) = Unit
            override suspend fun removeModel(profileId: String) = Unit
        },
        object : CredentialStore {
            override fun save(secret: String) = "ref"
            override fun read(ref: String) = "key"
            override fun delete(ref: String) = Unit
        },
        sessions,
        policy,
    )

    /** A model on this device that steps through [script] as the remote one does. */
    private var planReply: String? = null
    private val local = object : AnswerSession {
        override suspend fun answer(instruction: String, images: List<ByteArray>, question: String, think: Boolean, onText: (String) -> Unit) = planReply ?: error("unused")
        override suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply {
            seen += messages.toList()
            return script(seen.size)
        }
        override suspend fun warm() = Unit
        override fun close() = Unit
    }

    private fun TestScope.library(picked: String? = "claude", onDevice: Boolean = false, tools: Boolean = true, language: java.util.Locale = java.util.Locale.ENGLISH) = AskLibrary(
        installed = { id -> "path".takeIf { onDevice && id == "g" } },
        settings = object : AnswerModelSettings {
            override val answerModel = MutableStateFlow(picked)
            override suspend fun setAnswerModel(id: String) = Unit
        },
        runtime = AnswerRuntime { _, _ -> local },
        catalog = listOf(ModelArtifact("g", "G", "", 0, "", tools = tools)),
        images = images,
        io = StandardTestDispatcher(testScheduler),
        scope = backgroundScope,
        backend = { AiBackend.CPU },
        remote = remote,
        now = { ZonedDateTime.of(2026, 12, 15, 9, 0, 0, 0, ZoneOffset.UTC) },
        language = { language },
    )

    private fun call(n: Int, name: String, vararg args: Pair<String, Any?>) = ToolCall("c$n", name, mapOf(*args))

    private suspend fun AskLibrary.agreed(question: String, tools: LibraryTools = tools()): AskResult {
        assertIs<AskResult.NeedsConsent>(askWithTools(question, emptyList(), tools)).agree()
        return askWithTools(question, emptyList(), tools)!!
    }

    @Test
    fun `the search bar's sentence is read by the model, and with no model it is left to the rules`() = runTest {
        planReply = """{"words": ["fireworks"], "place": "Nowhere", "from": "2025-06-01", "until": "2025-08-31", "kind": "photo", "show": true}"""
        val now = { ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC) }
        val reading = assertNotNull(ChatWithLibrary(search, library(picked = "g", onDevice = true), now).reread("去年の夏の花火の写真"))
        assertEquals(true, reading.show)
        assertEquals(MediaKind.IMAGE, reading.read.kind)
        assertEquals(ZonedDateTime.of(2025, 6, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), reading.read.fromMs)
        // A place no photo was taken at stays among the words.
        assertEquals("Nowhere fireworks", reading.read.rest)
        assertEquals(null, reading.read.place)
        assertNull(ChatWithLibrary(search, library(picked = null), now).reread("去年の夏の花火の写真"))
    }

    @Test
    fun `the model searches, looks at what it found and cites it, and each result goes back to it`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "birthday")), "[]")
                2 -> AgentMessage.Reply("", listOf(call(2, LibraryTools.LOOK, "numbers" to listOf(2))), "[]")
                else -> AgentMessage.Reply("ANSWER: Grandma's 80th, in Naha [2].\nKNOWN: yes\nSOURCES: 2=USER_STATED", emptyList(), "[]")
            }
        }
        val answer = assertIs<AskResult.Answered>(library().agreed("Whose birthday was it?"))

        assertEquals("Grandma's 80th, in Naha [2].", answer.text)
        assertEquals(listOf("cake" to Basis.USER_STATED), answer.citations.map { it.hit.item.assetId to it.basis })
        assertEquals(listOf(LibraryTools.SEARCH, LibraryTools.LOOK), answer.steps.map { it.tool })
        assertEquals("Claude", answer.remoteModel)
        // "Last year" is read from the device's date, not from when the model was trained.
        assertTrue(instructions.all { "Today is 2026-12-15 (Tuesday) on the user's device. Read dates such as \"last year\" or \"last summer\" from it, not from what you know." in it })
        // Answers are in the app's language, whatever the question or the tools are in.
        assertTrue(instructions.all { it.endsWith("Always answer in English, even when the question or the tools are in another language.") })
        val found = assertIs<AgentMessage.Results>(seen[1].last()).results.single()
        assertTrue("Grandma's 80th birthday" in found.text && "place guessed: Naha" in found.text, found.text)
        // A remote model is not told when a file was taken.
        assertFalse("2024" in found.text, found.text)
        val looked = assertIs<AgentMessage.Results>(seen[2].last()).results.single()
        assertEquals(listOf("content://cake"), looked.images.map { String(it) })
    }

    @Test
    fun `a model that answers without looking is asked once to look first, and its answer stands when it still does not`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("ANSWER: Yakiniku Usagi.\nKNOWN: yes", emptyList(), "[]")
                2 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "birthday")), "[]")
                else -> AgentMessage.Reply("ANSWER: Grandma's 80th [1].\nKNOWN: yes\nSOURCES: 1=USER_STATED", emptyList(), "[]")
            }
        }
        val looked = assertIs<AskResult.Answered>(library().agreed("Whose birthday was it?"))
        assertEquals("Grandma's 80th [1].", looked.text)
        assertEquals(listOf(LibraryTools.SEARCH), looked.steps.map { it.tool })
        assertEquals(AskLibrary.LOOK_FIRST, assertIs<AgentMessage.Question>(seen[1].last()).text)

        seen.clear()
        script = { AgentMessage.Reply("ANSWER: Hello.\nKNOWN: yes", emptyList(), "[]") }
        assertEquals("Hello.", assertIs<AskResult.Answered>(library().agreed("Hi")).text)
        assertEquals(2, seen.size)
    }

    @Test
    fun `a kind the user has not allowed is left out of the result, and the model is told so`() = runTest {
        memosAllowed = false
        script = { step ->
            if (step == 1) AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "birthday")), "[]")
            else AgentMessage.Reply("ANSWER: I cannot tell.\nKNOWN: no", emptyList(), "[]")
        }
        library().agreed("Whose birthday was it?")

        val result = assertIs<AgentMessage.Results>(seen[1].last()).results.single().text
        assertFalse("Grandma" in result, result)
        assertTrue("memos were left out" in result, result)
    }

    @Test
    fun `without words a search lists the period, and the places are counted`() = runTest {
        script = { step ->
            if (step == 1) AgentMessage.Reply("", listOf(call(1, LibraryTools.PLACES, "from" to "2024-10-01", "until" to "2024-10-31")), "[]")
            else AgentMessage.Reply("ANSWER: Naha.\nKNOWN: yes", emptyList(), "[]")
        }
        library().agreed("Where did I go in October 2024?")

        val result = assertIs<AgentMessage.Results>(seen[1].last()).results.single().text
        assertTrue("2 files" in result && "Naha: 2 files" in result, result)
    }

    @Test
    fun `the model asks the days words such as last summer mean, from the device's date`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.WHEN, "text" to "去年の夏"), call(2, LibraryTools.WHEN, "text" to "花火")), "[]")
                else -> AgentMessage.Reply("ANSWER: Naha.\nKNOWN: yes", emptyList(), "[]")
            }
        }
        val answer = assertIs<AskResult.Answered>(library().agreed("去年の夏どこ行った？"))

        val (summer, none) = assertIs<AgentMessage.Results>(seen[1].last()).results.map { it.text.lines().first() }
        assertEquals("from: 2025-06-01, until: 2025-08-31", summer)
        assertEquals("No days could be read from \"花火\". Today is 2026-12-15.", none)
        assertEquals(listOf("去年の夏", "花火"), answer.steps.map { it.subject })
    }

    @Test
    fun `the model reads a skill the instruction lists, which the user is not shown as a step`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.SKILL, "name" to "dates"), call(2, LibraryTools.SKILL, "name" to "cooking")), "[]")
                else -> AgentMessage.Reply("ANSWER: Naha.\nKNOWN: yes", emptyList(), "[]")
            }
        }
        val answer = assertIs<AskResult.Answered>(library().agreed("去年の夏どこ行った？"))

        assertTrue("- dates: when the question has words for a time" in instructions.first(), instructions.first())
        val (dates, none) = assertIs<AgentMessage.Results>(seen[1].last()).results.map { it.text.lines().first() }
        assertTrue(dates.startsWith("Call work_out_dates"), dates)
        assertEquals("There is no skill named \"cooking\". The skills: dates, places, searching, codes, text, counting.", none)
        assertEquals(emptyList(), answer.steps)
    }

    @Test
    fun `an answer not in the app's language is asked for again once, after results that remind the model of it`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "cake")), "[]")
                2 -> AgentMessage.Reply("ANSWER: In Naha [1].\nKNOWN: yes\nSOURCES: 1=OBSERVED", emptyList(), "[]")
                else -> AgentMessage.Reply("ANSWER: 那覇です [1]。\nKNOWN: yes\nSOURCES: 1=OBSERVED", emptyList(), "[]")
            }
        }
        val answer = assertIs<AskResult.Answered>(library(language = java.util.Locale.JAPANESE).agreed("Where was the cake?"))

        assertTrue(assertIs<AgentMessage.Results>(seen[1].last()).results.last().text.endsWith("(Answer the user in Japanese.)"))
        assertEquals("Write your answer again in Japanese, in the same form.", assertIs<AgentMessage.Question>(seen[2].last()).text)
        assertEquals("那覇です [1]。", answer.text)
        assertEquals(3, seen.size)
    }

    @Test
    fun `the model reads the codes in photos it found, on the device`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "cake")), "[]")
                2 -> AgentMessage.Reply("", listOf(call(2, LibraryTools.CODES, "numbers" to listOf(1))), "[]")
                else -> AgentMessage.Reply("ANSWER: https://example.com/menu [1]\nKNOWN: yes\nSOURCES: 1=OBSERVED", emptyList(), "[]")
            }
        }
        val answer = assertIs<AskResult.Answered>(library().agreed("What does the QR code on the cake say?"))

        val read = assertIs<AgentMessage.Results>(seen[2].last()).results.single().text
        assertTrue(read.startsWith("[1] \n\"https://example.com/menu\""), read)
        assertEquals(listOf(LibraryTools.SEARCH, LibraryTools.CODES), answer.steps.map { it.tool })
        assertTrue(ANSWER_SKILLS.map { it.name }.containsAll(listOf("codes", "text", "counting")))
    }

    @Test
    fun `the map the model shows comes with its answer, its last day included`() = runTest {
        script = { step ->
            if (step == 1) AgentMessage.Reply("", listOf(call(1, LibraryTools.MAP, "from" to "2025-06-01", "until" to "2025-08-31")), "[]")
            else AgentMessage.Reply("ANSWER: Naha.\nKNOWN: yes", emptyList(), "[]")
        }
        val answer = assertIs<AskResult.Answered>(library().agreed("Where did I go last summer?"))

        val june = java.time.LocalDate.of(2025, 6, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val september = java.time.LocalDate.of(2025, 9, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(june to september, answer.map)
        assertEquals(LibraryTools.MAP, answer.steps.single().tool)
    }

    @Test
    fun `details give the tags, albums and the text read in full, but not when it was taken to a remote model`() = runTest {
        script = { step ->
            when (step) {
                1 -> AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "birthday")), "[]")
                2 -> AgentMessage.Reply("", listOf(call(2, LibraryTools.DETAILS, "numbers" to listOf(2))), "[]")
                else -> AgentMessage.Reply("ANSWER: done\nKNOWN: yes", emptyList(), "[]")
            }
        }
        library().agreed("What is written on the cake?")

        val result = assertIs<AgentMessage.Results>(seen[2].last()).results.single().text
        assertTrue("[2] photo" in result && "Tags: family" in result && "Albums: 2024" in result && "HAPPY BIRTHDAY" in result, result)
        assertFalse("Taken" in result, result)
    }

    @Test
    fun `after eight calls the model answers from what it has`() = runTest {
        script = { step ->
            if (step <= 20) AgentMessage.Reply("ANSWER: still looking", listOf(call(step, LibraryTools.SEARCH, "words" to "beach")), "[]")
            else error("asked again")
        }
        val answer = assertIs<AskResult.Answered>(library().agreed("Beach?"))

        assertEquals(AskLibrary.MAX_CALLS, answer.steps.size)
        assertEquals(AskLibrary.MAX_CALLS + 1, seen.size)
        assertTrue("No more tools" in assertIs<AgentMessage.Results>(seen.last().last()).results.single().text)
    }

    @Test
    fun `a model added before the tool test is tested once, and one that calls no tool answers in one step`() = runTest {
        val older = claude.copy(capabilities = RemoteAnswering.NEEDED)
        var tested = 0
        val added = mutableListOf<ModelCapability>()
        fun answering(passes: Boolean) = RemoteAnswering(
            object : RemoteModelStore {
                override val models = flowOf(listOf(older))
                override suspend fun model(profileId: String) = older
                override suspend fun connection(id: String) = RemoteConnection(id, RemoteProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1")
                override suspend fun credentialRef(connectionId: String) = "ref"
                override suspend fun addModel(model: RemoteModel) = Unit
                override suspend fun addCapability(profileId: String, capability: ModelCapability) { added += capability }
                override suspend fun removeModel(profileId: String) = Unit
            },
            object : CredentialStore {
                override fun save(secret: String) = "ref"
                override fun read(ref: String) = "key"
                override fun delete(ref: String) = Unit
            },
            sessions,
            policy,
            probe = object : CapabilityProbe {
                override suspend fun probe(connection: RemoteConnection, apiKey: String, modelId: String) = error("unused")
                override suspend fun callsTools(connection: RemoteConnection, apiKey: String, modelId: String) = passes.also { tested++ }
            },
        )
        val fails = answering(passes = false)
        assertFalse(fails.callsTools(older))
        assertFalse(fails.callsTools(older))
        assertEquals(1, tested)
        assertTrue(answering(passes = true).callsTools(older))
        assertEquals(listOf(ModelCapability.TOOLS), added)
    }

    @Test
    fun `a model on this device that calls tools looks the library up too, with nothing left out`() = runTest {
        memosAllowed = false
        script = { step ->
            if (step == 1) AgentMessage.Reply("", listOf(call(1, LibraryTools.SEARCH, "words" to "birthday")), "")
            else AgentMessage.Reply("ANSWER: Grandma's 80th [2].\nKNOWN: yes\nSOURCES: 2=USER_STATED", emptyList(), "")
        }
        val answer = assertIs<AskResult.Answered>(library(picked = null, onDevice = true).askWithTools("Whose birthday?", emptyList(), tools()))

        assertEquals(listOf("cake"), answer.citations.map { it.hit.item.assetId })
        assertEquals(null, answer.remoteModel)
        val found = assertIs<AgentMessage.Results>(seen[1].last()).results.single().text
        // Nothing leaves the device, so the memo and when it was taken are given.
        assertTrue("Grandma's 80th birthday" in found && "2024" in found, found)
        assertEquals(null, library(picked = null, onDevice = true, tools = false).askWithTools("Whose birthday?", emptyList(), tools()))
    }

    @Test
    fun `a model on this device is answered from one search instead`() = runTest {
        assertEquals(null, library(picked = null).askWithTools("Beach?", emptyList(), tools()))
    }
}
