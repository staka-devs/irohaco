package dev.irohaco.core.application

import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * [instruction] with what the device knows and the model does not: today's date, so "last year" is read from it and
 * not from when the model was trained, and the [language] the app is shown in, to answer in. Only the date and
 * weekday go out, not the time or the zone. A plan, which is JSON and not an answer, has no [language].
 */
fun systemPrompt(instruction: String, now: ZonedDateTime, language: Locale? = null): String = buildString {
    append(instruction)
    append("\nToday is ${now.toLocalDate()} (${now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}) on the user's device. ")
    append("Read dates such as \"last year\" or \"last summer\" from it, not from what you know.")
    if (language != null) append("\nAlways answer in ${languageName(language)}, even when the question or the tools are in another language.")
}

/** The language's name in English, which every model reads. */
internal fun languageName(language: Locale): String = language.getDisplayLanguage(Locale.ENGLISH)
