package dev.irohaco

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.irohaco.core.application.AskLibrary
import dev.irohaco.core.application.AskResult
import dev.irohaco.core.application.LibraryTools
import dev.irohaco.core.application.ModelCatalog
import dev.irohaco.core.application.SearchByMeaning
import dev.irohaco.core.application.SearchMedia
import dev.irohaco.core.application.SearchPlaces
import dev.irohaco.core.application.SearchText
import dev.irohaco.core.contracts.AiBackend
import dev.irohaco.core.contracts.AnswerModelSettings

import dev.irohaco.core.contracts.EmbeddingSpace
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.InferredPlace
import dev.irohaco.core.contracts.MediaAccessCheck
import dev.irohaco.core.contracts.MediaItems
import dev.irohaco.core.contracts.PlaceEvidenceStore
import dev.irohaco.core.contracts.PlaceMatch
import dev.irohaco.core.contracts.TextIndexStore
import dev.irohaco.core.contracts.TextMatch
import dev.irohaco.core.contracts.TimedPoint
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.contracts.TimelineLabel
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.TimelineReader
import dev.irohaco.core.contracts.VectorHit
import dev.irohaco.core.contracts.VectorSearchStore
import dev.irohaco.core.domain.GeoPoint
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.infrastructure.ai.LiteRtAnswerRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * How well a model on this device answers by looking a made-up library up with tools (ADR-0034), so a change can be
 * compared with the same questions. Runs only where the model was downloaded in Settings, so CI skips it.
 *
 * Arguments: `model` = the catalog id (default gemma-4-e2b-it), tried with tools even when the catalog has them off;
 * `backend` = gpu (default) or cpu. Each question's result, how many tools it called and how long it took go to logcat
 * under the tag ToolAnswerEval.
 */
