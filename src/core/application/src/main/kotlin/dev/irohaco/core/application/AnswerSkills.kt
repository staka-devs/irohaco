package dev.irohaco.core.application

/** How to answer one kind of question with the tools: [use] says when, [text] how. */
class Skill(val name: String, val use: String, val text: String)

/**
 * Know-how the model reads with [LibraryTools.SKILL] when a question needs it, so the instruction it always gets stays
 * short: a small model follows a short instruction better.
 */
val ANSWER_SKILLS = listOf(
    Skill(
        "dates", "the question has words for a time, such as yesterday, last summer or 3 days ago",
        "Call work_out_dates with the words for the time as the user said them, such as 去年の夏. Use the from and until " +
            "it returns in the other tools; do not work out days yourself. When it reads no days, search without dates.",
    ),
    Skill(
        "places", "the user asks where they went or were",
        "Call summarize_places for the period to see where the user was. Also call show_map with the same from and " +
            "until, so the user sees the places on a map.",
    ),
    Skill(
        "searching", "a search finds nothing useful, or what the photos show matters",
        "Search again with other words, in the other language, with wider dates or without the place. Call look_at " +
            "to see the photos when what they show matters, and get_details for memos and the text read in them in full.",
    ),
    Skill(
        "codes", "the user asks about a QR code or barcode in a photo, such as the link it holds",
        "Search for the photo with words for what the code was on, such as a ticket, poster or receipt, then call " +
            "read_codes with its numbers. Give what a code holds exactly as read; never guess a link.",
    ),
    Skill(
        "text", "the user asks what is written in a photo, such as a receipt, sign, document or screenshot",
        "Search with the words that would be written in it. A search shows part of the text read in each photo; call " +
            "get_details for all of it. Quote the text as it is written.",
    ),
    Skill(
        "counting", "the user asks how many or how often",
        "Call summarize_dates with the unit that fits, or summarize_places to count by place. Give the numbers they " +
            "return; do not count search results yourself, as a search shows only some of the files. With words, the tools " +
            "return files that may show them: call look_at on them and tell the user how many of those do.",
    ),
)
