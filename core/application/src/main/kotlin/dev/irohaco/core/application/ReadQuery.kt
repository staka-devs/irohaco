package dev.irohaco.core.application

import dev.irohaco.core.domain.MediaKind
import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * What a search sentence asks for besides its words: capture times in [fromMs, untilMs) and the kind (#203).
 * [hasWords] is false when the sentence names conditions only, and [rest] is then the sentence itself.
 */
/** [place] is a place the request names, apart from the words looked for by meaning; null when it names none. */
data class ReadQuery(
    val rest: String,
    val fromMs: Long? = null,
    val untilMs: Long? = null,
    val kind: MediaKind? = null,
    val hasWords: Boolean = true,
    val place: String? = null,
)

/**
 * Reads the dates and the kind out of a search sentence by fixed rules, so it works with no model on the
 * device (ARCHITECTURE §7.2): "去年の夏に京都で撮った動画" is videos from June to August last year, searched
 * for "京都". Place names stay in the words, where the place search finds them.
 */
object QueryReader {
    /** [southern]: the seasons are the other way round, as in the user's region by default. */
    fun read(query: String, now: ZonedDateTime, southern: Boolean = Locale.getDefault().country in SOUTHERN): ReadQuery {
        var text = Normalizer.normalize(query, Normalizer.Form.NFKC)
        fun take(regex: Regex): MatchResult? = regex.find(text)?.also { text = text.replaceRange(it.range, " ") }

        take(REQUEST_JA)
        val kind = KINDS.firstNotNullOfOrNull { (regex, kind) -> take(regex)?.let { kind } }
        val today = now.toLocalDate()
        val span: Pair<LocalDate, LocalDate>? = take(AGO)?.let { ago(it, today) } ?: RELATIVE.firstNotNullOfOrNull { (regex, span) -> take(regex)?.let { span(today) } } ?: run {
            val year = YEARS.firstNotNullOfOrNull { (regex, year) -> take(regex)?.let { year(today, it) } }
            val holiday = take(SUMMER_HOLIDAY_JA)
            val season = take(SEASON_JA)?.let { seasonStart(it.groupValues[1]) to false }
                ?: take(SEASON_EN)?.let { seasonStart(it.groupValues[2].lowercase()) to it.groupValues[1].isNotBlank() }
            val month = take(MONTH_JA)?.groupValues?.get(1)?.let(::number)?.takeIf { it in 1..12 }
                ?: take(MONTH_EN)?.let { MONTHS.indexOf(it.value.lowercase()) + 1 }
            when {
                holiday != null -> latest(today, year, endedOnly = false) { LocalDate.of(it, 7, 20) to LocalDate.of(it, 9, 1) }
                season != null -> {
                    val start = if (southern) (season.first + 5) % 12 + 1 else season.first
                    latest(today, year, endedOnly = season.second) { months(it, start, 3) }
                }
                month != null -> latest(today, year, endedOnly = false) { months(it, month, 1) }
                year != null -> LocalDate.of(year, 1, 1) to LocalDate.of(year + 1, 1, 1)
                else -> null
            }
        }
        val words = text.split(Regex("\\s+")).map { it.replace(EDGE_JA, "") }.filter { it.isNotEmpty() }
            .dropWhile { it.lowercase() in STOP_EN }.dropLastWhile { it.lowercase() in STOP_EN }
        val zone = now.zone
        return ReadQuery(
            // shortcut: a sentence of conditions only is still searched by its words; listing by conditions alone would need its own query.
            rest = words.joinToString(" ").ifEmpty { query.trim() },
            fromMs = span?.first?.atStartOfDay(zone)?.toInstant()?.toEpochMilli(),
            untilMs = span?.second?.atStartOfDay(zone)?.toInstant()?.toEpochMilli(),
            kind = kind,
            hasWords = words.isNotEmpty(),
        )
    }

    /**
     * Whether the sentence asks to see photos ("去年の夏の花火の写真", "花火を見せて") rather than asks about them
     * ("去年の夏はどこに行った？"): it names a kind or asks to be shown, and has no question word.
     */
    fun asksForMedia(query: String): Boolean {
        val text = Normalizer.normalize(query, Normalizer.Form.NFKC)
        return !isQuestion(text) && (REQUEST_JA.containsMatchIn(text) || SHOW_EN.containsMatchIn(text) || KINDS.any { it.first.containsMatchIn(text) })
    }

    /** Whether the sentence asks something with a question word (where, when, what...), to be answered in words. */
    fun isQuestion(query: String): Boolean = QUESTION.containsMatchIn(Normalizer.normalize(query, Normalizer.Form.NFKC))

    private fun months(year: Int, startMonth: Int, months: Long) = LocalDate.of(year, startMonth, 1).let { it to it.plusMonths(months) }

    /** The days [at] gives for [year], or else for the latest year whose days began (or ended) by [today]. */
    private fun latest(today: LocalDate, year: Int?, endedOnly: Boolean, at: (Int) -> Pair<LocalDate, LocalDate>): Pair<LocalDate, LocalDate> {
        if (year != null) return at(year)
        val thisYear = at(today.year)
        val ready = if (endedOnly) !thisYear.second.isAfter(today) else !thisYear.first.isAfter(today)
        return if (ready) thisYear else at(today.year - 1)
    }

    private fun seasonStart(name: String) = when (name) {
        "春", "spring" -> 3
        "夏", "summer" -> 6
        "秋", "autumn", "fall" -> 9
        else -> 12
    }

    private val KINDS = listOf(
        Regex("動画|ビデオ|ムービー|\\b(videos?|movies?|clips?)\\b", RegexOption.IGNORE_CASE) to MediaKind.VIDEO,
        Regex("写真|画像|\\b(photos?|pictures?|pics?)\\b", RegexOption.IGNORE_CASE) to MediaKind.IMAGE,
    )

    private fun day(n: Long): (LocalDate) -> Pair<LocalDate, LocalDate> = { today -> today.minusDays(n) to today.minusDays(n - 1) }

    private fun week(n: Long): (LocalDate) -> Pair<LocalDate, LocalDate> = { today ->
        today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(n).let { it to it.plusWeeks(1) }
    }

    private fun month(n: Long): (LocalDate) -> Pair<LocalDate, LocalDate> = { today -> today.withDayOfMonth(1).minusMonths(n).let { it to it.plusMonths(1) } }

    // A number in digits, in kanji (三, 十二, 二〇二四, 二千二十四) or as an English word (a, one to twelve).
    private const val KANJI_DIGITS = "〇一二三四五六七八九"
    private val KANJI_UNITS = mapOf('十' to 10, '百' to 100, '千' to 1000)
    private const val NUMBER_JA = "\\d+|[〇一二三四五六七八九十百千]+"
    private val NUMBERS_EN = listOf("a", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    private val NUMBER_EN = "\\d+|an|" + NUMBERS_EN.joinToString("|")

    /** [text] as a number, or null when it is none of the ways [NUMBER_JA] and [NUMBER_EN] write one. */
    internal fun number(text: String): Int? {
        text.toIntOrNull()?.let { return it }
        val word = text.lowercase()
        if (word == "an") return 1
        NUMBERS_EN.indexOf(word).takeIf { it >= 0 }?.let { return maxOf(it, 1) }
        if (text.isEmpty() || text.any { it !in KANJI_DIGITS && it !in KANJI_UNITS }) return null
        // 二〇二四 is written digit by digit; 二千二十四 with units, where a unit alone (十) counts once.
        if (text.none { it in KANJI_UNITS }) return text.fold(0) { n, c -> n * 10 + KANJI_DIGITS.indexOf(c) }
        var total = 0
        var digit: Int? = null
        for (c in text) {
            val unit = KANJI_UNITS[c]
            if (unit == null) {
                digit = KANJI_DIGITS.indexOf(c)
            } else {
                total += (digit ?: 1) * unit
                digit = null
            }
        }
        return total + (digit ?: 0)
    }

    private val AGO = Regex("($NUMBER_JA)\\s*(日|週間|週|か月|ヶ月|カ月|ケ月|年)前|\\b($NUMBER_EN)\\s+(day|week|month|year)s?\\s+ago\\b", RegexOption.IGNORE_CASE)

    /** "3日前" is that day, "2週間前" that week, "3か月前" that month and "2年前" that whole year. */
    private fun ago(m: MatchResult, today: LocalDate): Pair<LocalDate, LocalDate> {
        val n = number(m.groupValues[1].ifEmpty { m.groupValues[3] })?.toLong() ?: 0
        return when (m.groupValues[2].ifEmpty { m.groupValues[4].lowercase() }) {
            "日", "day" -> day(n)(today)
            "週間", "週", "week" -> week(n)(today)
            "年", "year" -> (today.year - n.toInt()).let { LocalDate.of(it, 1, 1) to LocalDate.of(it + 1, 1, 1) }
            else -> month(n)(today)
        }
    }

    private val RELATIVE = listOf(
        Regex("一昨日|おととい|\\bday before yesterday\\b", RegexOption.IGNORE_CASE) to day(2),
        Regex("昨日|\\byesterday\\b", RegexOption.IGNORE_CASE) to day(1),
        Regex("今日|\\btoday\\b", RegexOption.IGNORE_CASE) to day(0),
        Regex("先週|\\blast week\\b", RegexOption.IGNORE_CASE) to week(1),
        Regex("今週|\\bthis week\\b", RegexOption.IGNORE_CASE) to week(0),
        Regex("先月|\\blast month\\b", RegexOption.IGNORE_CASE) to month(1),
        Regex("今月|\\bthis month\\b", RegexOption.IGNORE_CASE) to month(0),
    )

    private val YEARS = listOf<Pair<Regex, (LocalDate, MatchResult) -> Int>>(
        Regex("一昨年|おととし") to { today, _ -> today.year - 2 },
        Regex("去年|昨年|\\blast year\\b", RegexOption.IGNORE_CASE) to { today, _ -> today.year - 1 },
        Regex("今年|\\bthis year\\b", RegexOption.IGNORE_CASE) to { today, _ -> today.year },
        Regex("((?:19|20)\\d{2})年|\\b((?:19|20)\\d{2})\\b") to { _, m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt() },
        // 二〇二四年 and 二千二十四年; only a year from 1900, so 三十年 stays words.
        Regex("([一二][〇一二三四五六七八九]{3}|(?:二千|千九百)[〇一二三四五六七八九十百]*)年") to { _, m -> number(m.groupValues[1]) ?: 0 },
    )

    // Japan's school summer holiday, which is shorter than the summer.
    private val SUMMER_HOLIDAY_JA = Regex("夏休み")

    // shortcut: regions that lie mostly south of the equator, by country code; a region split by it keeps the north's seasons.
    private val SOUTHERN = setOf("AR", "AU", "BO", "BR", "BW", "CL", "FJ", "LS", "MG", "MU", "MZ", "NA", "NZ", "PE", "PY", "SZ", "UY", "ZA", "ZM", "ZW")

    // A season word stands alone or before a particle, so 秋田 and 春巻き stay words.
    private val SEASON_JA = Regex("(春|夏|秋|冬)(?=の|に|は|休み|頃|ごろ|、|\\s|$)")
    private val SEASON_EN = Regex("\\b(last\\s+)?(spring|summer|autumn|fall|winter)\\b", RegexOption.IGNORE_CASE)
    private val MONTH_JA = Regex("(\\d{1,2}|[一二三四五六七八九十]{1,3})月")
    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    private val MONTH_EN = Regex("\\b(${MONTHS.filter { it != "may" }.joinToString("|")})\\b", RegexOption.IGNORE_CASE)

    // Asking to be shown, which is not part of what is searched for: 花火を見せて, 花火の写真ある？
    private val REQUEST_JA = Regex(
        "(?:を|が)?(?:見せて|みせて|探して|さがして|出して|だして|表示して|見たい|みたい)(?:ください|下さい|ほしい|欲しい|くれる|くれ|な)?[?!。]*" +
            "|(?:は|って)?(?:ある|あります|ありますか)[?!。]*$",
    )
    private val SHOW_EN = Regex("\\b(show|find)\\b", RegexOption.IGNORE_CASE)
    private val QUESTION = Regex("どこ|いつ|誰|だれ|何|なに|なん|どう|どんな|どれ|いくつ|\\b(where|when|who|what|how|which|why)\\b", RegexOption.IGNORE_CASE)

    // What joins the conditions to the words: 去年の, 夏に, 京都で撮った.
    private val EDGE_JA = Regex("^(?:の|に|で|から|頃|ごろ|、)+|(?:で撮った|で撮影した|に撮った|に撮影した|撮った|撮影した|の|に|で|から|頃|ごろ|、|は|って|[?!。])+$")
    private val STOP_EN = setOf("from", "in", "of", "on", "at", "during", "taken", "shot", "the", "my", "a", "an", "show", "find", "me", "all")
}