@RunWith(AndroidJUnit4::class)
class ToolAnswerEvalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val zone = ZoneId.of("Asia/Tokyo")

    /** One file of the made-up library: [seen] is what its picture shows, which search finds as an image's description would. */
    private class Entry(val id: String, val taken: String, val place: String, val seen: String, val memo: String? = null, val text: String? = null)

    private val library = listOf(
        Entry("hakodate-1", "2025-07-20T20:10", "函館市", "港の上の花火", memo = "函館の花火大会"),
        Entry("hakodate-2", "2025-07-20T20:30", "函館市", "夜空の花火"),
        Entry("naha-1", "2025-08-10T11:00", "那覇市", "青い海と砂浜"),
        Entry("naha-2", "2025-08-11T19:45", "那覇市", "浜辺の花火", memo = "那覇の花火"),
        Entry("tokyo-1", "2024-10-04T18:00", "東京都新宿区", "ろうそくの立ったケーキ", memo = "おばあちゃんの80歳の誕生日", text = "HAPPY BIRTHDAY"),
        Entry("tokyo-2", "2024-12-24T21:00", "東京都新宿区", "クリスマスツリー"),
        Entry("kyoto-1", "2025-01-01T10:00", "京都市", "神社の鳥居", text = "初詣"),
        Entry("kyoto-2", "2025-03-30T14:00", "京都市", "満開の桜"),
    )

    /** A question and what a right answer holds: each group needs one of its words; [cites] the files it must use. */
    private class Case(val question: String, val holds: List<List<String>>, val cites: Set<String> = emptySet())

    private val cases = listOf(
        Case("2025年の夏に行った場所は？", listOf(listOf("函館"), listOf("那覇"))),
        Case("花火の写真は何枚ある？", listOf(listOf("3", "三"))),
        Case("祖母の誕生日はいつ？", listOf(listOf("10月4日", "2024-10-04", "10/4")), cites = setOf("tokyo-1")),
        Case("誕生日のケーキには何と書いてあった？", listOf(listOf("HAPPY BIRTHDAY", "Happy Birthday")), cites = setOf("tokyo-1")),
    )

    private val items = library.map { TimelineItem(it.id, MediaKind.IMAGE, "eval://${it.id}", LocalDateTime.parse(it.taken).atZone(zone).toInstant().toEpochMilli()) }
    private fun item(id: String) = items.first { it.assetId == id }
    private fun file(id: String): Entry = library.first { it.id == id }

    private val texts = object : TextIndexStore {
        override suspend fun recordOcr(targetId: String, revisionDigest: String, text: String, engineRevision: String) = Unit

        // Any word of the query in what the picture shows, the memo or the text read in it.
        override suspend fun search(query: String, limit: Int) = library.mapNotNull { f ->
            val words = query.split(' ', '　').filter { it.isNotBlank() }
            val said = listOfNotNull(f.seen, f.memo, f.text).joinToString(" / ")
            TextMatch(f.id, null, said, fromMemo = f.memo != null || f.text == null).takeIf { words.any { it in said } }
        }.take(limit)

        override suspend fun textIn(assetId: String) = file(assetId).text
    }

    private val places = object : PlaceEvidenceStore {
        override suspend fun unnamedAreas(limit: Int) = emptyList<GeoPoint>()
        override suspend fun nameArea(area: GeoPoint, name: String) = Unit
        override suspend fun locatedTimes() = emptyList<TimedPoint>()
        override suspend fun unlocatedTimes() = emptyList<Pair<String, Long>>()
        override suspend fun replaceInferred(places: List<InferredPlace>) = Unit
        override suspend fun placeNames(includeInferred: Boolean) = library.map { it.place }.distinct()
        override suspend fun filesAt(names: Collection<String>, includeInferred: Boolean, limit: Int) =
            library.filter { it.place in names }.map { PlaceMatch(it.id, it.place, inferred = false) }.take(limit)
        override suspend fun placesOf(assetIds: Collection<String>) = assetIds.associateWith { PlaceMatch(it, file(it).place, inferred = false) }
        override suspend fun assetsAt(place: String, includeInferred: Boolean) = library.filter { it.place == place }.map { it.id }.toSet()
    }

    private val timeline = object : TimelineReader {
        override suspend fun count(query: TimelineQuery) = page(query, 0, Int.MAX_VALUE).size
        override suspend fun page(query: TimelineQuery, offset: Int, limit: Int) = items.filter {
            (query.takenFromMs == null || it.sortTimeMs >= query.takenFromMs!!) && (query.takenUntilMs == null || it.sortTimeMs < query.takenUntilMs!!) &&
                (query.place == null || file(it.assetId).place == query.place)
        }.sortedByDescending { it.sortTimeMs }.drop(offset).take(limit)
        override suspend fun indexOf(query: TimelineQuery, assetId: String) = null
        override suspend fun between(query: TimelineQuery, fromMs: Long, untilMs: Long) = emptyList<TimelineItem>()
        override suspend fun labels(query: TimelineQuery) = emptyList<TimelineLabel>()
        override fun changes() = emptyFlow<Unit>()
    }

    // No embedding model: search finds files by their words only.
    private val vectors = object : VectorSearchStore {
        override fun spaces() = flowOf(emptyList<EmbeddingSpace>())
        override suspend fun space(spaceId: String) = null
        override suspend fun setDefault(spaceId: String) = false
        override suspend fun markStale(spaceIds: List<String>) = Unit
        override suspend fun nearest(spaceId: String, query: FloatArray, limit: Int) = emptyList<VectorHit>()
        override suspend fun coverage(spaceId: String) = 0f
        override suspend fun vectorOf(spaceId: String, assetId: String) = null
    }

    /** What the file's picture shows, written on it, so a model that looks at it can read it. */
    private val images = object : IndexImageReader {
        override suspend fun read(contentUri: String) = picture(file(contentUri.removePrefix("eval://")))
        override suspend fun readFrame(contentUri: String, timestampMs: Long) = read(contentUri)
    }

    @Test
    fun answersTheMadeUpLibrary() = runBlocking {
        val id = args.getString("model", "gemma-4-e2b-it")
        val model = File(context.getExternalFilesDir(null), "models/$id.litertlm")
        if (!model.exists()) {
            Log.i(TAG, "no model at ${model.path}")
            return@runBlocking
        }
        val backend = if (args.getString("backend") == "cpu") AiBackend.CPU else AiBackend.GPU
        val ask = AskLibrary(
            installed = { it.takeIf { it == id }?.let { model.path } },
            settings = object : AnswerModelSettings {
                override val answerModel = MutableStateFlow<String?>(id)
                override suspend fun setAnswerModel(id: String) = Unit
            },
            runtime = LiteRtAnswerRuntime(context.cacheDir.path),
            images = images,
            io = Dispatchers.IO,
            scope = CoroutineScope(Dispatchers.Default),
            backend = { backend },
            catalog = ModelCatalog.ANSWER.map { if (it.id == id) it.copy(tools = true) else it },
        )
        var passed = 0
        for (case in cases) {
            val search = SearchMedia(
                SearchByMeaning(vectors, embedText = { floatArrayOf(1f) }, modelDigest = "eval"),
                SearchText(texts),
                MediaItems { ids, _, _ -> ids.map(::item) },
                MediaAccessCheck { it },
                SearchPlaces(places),
            )
            val tools = LibraryTools(search, timeline, places, images, zone = zone, text = texts)
            val start = SystemClock.elapsedRealtime()
            val result = ask.askWithTools(case.question, emptyList(), tools)
            val ms = SystemClock.elapsedRealtime() - start
            if (result !is AskResult.Answered) {
                Log.i(TAG, "FAIL ${case.question} in $ms ms: $result")
                continue
            }
            val cited = result.citations.map { it.hit.item.assetId }.toSet()
            val ok = case.holds.all { group -> group.any { it in result.text } } && cited.containsAll(case.cites)
            if (ok) passed++
            Log.i(TAG, "${if (ok) "PASS" else "FAIL"} ${case.question} in $ms ms, ${result.steps.size} calls (${result.steps.joinToString { "${it.tool} ${it.subject}" }}), cited $cited: ${result.text.replace('\n', ' ')}")
        }
        Log.i(TAG, "$id on $backend: $passed of ${cases.size} right")
        ask.release()
    }

    private fun picture(f: Entry): ByteArray {
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.DKGRAY)
            val paint = Paint().apply { color = Color.WHITE; textSize = 40f }
            drawText(f.seen, 24f, 240f, paint)
            f.text?.let { drawText(it, 24f, 320f, paint) }
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private companion object {
        const val TAG = "ToolAnswerEval"
    }
}
