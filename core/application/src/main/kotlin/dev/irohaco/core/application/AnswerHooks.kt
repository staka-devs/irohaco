package dev.irohaco.core.application

import dev.irohaco.core.contracts.ToolResult
import java.lang.Character.UnicodeScript
import java.util.Locale

/**
 * Runs in the tool loop (AskLibrary) around the model's steps, to keep it on track where an instruction alone does
 * not: a small model forgets the instruction as the conversation grows.
 */
interface AnswerHook {
    /** [results] as the model will read them; [last] when no more tools may be called. */
    fun afterTools(results: List<ToolResult>, last: Boolean): List<ToolResult> = results

    /** What to ask the model for when its [answer] will not do, or null when it will. It is asked once. */
    fun checkAnswer(answer: String): String? = null
}

/** After the last call the model may make, tells it to answer. */
object LastCallHook : AnswerHook {
    override fun afterTools(results: List<ToolResult>, last: Boolean) =
        if (last) results.map { it.copy(text = it.text + "\n(No more tools can be called; answer now from what you have.)") } else results
}

/**
 * Keeps the answer in the app's [language]. Tool results are in English, and a model tends to go on in the language
 * it last read, so each batch of results ends with a reminder, and an answer not written in the language's letters
 * is asked for again.
 */
class LanguageHook(language: Locale) : AnswerHook {
    private val name = languageName(language)
    private val scripts = SCRIPTS[language.language]

    override fun afterTools(results: List<ToolResult>, last: Boolean) =
        results.mapIndexed { i, r -> if (i == results.lastIndex) r.copy(text = r.text + "\n(Answer the user in $name.)") else r }

    override fun checkAnswer(answer: String): String? {
        val scripts = scripts ?: return null
        val body = answer.substringAfter("ANSWER:").substringBefore("KNOWN:")
        return if (body.any { it.isLetter() && UnicodeScript.of(it.code) in scripts }) null else "Write your answer again in $name, in the same form."
    }

    private companion object {
        // shortcut: only languages not written in Latin letters are checked, as the others cannot be told from English by their letters.
        val SCRIPTS = mapOf(
            "ja" to setOf(UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HAN),
            "zh" to setOf(UnicodeScript.HAN),
            "ko" to setOf(UnicodeScript.HANGUL),
        )
    }
}
