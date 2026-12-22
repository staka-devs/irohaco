package dev.irohaco.core.application

import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.AnnotationStore
import dev.irohaco.core.contracts.CodeReader
import dev.irohaco.core.contracts.CollectionsStore
import dev.irohaco.core.contracts.MediaDetailsReader
import dev.irohaco.core.contracts.TextIndexStore
import dev.irohaco.core.domain.Detail
import dev.irohaco.core.domain.MediaDetailsResult
import kotlinx.coroutines.flow.first
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.IndexImageReader
import dev.irohaco.core.contracts.PlaceEvidenceStore
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.contracts.TimelineReader
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolResult
import dev.irohaco.core.domain.MediaKind
import java.time.Instant
import java.time.ZonedDateTime
import java.time.LocalDate
import java.time.ZoneId

/** One tool call as the screen lists it while the answer is written (ADR-0034); [count] is how many files it found. */
data class ToolStep(val tool: String, val subject: String, val count: Int?)

/**
 * The library as tools a model calls to answer (ADR-0034). Every tool only reads. Each file a result names gets a
 * number, kept for the whole question, that the answer cites as "[n]"; [seen] lists them in that order.
 * A remote model ([remote]) never gets when a file was taken, only counts by period it asked for.
 */
class LibraryTools(
    private val search: SearchMedia,
    private val timeline: TimelineReader,
    private val places: PlaceEvidenceStore?,
    private val images: IndexImageReader,
    /** Files in hidden folders and unchecked places, which search leaves out too. */
    private val hidden: suspend () -> Set<String> = { emptySet() },
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val files: MediaDetailsReader? = null,
    private val collections: CollectionsStore? = null,
    private val memos: AnnotationStore? = null,
    private val text: TextIndexStore? = null,
    /** Reads QR codes and barcodes in photos found before, on this device. */
    private val codes: CodeReader? = null,
    /** The device's clock, which words such as "yesterday" are read from. */
    private val now: () -> ZonedDateTime = { ZonedDateTime.now(zone) },
) {
    /** A result before it is checked against what may be sent: [render] writes it without [left]'s kinds and files. */
    class Output(val step: ToolStep, val payloads: Set<EgressPayload>, val assets: Set<String>, private val write: (Set<EgressPayload>, Set<String>) -> Pair<String, List<ByteArray>>) {
        fun render(callId: String, name: String, without: Set<EgressPayload> = emptySet(), blocked: Set<String> = emptySet()): ToolResult {
            val (text, pictures) = write(without, blocked)
            val notes = listOfNotNull(
                "memos were left out: the user has not allowed sending them".takeIf { EgressPayload.USER_ANNOTATIONS in without },
                "text read in photos was left out: the user has not allowed sending it".takeIf { EgressPayload.OCR_TEXT in without },
                "place names were left out: the user has not allowed sending them".takeIf { EgressPayload.PLACE_NAME in without },
                "images were left out: the user has not allowed sending them".takeIf { (EgressPayload.IMAGE_PIXELS in without || EgressPayload.VIDEO_FRAMES in without) && payloads.any { it == EgressPayload.IMAGE_PIXELS || it == EgressPayload.VIDEO_FRAMES } },
                "${blocked.size} files the user keeps from being sent were left out".takeIf { blocked.isNotEmpty() },
            )
            return ToolResult(callId, name, (notes.map { "($it)" } + text).joinToString("\n"), pictures)
        }
    }

    val seen = mutableListOf<SearchHit>()

    /** The period the model last asked to show on the map, from and until in ms; null until it calls [MAP]. */
    var map: Pair<Long, Long>? = null
        private set

    private fun number(hit: SearchHit): Int {
        val at = seen.indexOfFirst { it.item.assetId == hit.item.assetId && it.timestampMs == hit.timestampMs }
        return if (at >= 0) at + 1 else seen.also { it += hit }.size
    }

    val definitions = listOf(
        AgentTool(SEARCH, "Search the user's photos and videos. Returns how many match and up to `limit` of them, each as [n] with its place, memo and text read in it. Leave `words` out to list everything in the period or place. Never pass the user's question as `words`: split it into words, from and until, and place.", SCHEMA_SEARCH),
        AgentTool(PLACES, "Count the photos and videos by the place they were taken, with the first and last day at each place.", SCHEMA_FILTER),
        AgentTool(DATES, "Count the photos and videos by day, month or year.", SCHEMA_DATES),
        AgentTool(DETAILS, "Everything known about up to 4 files found before, by their numbers: place, tags, albums, the user's memos and the text read in them in full.", SCHEMA_LOOK),
        AgentTool(LOOK, "Look at up to 4 photos or video scenes found before, by their numbers.", SCHEMA_LOOK),
        AgentTool(WHEN, "Work out the days that words about time mean, such as \"yesterday\", \"last summer\" or \"3 days ago\", from today on the user's device. Use the days it returns as from and until.", SCHEMA_WHEN),
        AgentTool(MAP, "Show the user a map of where their photos and videos in a period were taken. It opens when you answer. Use it when the user asks where they went or were.", SCHEMA_MAP),
        AgentTool(SKILL, "Read a skill: how to answer a kind of question with these tools.", SCHEMA_SKILL),
    ) + listOfNotNull(
        codes?.let { AgentTool(CODES, "Read the QR codes and barcodes in up to 4 photos or video scenes found before, by their numbers: what each holds, such as a link.", SCHEMA_LOOK) },
    )

    suspend fun run(call: ToolCall, remote: Boolean): Output {
        val a = call.arguments
        return when (call.name) {
            SEARCH -> searchMedia(a, remote)
            PLACES -> summarizePlaces(a)
            DATES -> summarizeDates(a)
            DETAILS -> details(a, remote)
            LOOK -> lookAt(a)
            MAP -> showMap(a)
            WHEN -> workOutDates(a)
            SKILL -> readSkill(a)
            CODES -> readCodes(a)
            else -> Output(ToolStep(call.name, "", null), setOf(EgressPayload.QUERY_TEXT), emptySet()) { _, _ -> "There is no tool named ${call.name}." to emptyList() }
        }
    }

    private class Filter(val words: String?, val fromMs: Long?, val untilMs: Long?, val place: String?, val kind: MediaKind?)

    private fun filter(a: Map<String, Any?>): Filter {
        fun day(key: String) = (a[key] as? String)?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
        return Filter(
            words = (a["words"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            fromMs = day("from")?.atStartOfDay(zone)?.toInstant()?.toEpochMilli(),
            untilMs = day("until")?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli(),
            place = (a["place"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            kind = when (a["kind"]) {
                "photo" -> MediaKind.IMAGE
                "video" -> MediaKind.VIDEO
                else -> null
            },
        )
    }

    private fun subject(f: Filter) = listOfNotNull(f.words?.let { "“$it”" }, span(f), f.place).joinToString(" · ")

    private fun span(f: Filter): String? {
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val from = f.fromMs?.let(::day)
        val until = f.untilMs?.let { day(it).minusDays(1) }
        return when {
            from != null && until != null -> if (from == until) "$from" else "$from – $until"
            from != null -> "$from –"
            until != null -> "– $until"
            else -> null
        }
    }

    /** The files that match, best first: by meaning and text when there are words, else every one in the period and place. */
    private suspend fun matches(f: Filter): List<SearchHit> {
        val place = f.place?.let { search.placeNamed(it) ?: it }
        if (f.words != null) return likely(search(f.words, kind = f.kind, filters = SearchFilters(f.fromMs, f.untilMs, place = place)).hits)
        val hiddenNow = hidden()
        val query = TimelineQuery(kind = f.kind, takenFromMs = f.fromMs, takenUntilMs = f.untilMs, place = place)
        return timeline.page(query, 0, MAX_LISTED).filter { it.assetId !in hiddenNow }.map { SearchHit(it, null, emptySet(), null) }
    }

    private suspend fun searchMedia(a: Map<String, Any?>, remote: Boolean): Output {
        val f = filter(a)
        val all = matches(f)
        val shown = all.take(((a["limit"] as? Number)?.toInt() ?: 10).coerceIn(1, MAX_SHOWN))
        val named = places?.placesOf(shown.map { it.item.assetId }).orEmpty()
        val payloads = buildSet {
            add(EgressPayload.QUERY_TEXT)
            if (named.isNotEmpty()) add(EgressPayload.PLACE_NAME)
            if (shown.any { it.text != null && Evidence.MEMO in it.evidence }) add(EgressPayload.USER_ANNOTATIONS)
            if (shown.any { it.text != null && Evidence.TEXT in it.evidence && Evidence.MEMO !in it.evidence }) add(EgressPayload.OCR_TEXT)
        }
        return Output(ToolStep(SEARCH, subject(f), all.size), payloads, shown.map { it.item.assetId }.toSet()) { without, blocked ->
            val kept = shown.filter { it.item.assetId !in blocked }
            buildString {
                append(howMany(f, all.size)).append(if (kept.size < all.size) "; the first ${kept.size}:" else ":").append('\n')
                kept.forEach { hit ->
                    append('[').append(number(hit)).append("] ").append(if (hit.item.kind == MediaKind.VIDEO) "video" else "photo")
                    hit.timestampMs?.let { append(", scene at ${it / 1000} s") }
                    if (!remote) append(", taken ").append(Instant.ofEpochMilli(hit.item.sortTimeMs).atZone(zone).toLocalDate())
                    named[hit.item.assetId]?.takeIf { EgressPayload.PLACE_NAME !in without }?.let { append(if (it.inferred) ", place guessed: " else ", taken in ").append(it.placeName) }
                    val memo = hit.text.takeIf { Evidence.MEMO in hit.evidence && EgressPayload.USER_ANNOTATIONS !in without }
                    val read = hit.text.takeIf { Evidence.TEXT in hit.evidence && Evidence.MEMO !in hit.evidence && EgressPayload.OCR_TEXT !in without }
                    memo?.let { append(". User's memo: \"").append(it.take(EXCERPT)).append('"') }
                    read?.let { append(". Text read in it: \"").append(it.take(EXCERPT)).append('"') }
                    append('\n')
                }
            } to emptyList()
        }
    }

    /** Words find likely files, so only a search without words gives a number to tell the user as it is. */
    private fun howMany(f: Filter, n: Int) = when {
        f.words != null && n > 0 -> "$n files that may show \"${f.words}\", closest first; look at them before saying how many do"
        n >= MAX_LISTED -> "$n or more files"
        else -> "$n files"
    }

    private suspend fun summarizePlaces(a: Map<String, Any?>): Output {
        val f = filter(a)
        val all = matches(f)
        val named = places?.placesOf(all.map { it.item.assetId }).orEmpty()
        val payloads = setOfNotNull(EgressPayload.QUERY_TEXT, EgressPayload.PLACE_NAME.takeIf { named.isNotEmpty() })
        return Output(ToolStep(PLACES, subject(f), all.size), payloads, emptySet()) { without, _ ->
            if (EgressPayload.PLACE_NAME in without) return@Output "" to emptyList()
            val byPlace = all.mapNotNull { hit -> named[hit.item.assetId]?.let { it.placeName to hit.item.sortTimeMs } }.groupBy({ it.first }, { it.second })
            buildString {
                append("${howMany(f, all.size)}; ${byPlace.values.sumOf { it.size }} have a place.\n")
                byPlace.entries.sortedByDescending { it.value.size }.take(MAX_ROWS).forEach { (place, times) ->
                    append(place).append(": ").append(times.size).append(" files, ").append(date(times.min())).append(" to ").append(date(times.max())).append('\n')
                }
            } to emptyList()
        }
    }

    private suspend fun summarizeDates(a: Map<String, Any?>): Output {
        val f = filter(a)
        val all = matches(f)
        val unit = a["unit"] as? String ?: "month"
        return Output(ToolStep(DATES, subject(f), all.size), setOf(EgressPayload.QUERY_TEXT), emptySet()) { _, _ ->
            val counts = all.groupingBy {
                val day = date(it.item.sortTimeMs)
                when (unit) {
                    "day" -> day.toString()
                    "year" -> day.year.toString()
                    else -> day.toString().take(7)
                }
            }.eachCount().toSortedMap()
            buildString {
                append(howMany(f, all.size)).append(".\n")
                counts.entries.toList().takeLast(MAX_ROWS).forEach { (period, n) -> append(period).append(": ").append(n).append('\n') }
            } to emptyList()
        }
    }

    private fun picked(a: Map<String, Any?>) =
        (a["numbers"] as? List<*>).orEmpty().mapNotNull { (it as? Number)?.toInt() }.distinct().mapNotNull { n -> seen.getOrNull(n - 1)?.let { n to it } }.take(MAX_LOOK)

    private class Facts(val camera: String?, val tags: List<String>, val albums: List<String>, val memos: List<String>, val text: String?)

    /** The time taken and the camera come from the file, which only a model on the device gets, as with search_media. */
    private suspend fun details(a: Map<String, Any?>, remote: Boolean): Output {
        val picked = picked(a)
        val named = places?.placesOf(picked.map { it.second.item.assetId }).orEmpty()
        val facts = picked.associate { (n, hit) ->
            val item = hit.item
            val camera = if (remote) null else ((files?.read(item.contentUri, item.kind) as? MediaDetailsResult.Read)?.details?.camera as? Detail.Value)?.value
            n to Facts(
                camera = camera,
                tags = collections?.tagsOf(item.assetId)?.first().orEmpty().map { it.name },
                albums = collections?.albumsOf(item.assetId).orEmpty(),
                memos = memos?.annotations(item.assetId)?.first().orEmpty().map { it.current.text },
                text = text?.textIn(item.assetId),
            )
        }
        val payloads = buildSet {
            add(EgressPayload.QUERY_TEXT)
            if (named.isNotEmpty()) add(EgressPayload.PLACE_NAME)
            if (facts.values.any { it.tags.isNotEmpty() || it.albums.isNotEmpty() || it.memos.isNotEmpty() }) add(EgressPayload.USER_ANNOTATIONS)
            if (facts.values.any { it.text != null }) add(EgressPayload.OCR_TEXT)
        }
        return Output(ToolStep(DETAILS, picked.joinToString(" ") { "[${it.first}]" }, picked.size), payloads, picked.map { it.second.item.assetId }.toSet()) { without, blocked ->
            if (picked.isEmpty()) return@Output "No such numbers; search first." to emptyList()
            val users = EgressPayload.USER_ANNOTATIONS !in without
            buildString {
                picked.filter { it.second.item.assetId !in blocked }.forEach { (n, hit) ->
                    val f = facts.getValue(n)
                    append('[').append(n).append("] ").append(if (hit.item.kind == MediaKind.VIDEO) "video" else "photo").append('\n')
                    if (!remote) append("Taken: ").append(Instant.ofEpochMilli(hit.item.sortTimeMs).atZone(zone).toLocalDateTime()).append('\n')
                    named[hit.item.assetId]?.takeIf { EgressPayload.PLACE_NAME !in without }?.let { append(if (it.inferred) "Place guessed: " else "Place: ").append(it.placeName).append('\n') }
                    f.camera?.let { append("Camera: ").append(it).append('\n') }
                    if (users && f.tags.isNotEmpty()) append("Tags: ").append(f.tags.joinToString()).append('\n')
                    if (users && f.albums.isNotEmpty()) append("Albums: ").append(f.albums.joinToString()).append('\n')
                    if (users) f.memos.forEach { append("User's memo: \"").append(it.take(FULL)).append("\"\n") }
                    f.text?.takeIf { EgressPayload.OCR_TEXT !in without }?.let { append("Text read in it: \"").append(it.take(FULL)).append("\"\n") }
                }
            } to emptyList()
        }
    }

    private suspend fun lookAt(a: Map<String, Any?>): Output {
        val picked = picked(a)
        val payloads = buildSet {
            add(EgressPayload.QUERY_TEXT)
            if (picked.any { it.second.timestampMs == null }) add(EgressPayload.IMAGE_PIXELS)
            if (picked.any { it.second.timestampMs != null }) add(EgressPayload.VIDEO_FRAMES)
        }
        val pictures = picked.map { (n, hit) -> n to (hit.timestampMs?.let { images.readFrame(hit.item.contentUri, it) } ?: images.read(hit.item.contentUri)) }
        return Output(ToolStep(LOOK, picked.joinToString(" ") { "[${it.first}]" }, picked.size), payloads, picked.map { it.second.item.assetId }.toSet()) { without, blocked ->
            val frames = EgressPayload.VIDEO_FRAMES !in without
            val stills = EgressPayload.IMAGE_PIXELS !in without
            val kept = pictures.filter { (n, _) -> val hit = seen[n - 1]; hit.item.assetId !in blocked && if (hit.timestampMs != null) frames else stills }
            val text = if (picked.isEmpty()) "No such numbers; search first." else "The images, in this order: " + kept.joinToString(", ") { "[${it.first}]" }
            text to kept.map { it.second }
        }
    }

    private fun showMap(a: Map<String, Any?>): Output {
        val f = filter(a)
        val from = f.fromMs
        val until = f.untilMs
        val text = if (from != null && until != null) {
            map = from to until
            "The map of ${span(f)} opens for the user when you answer. Answer in words too."
        } else {
            "Give both from and until."
        }
        return Output(ToolStep(MAP, span(f).orEmpty(), null), setOf(EgressPayload.QUERY_TEXT), emptySet()) { _, _ -> text to emptyList() }
    }

    private fun workOutDates(a: Map<String, Any?>): Output {
        val words = (a["text"] as? String).orEmpty().trim()
        val today = now()
        val read = QueryReader.read(words, today)
        val from = read.fromMs
        val until = read.untilMs
        val text = if (from != null && until != null) {
            "from: ${date(from)}, until: ${date(until - 1)}"
        } else {
            "No days could be read from \"$words\". Today is ${today.toLocalDate()}."
        }
        return Output(ToolStep(WHEN, words, null), setOf(EgressPayload.QUERY_TEXT), emptySet()) { _, _ -> text to emptyList() }
    }

    private suspend fun readCodes(a: Map<String, Any?>): Output {
        val picked = picked(a)
        val reader = codes
        val found = picked.associate { (n, hit) ->
            n to reader?.read(hit.timestampMs?.let { images.readFrame(hit.item.contentUri, it) } ?: images.read(hit.item.contentUri)).orEmpty()
        }
        val payloads = if (found.values.any { it.isNotEmpty() }) setOf(EgressPayload.QUERY_TEXT, EgressPayload.OCR_TEXT) else setOf(EgressPayload.QUERY_TEXT)
        return Output(ToolStep(CODES, picked.joinToString(" ") { "[${it.first}]" }, picked.size), payloads, picked.map { it.second.item.assetId }.toSet()) { without, blocked ->
            if (picked.isEmpty()) return@Output "No such numbers; search first." to emptyList()
            buildString {
                picked.filter { it.second.item.assetId !in blocked }.forEach { (n, _) ->
                    val held = found.getValue(n)
                    append('[').append(n).append("] ")
                    when {
                        held.isEmpty() -> append("no code found")
                        EgressPayload.OCR_TEXT in without -> append(held.size).append(" codes, which may not be sent")
                        else -> held.forEach { append("\n\"").append(it.take(FULL)).append('"') }
                    }
                    append('\n')
                }
            }.trimEnd() to emptyList()
        }
    }

    private fun readSkill(a: Map<String, Any?>): Output {
        val name = (a["name"] as? String).orEmpty()
        val text = ANSWER_SKILLS.find { it.name == name }?.text ?: "There is no skill named \"$name\". The skills: ${ANSWER_SKILLS.joinToString { it.name }}."
        return Output(ToolStep(SKILL, name, null), setOf(EgressPayload.QUERY_TEXT), emptySet()) { _, _ -> text to emptyList() }
    }

    private fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    companion object {
        /**
         * The hits worth telling the model about. A search by meaning ranks every file, however unlike, and a small model
         * counts all it is given; so of those only the ones about as close as the closest stay, with all found by text or place.
         * shortcut: one margin, measured with the on-device model (matches within 0.03, others 0.05 and more below); set it per model if another one spreads differently.
         */
        internal fun likely(hits: List<SearchHit>): List<SearchHit> {
            val best = hits.flatMap { it.similarities.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.max() }
            return hits.filter { hit -> (hit.evidence - Evidence.MEANING).isNotEmpty() || hit.similarities.any { (space, value) -> value >= best.getValue(space) - LIKELY_MARGIN } }
        }

        private const val LIKELY_MARGIN = 0.04f

        const val SEARCH = "search_media"
        const val PLACES = "summarize_places"
        const val DATES = "summarize_dates"
        const val LOOK = "look_at"
        const val DETAILS = "get_details"
        const val MAP = "show_map"
        const val WHEN = "work_out_dates"
        const val SKILL = "read_skill"
        const val CODES = "read_codes"


        private const val MAX_SHOWN = 20
        private const val MAX_LOOK = 4
        private const val MAX_ROWS = 40
        private const val EXCERPT = 120

        /** shortcut: a memo or text longer than this is cut, to keep a small model's context; page through it if long texts matter. */
        private const val FULL = 2000

        /** shortcut: a period or place with more files counts only these, the newest; page through them if counts that large matter. */
        private const val MAX_LISTED = 2000

        private const val FILTER_PROPS = """
"words": {"type": "string", "description": "Only what the photos show, or words written in them or in the user's memos, as one to three short nouns, e.g. \"海 夕焼け\" or \"receipt\". No words about time or place (use from, until and place), and no words such as photo, picture or show"},
"from": {"type": "string", "description": "First day, YYYY-MM-DD. Only when the user said a time; take it from work_out_dates"},
"until": {"type": "string", "description": "Last day, YYYY-MM-DD. Only when the user said a time; take it from work_out_dates"},
"place": {"type": "string", "description": "A place name the user said, such as a city or prefecture. Not a kind of place such as 海 or 山: put that in words"},
"kind": {"type": "string", "enum": ["photo", "video", "any"]}"""

        private const val SCHEMA_SEARCH = """{"type": "object", "properties": {$FILTER_PROPS,
"limit": {"type": "integer", "description": "How many to list, up to 20"}}}"""

        private const val SCHEMA_FILTER = """{"type": "object", "properties": {$FILTER_PROPS}}"""

        private const val SCHEMA_DATES = """{"type": "object", "properties": {$FILTER_PROPS,
"unit": {"type": "string", "enum": ["day", "month", "year"]}}}"""

        private const val SCHEMA_MAP = """{"type": "object", "properties": {
"from": {"type": "string", "description": "First day, YYYY-MM-DD"},
"until": {"type": "string", "description": "Last day, YYYY-MM-DD"}}, "required": ["from", "until"]}"""

        private val SCHEMA_SKILL = """{"type": "object", "properties": {
"name": {"type": "string", "enum": [${ANSWER_SKILLS.joinToString { "\"${it.name}\"" }}]}}, "required": ["name"]}"""

        private const val SCHEMA_WHEN = """{"type": "object", "properties": {
"text": {"type": "string", "description": "The words about time, as the user said them, e.g. 去年の夏 or yesterday"}}, "required": ["text"]}"""

        private const val SCHEMA_LOOK = """{"type": "object", "properties": {"numbers": {"type": "array", "items": {"type": "integer"}, "description": "Numbers [n] from earlier results"}}, "required": ["numbers"]}"""
    }
}
