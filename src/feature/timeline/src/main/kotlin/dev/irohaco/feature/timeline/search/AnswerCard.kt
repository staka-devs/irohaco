package dev.irohaco.feature.timeline.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import coil3.video.videoFrameMillis
import dev.irohaco.core.application.AskResult
import dev.irohaco.core.application.LibraryTools
import dev.irohaco.core.application.ToolStep
import dev.irohaco.core.application.Basis
import dev.irohaco.core.application.ChatWithLibrary
import dev.irohaco.core.application.Citation
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import dev.irohaco.core.application.Evidence
import dev.irohaco.core.application.SearchHit
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.contracts.EgressPayload
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.designsystem.component.GridThumbnail
import dev.irohaco.core.designsystem.component.MediaThumbnail
import dev.irohaco.core.designsystem.component.label
import dev.irohaco.core.designsystem.component.remoteFailureText
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.formatDuration

/**
 * Asking about the search results (RAG-001〜003): the answer, and under it each photo or scene it rests on,
 * marked as seen in it, written in the user's memo, or guessed. Tapping one opens it at its scene.
 */
@Composable
internal fun AnswerCard(
    asking: Boolean,
    answer: AskResult?,
    onAsk: () -> Unit,
    onOpen: (SearchHit) -> Unit,
    onOpenSettings: () -> Unit,
    /** The answer so far while the model writes it. */
    partial: String = "",
    /** What the model thought so far, shown faint and small until the answer starts. */
    thought: String = "",
    /** The tools the model called so far, one line each (ADR-0034). */
    steps: List<ToolStep> = emptyList(),
    /** What the card says while the model has not written yet, and the caution under an answer. */
    askingLabel: Int = R.string.search_asking,
    caution: Int = R.string.search_ask_caution,
) {
    if (answer == null && !asking) {
        OutlinedButton(onClick = onAsk) { Text(stringResource(R.string.search_ask)) }
        return
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(IrohacoSpacing.l), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
            when (answer) {
                null -> {
                    if (steps.isNotEmpty()) Steps(steps.takeLast(STEPS_SHOWN))
                    if (partial.isEmpty()) {
                        Text(stringResource(if (thought.isEmpty()) askingLabel else R.string.ask_thinking), style = MaterialTheme.typography.bodyMedium)
                        // The latest lines only, so the card does not grow with every thought.
                        if (thought.isNotEmpty()) Thought(thought.takeLast(THOUGHT_SHOWN), maxLines = 6)
                    } else {
                        Text(boldMarked(partial), style = MaterialTheme.typography.bodyLarge)
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                AskResult.NoModel -> {
                    Text(stringResource(R.string.search_ask_no_model), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.search_open_settings)) }
                }
                AskResult.NothingFound -> Text(stringResource(R.string.search_ask_nothing), style = MaterialTheme.typography.bodyMedium)
                is AskResult.Failed -> {
                    // A remote model says why; a refusal is not retried until the user changes the grants (AC-009).
                    val reason = remoteFailureText(answer.cause)
                    Text(reason ?: stringResource(R.string.search_ask_failed), style = MaterialTheme.typography.bodyMedium)
                    if (answer.cause is EgressDeniedException) {
                        TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.search_open_settings)) }
                    } else {
                        TextButton(onClick = onAsk) { Text(stringResource(R.string.search_ask_retry)) }
                    }
                }
                is AskResult.NeedsConsent -> {
                    val what = answer.payloads.map { stringResource(it.label()) }.joinToString(" / ")
                    Text(stringResource(R.string.search_ask_consent, answer.model, answer.service, what), style = MaterialTheme.typography.bodyMedium)
                    TextButton(
                        onClick = {
                            answer.agree()
                            onAsk()
                        },
                    ) { Text(stringResource(R.string.search_ask_consent_send)) }
                }
                is AskResult.Answered -> {
                    if (answer.steps.isNotEmpty()) {
                        var open by rememberSaveable { mutableStateOf(false) }
                        TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(if (open) R.string.ask_steps_hide else R.string.ask_steps_show, answer.steps.size))
                        }
                        if (open) Steps(answer.steps)
                    }
                    if (answer.thought.isNotEmpty()) {
                        var open by rememberSaveable { mutableStateOf(false) }
                        TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(if (open) R.string.ask_thought_hide else R.string.ask_thought_show))
                        }
                        if (open) Thought(answer.thought)
                    }
                    Text(boldMarked(answer.text), style = MaterialTheme.typography.bodyLarge)
                    if (answer.citations.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
                            answer.citations.forEach { CitationCell(it, onOpen) }
                        }
                    }
                    Text(
                        stringResource(caution, answer.remoteModel ?: stringResource(R.string.ask_on_device_ai)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * A request for photos answered with what the search found: the conditions it was read as, then the first
 * photos in a grid. [onShowAll] opens them all on the search page, where the conditions can be changed.
 */
@Composable
internal fun FoundCard(found: ChatWithLibrary.Found, onOpen: (SearchHit) -> Unit, onShowAll: (() -> Unit)?) {
    val read = found.read
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(IrohacoSpacing.l), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
            Text(stringResource(if (found.hits.isEmpty()) R.string.ask_found_nothing else R.string.ask_found), style = MaterialTheme.typography.bodyLarge)
            // How the request was read, so a wrong reading shows at once; it is changed with the button below.
            val conditions = listOfNotNull(
                read.rest.takeIf { read.hasWords }?.let { stringResource(R.string.ask_found_words, it) },
                read.place?.substringBefore(", "),
                read.fromMs?.let { from -> read.untilMs?.let { until -> dateRangeLabel(from, until) } },
                read.kind?.let { stringResource(if (it == MediaKind.VIDEO) R.string.search_videos else R.string.search_photos) },
            )
            if (conditions.isNotEmpty()) {
                Text(conditions.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            found.hits.take(FOUND_SHOWN).chunked(FOUND_COLUMNS).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.xxs)) {
                    row.forEach { hit ->
                        MediaThumbnail(
                            model = hitModel(hit),
                            contentDescription = listOfNotNull(stringResource(hit.item.kindLabel()), hit.timestampMs?.let { stringResource(R.string.search_at, formatDuration(it)) }).joinToString(", "),
                            selected = false,
                            label = hit.timestampMs?.let { formatDuration(it) },
                            modifier = Modifier.weight(1f).aspectRatio(1f).clickable { onOpen(hit) },
                        )
                    }
                    // A short last row keeps the cells the same size as the full rows above it.
                    repeat(FOUND_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            // Also when nothing was found: changing the conditions is then what the user needs.
            if (onShowAll != null) {
                TextButton(onClick = onShowAll) { Text(stringResource(R.string.ask_found_all)) }
            }
        }
    }
}

private const val FOUND_COLUMNS = 3
private const val FOUND_SHOWN = 6

@Composable
private fun hitModel(hit: SearchHit): Any {
    val at = hit.timestampMs ?: return GridThumbnail(hit.item.contentUri)
    return ImageRequest.Builder(LocalContext.current).data(hit.item.contentUri).videoFrameMillis(at).build()
}

/** The tools the model called, one line each, as faint as its thoughts. */
@Composable
private fun Steps(steps: List<ToolStep>) {
    Column {
        steps.forEach { step ->
            val text = when (step.tool) {
                LibraryTools.SEARCH -> stringResource(R.string.ask_step_search, step.subject.ifEmpty { stringResource(R.string.ask_step_everything) }, step.count ?: 0)
                LibraryTools.PLACES -> stringResource(R.string.ask_step_places, step.subject.ifEmpty { stringResource(R.string.ask_step_everything) }, step.count ?: 0)
                LibraryTools.DATES -> stringResource(R.string.ask_step_dates, step.subject.ifEmpty { stringResource(R.string.ask_step_everything) }, step.count ?: 0)
                LibraryTools.LOOK -> stringResource(R.string.ask_step_look, step.subject)
                LibraryTools.DETAILS -> stringResource(R.string.ask_step_details, step.subject)
                LibraryTools.MAP -> stringResource(R.string.ask_step_map, step.subject)
                LibraryTools.WHEN -> stringResource(R.string.ask_step_when, step.subject)
                LibraryTools.CODES -> stringResource(R.string.ask_step_codes, step.subject)
                else -> step.tool
            }
            Thought(text, maxLines = 2)
        }
    }
}

/** Models write **bold** as Markdown; it is shown bold, without its marks. */
internal fun boldMarked(text: String): AnnotatedString = buildAnnotatedString {
    var at = 0
    BOLD.findAll(text).forEach { mark ->
        append(text, at, mark.range.first)
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(mark.groupValues[1]) }
        at = mark.range.last + 1
    }
    append(text, at, text.length)
}

private val BOLD = Regex("""\*\*(\S(?:.*?\S)?)\*\*""")

/** The model's thoughts: faint and small, apart from the answer. */
@Composable
private fun Thought(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

private const val THOUGHT_SHOWN = 600
private const val STEPS_SHOWN = 4

@Composable
private fun CitationCell(citation: Citation, onOpen: (SearchHit) -> Unit) {
    val hit = citation.hit
    val at = hit.timestampMs
    val model = hitModel(hit)
    val basis = stringResource(citation.basis.label())
    val number = stringResource(R.string.search_source_number, citation.number)
    Column(Modifier.width(CELL), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.xxs)) {
        MediaThumbnail(
            model = model,
            contentDescription = listOfNotNull(stringResource(R.string.search_source_spoken, citation.number), stringResource(hit.item.kindLabel()), at?.let { stringResource(R.string.search_at, formatDuration(it)) }, basis).joinToString(", "),
            selected = false,
            label = at?.let { formatDuration(it) },
            modifier = Modifier.size(CELL).clickable { onOpen(hit) },
        )
        // A guess reads apart from what was seen or written (RAG-003): its own color and slanted.
        val guessed = citation.basis == Basis.INFERRED
        Text(
            "$number $basis",
            style = MaterialTheme.typography.labelSmall,
            fontStyle = if (guessed) FontStyle.Italic else FontStyle.Normal,
            color = if (guessed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

private val CELL = 72.dp

private fun Basis.label() = when (this) {
    Basis.OBSERVED -> R.string.search_basis_observed
    Basis.USER_STATED -> R.string.search_basis_user_stated
    Basis.INFERRED -> R.string.search_basis_inferred
}

@IrohacoPreviews
@Composable
private fun AnswerCardPreview() {
    val photo = SearchHit(TimelineItem("p", MediaKind.IMAGE, "content://p", 0), null, setOf(Evidence.MEANING), null)
    val memo = SearchHit(TimelineItem("m", MediaKind.IMAGE, "content://m", 0), null, setOf(Evidence.MEMO), "Grandma's birthday")
    val scene = SearchHit(TimelineItem("v", MediaKind.VIDEO, "content://v", 0), 72_000, setOf(Evidence.MEANING), null)
    IrohacoTheme(dynamicColor = false) {
        Surface {
            Column(Modifier.padding(IrohacoSpacing.l), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.l)) {
                AnswerCard(
                    asking = false,
                    answer = AskResult.Answered(
                        "It was Grandma's 80th birthday [2], at the harbour [1]. The cake was cut in the evening [3].",
                        thought = "The memo says Grandma's birthday; the photo shows a harbour.",
                        known = true,
                        citations = listOf(Citation(photo, Basis.OBSERVED, 1), Citation(memo, Basis.USER_STATED, 2), Citation(scene, Basis.INFERRED, 3)),
                    ),
                    onAsk = {}, onOpen = {}, onOpenSettings = {},
                )
                AnswerCard(asking = true, answer = null, onAsk = {}, onOpen = {}, onOpenSettings = {}, partial = "It was Grandma's 80th")
                AnswerCard(asking = false, answer = AskResult.NoModel, onAsk = {}, onOpen = {}, onOpenSettings = {})
                AnswerCard(
                    asking = false,
                    answer = AskResult.NeedsConsent("Claude", "Anthropic", setOf(EgressPayload.QUERY_TEXT, EgressPayload.IMAGE_PIXELS)) {},
                    onAsk = {},
                    onOpen = {},
                    onOpenSettings = {},
                )
                AnswerCard(asking = false, answer = null, onAsk = {}, onOpen = {}, onOpenSettings = {})
            }
        }
    }
}
