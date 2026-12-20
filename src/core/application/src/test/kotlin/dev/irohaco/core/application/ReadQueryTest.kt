package dev.irohaco.core.application

import dev.irohaco.core.domain.MediaKind
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class ReadQueryTest {
    private val zone = ZoneId.of("Asia/Tokyo")

    // A Thursday in October.
    private val now = ZonedDateTime.of(2026, 10, 29, 12, 0, 0, 0, zone)

    private fun ms(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun read(query: String) = QueryReader.read(query, now)

    @Test
    fun `a Japanese sentence gives its dates, kind and the words left`() {
        assertEquals(ReadQuery("京都", ms(2025, 6, 1), ms(2025, 9, 1), MediaKind.VIDEO), read("去年の夏に京都で撮った動画"))
        assertEquals(ReadQuery("犬の散歩", ms(2026, 9, 1), ms(2026, 10, 1), MediaKind.IMAGE), read("先月の犬の散歩の写真"))
        assertEquals(ReadQuery("北海道", ms(2024, 12, 1), ms(2025, 3, 1)), read("2024年の冬の北海道"))
        assertEquals(ReadQuery("花火", ms(2026, 8, 1), ms(2026, 9, 1)), read("8月の花火"))
        assertEquals(ReadQuery("ケーキ", ms(2026, 10, 28), ms(2026, 10, 29)), read("昨日のケーキ"))
        assertEquals(ReadQuery("会議", ms(2026, 10, 19), ms(2026, 10, 26)), read("先週の会議"))
    }

    @Test
    fun `an English sentence gives its dates, kind and the words left`() {
        assertEquals(ReadQuery("Kyoto", ms(2026, 6, 1), ms(2026, 9, 1), MediaKind.VIDEO), read("videos from last summer in Kyoto"))
        assertEquals(ReadQuery("beach", ms(2025, 1, 1), ms(2026, 1, 1), MediaKind.IMAGE), read("photos of the beach last year"))
        assertEquals(ReadQuery("snow", ms(2026, 1, 1), ms(2026, 2, 1)), read("snow in January"))
    }

    @Test
    fun `a season not ended yet is last year's when said as last, and this year's when it began`() {
        val july = ZonedDateTime.of(2026, 7, 10, 12, 0, 0, 0, zone)
        assertEquals(ms(2025, 6, 1), QueryReader.read("last summer", july).fromMs)
        assertEquals(ms(2026, 6, 1), QueryReader.read("夏の海", july).fromMs)
        assertEquals(ms(2025, 12, 1), QueryReader.read("冬の海", july).fromMs)
    }

    @Test
    fun `the summer holiday is shorter than the summer, and the seasons turn round south of the equator`() {
        assertEquals(ReadQuery("海", ms(2025, 7, 20), ms(2025, 9, 1)), read("去年の夏休みの海"))
        assertEquals(ReadQuery("海", ms(2026, 7, 20), ms(2026, 9, 1)), read("夏休みの海"))
        assertEquals(ReadQuery("beach", ms(2025, 12, 1), ms(2026, 3, 1)), QueryReader.read("beach in summer", now, southern = true))
        assertEquals(ReadQuery("海", ms(2026, 6, 1), ms(2026, 9, 1)), QueryReader.read("冬の海", now, southern = true))
        assertEquals(ReadQuery("海", ms(2026, 6, 1), ms(2026, 9, 1)), QueryReader.read("夏の海", now, southern = false))
    }

    @Test
    fun `so many days, weeks, months or years ago is that day, week, month or whole year`() {
        assertEquals(ReadQuery("花火", ms(2026, 10, 26), ms(2026, 10, 27)), read("3日前の花火"))
        assertEquals(ReadQuery("花火", ms(2026, 10, 12), ms(2026, 10, 19)), read("2週間前の花火"))
        assertEquals(ReadQuery("花火", ms(2026, 7, 1), ms(2026, 8, 1)), read("3か月前の花火"))
        assertEquals(ReadQuery("花火", ms(2024, 1, 1), ms(2025, 1, 1)), read("2年前の花火"))
        assertEquals(ReadQuery("fireworks", ms(2026, 10, 26), ms(2026, 10, 27)), read("fireworks 3 days ago"))
    }

    @Test
    fun `numbers in kanji or English words count as digits do`() {
        assertEquals(ReadQuery("花火", ms(2026, 10, 26), ms(2026, 10, 27)), read("三日前の花火"))
        assertEquals(ReadQuery("花火", ms(2026, 10, 19), ms(2026, 10, 20)), read("十日前の花火"))
        assertEquals(ReadQuery("花火", ms(2026, 10, 12), ms(2026, 10, 19)), read("二週間前の花火"))
        assertEquals(ReadQuery("花火", ms(2026, 7, 1), ms(2026, 8, 1)), read("三ヶ月前の花火"))
        assertEquals(ReadQuery("雪", ms(2025, 12, 1), ms(2026, 1, 1)), read("十二月の雪"))
        assertEquals(ReadQuery("海", ms(2024, 6, 1), ms(2024, 9, 1)), read("二〇二四年の夏の海"))
        assertEquals(ReadQuery("海", ms(2024, 1, 1), ms(2025, 1, 1)), read("二千二十四年の海"))
        assertEquals(ReadQuery("fireworks", ms(2026, 10, 12), ms(2026, 10, 19)), read("fireworks two weeks ago"))
        assertEquals(ReadQuery("beach", ms(2025, 1, 1), ms(2026, 1, 1)), read("beach a year ago"))
        assertEquals(listOf(3, 10, 12, 20, 2024, 2024, 1999, 1, 1), listOf("三", "十", "十二", "二十", "二〇二四", "二千二十四", "千九百九十九", "a", "one").map(QueryReader::number))
        // A number that is not about time stays in the words.
        assertEquals(ReadQuery("三十年の歴史", null, null), read("三十年の歴史"))
        assertEquals(ReadQuery("一日中遊んだ", null, null), read("一日中遊んだ"))
    }

    @Test
    fun `words that only look like conditions stay words`() {
        assertEquals(ReadQuery("秋田の祭り"), read("秋田の祭り"))
        assertEquals(ReadQuery("春巻き"), read("春巻き"))
        assertEquals(ReadQuery("夕日"), read("夕日"))
    }

    @Test
    fun `asking to be shown is not searched for`() {
        assertEquals(ReadQuery("花火", ms(2025, 6, 1), ms(2025, 9, 1), MediaKind.IMAGE), read("去年の夏の花火の写真を見せて"))
        assertEquals(ReadQuery("花火", kind = MediaKind.IMAGE), read("花火の写真ある？"))
        assertEquals(ReadQuery("猫"), read("猫を探して"))
        assertEquals(ReadQuery("beach", kind = MediaKind.IMAGE), read("show me photos of the beach"))
    }

    @Test
    fun `a request for photos is told apart from a question about them`() {
        assertEquals(true, QueryReader.asksForMedia("去年の夏の花火の写真"))
        assertEquals(true, QueryReader.asksForMedia("花火を見せて"))
        assertEquals(true, QueryReader.asksForMedia("show me the beach"))
        assertEquals(false, QueryReader.asksForMedia("去年の夏はどこに行った？"))
        assertEquals(false, QueryReader.asksForMedia("花火の写真は何枚ある？"))
        assertEquals(false, QueryReader.asksForMedia("花火"))
    }

    @Test
    fun `a sentence of conditions only is searched by its words`() {
        val read = read("去年の動画")
        assertEquals("去年の動画", read.rest)
        assertEquals(false, read.hasWords)
        assertEquals(ReadQuery("一昨年の夏は？", ms(2024, 6, 1), ms(2024, 9, 1), hasWords = false), read("一昨年の夏は？"))
        assertEquals(ReadQuery("動画は？", kind = MediaKind.VIDEO, hasWords = false), read("動画は？"))
        assertEquals(MediaKind.VIDEO, read.kind)
        assertEquals(ms(2025, 1, 1), read.fromMs)
    }
}
