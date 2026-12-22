package dev.irohaco.feature.timeline.viewer

import dev.irohaco.core.application.THINK_ON
import dev.irohaco.core.application.THINK_OFF
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import android.content.ClipData
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import dev.irohaco.core.application.ModelLoad
import androidx.compose.material3.IconButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import dev.irohaco.core.application.AnswerChoice
import dev.irohaco.core.application.AnswerChoices
import dev.irohaco.core.application.AskResult
import dev.irohaco.core.application.Basis
import dev.irohaco.core.application.ChatWithLibrary
import dev.irohaco.core.application.Citation
import dev.irohaco.core.application.QueryReader
import dev.irohaco.core.application.ReadQuery
import dev.irohaco.core.application.ToolStep
import dev.irohaco.core.application.LibraryTools
import java.time.ZonedDateTime
import dev.irohaco.core.application.SearchHit
import dev.irohaco.core.contracts.TimelineItem
import dev.irohaco.core.designsystem.component.IrohacoBottomSheet
import dev.irohaco.core.designsystem.component.ModelMark
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.core.domain.MediaKind
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.search.AnswerCard
import dev.irohaco.feature.timeline.search.boldMarked
import dev.irohaco.feature.timeline.search.FoundCard

/**
 * One question and its answer; [answer] is null while the model writes [partial]. A request for photos is
 * answered with [found], what the search found, instead. [answering] is false while it is not yet known
 * which, so the wait says the photos are being looked for rather than an answer written.
 */
data class AskTurn(
    val question: String,
    val answer: AskResult? = null,
    val partial: String = "",
    val found: ChatWithLibrary.Found? = null,
    val answering: Boolean = true,
    /** What the model thought so far, before [partial]. */
    val thought: String = "",
    /** The tools the model called so far (ADR-0034). */
    val steps: List<ToolStep> = emptyList(),
    /** The search the question was read as, for showing its photos; null before it is read. */
    val read: ReadQuery? = null,
    /** How long the reply took, from the question to its last word; null while it is written. */
    val tookMs: Long? = null,
    /** The user stopped the answer; [answer] holds what was written until then. */
    val stopped: Boolean = false,
)

/** Questions about the photo or scene on screen and the answers, one under another (#201). */
@Composable
internal fun AskSheet(
    turns: List<AskTurn>,
    isVideo: Boolean,
    models: AnswerChoices?,
    onChoose: (String) -> Unit,
    onAsk: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    onEffort: (String?) -> Unit = {},
) {
    IrohacoBottomSheet(onDismiss = onDismiss) {
        AskContent(
            turns = turns,
            hint = stringResource(if (isVideo) R.string.viewer_ask_hint_video else R.string.viewer_ask_hint),
            onAsk = onAsk,
            onOpen = { onDismiss() }, // the photo is open already
            onOpenSettings = onOpenSettings,
            askingLabel = R.string.viewer_asking,
            caution = R.string.viewer_ask_caution,
            models = models,
            onChoose = onChoose,
            onEffort = onEffort,
        )
    }
}

/**
 * The turns as a chat, the user's questions on the right and the AI's replies on the left, with the field for
 * the next question kept under them; also the "Ask AI" screen's body (#202).
 */
@Composable
internal fun AskContent(
    turns: List<AskTurn>,
    hint: String,
    onAsk: (String) -> Unit,
    onOpen: (SearchHit) -> Unit,
    onOpenSettings: () -> Unit,
    askingLabel: Int,
    caution: Int,
    modifier: Modifier = Modifier,
    models: AnswerChoices? = null,
    onChoose: (String) -> Unit = {},
    /** Sets how deeply the next questions are thought about; null for the model's own depth. */
    onEffort: (String?) -> Unit = {},
    /** Shows the photos searched with these conditions as a grid that can be narrowed further; null hides the button. */
    onShowPhotos: ((ReadQuery) -> Unit)? = null,
    /** Shows on the map where photos were taken in the period a question names; null hides the button. */
    onShowMap: ((fromMs: Long, untilMs: Long) -> Unit)? = null,
    /** Questions offered before the first one, sent as they are when tapped. */
    examples: List<String> = emptyList(),
    /** The device's model: while it loads, questions wait and the screen says why. */
    load: ModelLoad = ModelLoad.READY,
    onRetryLoad: () -> Unit = {},
    /** Stops the answer being written; null leaves the send button as it is while answering. */
    onStop: (() -> Unit)? = null,
) {
    var question by rememberSaveable { mutableStateOf("") }
    val busy = turns.lastOrNull()?.let { it.answer == null && it.found == null } == true
    val loading = load == ModelLoad.LOADING
    val send = {
        if (question.isNotBlank() && !busy && !loading) {
            onAsk(question)
            question = ""
        }
    }
    val scroll = rememberScrollState()
    // The newest message stays in view as it is asked and written, as in a chat.
    LaunchedEffect(turns.size, turns.lastOrNull()?.partial?.length, turns.lastOrNull()?.thought?.length, turns.lastOrNull()?.answer, turns.lastOrNull()?.found) {
        scroll.animateScrollTo(scroll.maxValue)
    }
    // Messages sit on the field when there are few, as in a chat; the sheet wraps them instead.
    Column(modifier.fillMaxWidth().navigationBarsPadding().imePadding(), verticalArrangement = Arrangement.Bottom) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s),
            verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
        ) {
            // The first load takes up to a minute: it is said in place of the examples, which cannot be asked yet.
            if (turns.isEmpty() && loading) LoadingPanel()
            else if (turns.isEmpty() && examples.isNotEmpty()) Examples(examples) { onAsk(it) }
            turns.forEach { turn ->
                QuestionBubble(turn.question, Modifier.align(Alignment.End))
                Reply {
                    val found = turn.found
                    if (found != null) {
                        FoundCard(found, onOpen, onShowAll = onShowPhotos?.let { show -> { show(found.read) } })
                        return@Reply
                    }
                    AnswerCard(
                        asking = turn.answer == null,
                        answer = turn.answer,
                        onAsk = { onAsk(turn.question) },
                        onOpen = onOpen,
                        onOpenSettings = onOpenSettings,
                        partial = turn.partial,
                        thought = turn.thought,
                        steps = turn.steps,
                        askingLabel = if (turn.answering) askingLabel else R.string.ask_finding,
                        caution = caution,
                    )
                    if (turn.tookMs != null) Took(turn)
                    if (turn.answer != null) {
                        val read = turn.read ?: QueryReader.read(turn.question, ZonedDateTime.now())
                        Row {
                            if (onShowPhotos != null) {
                                TextButton(onClick = { onShowPhotos(read) }) {
                                    Icon(painterResource(IrohacoIcons.Photo), contentDescription = null)
                                    Text(stringResource(R.string.ask_show_photos), modifier = Modifier.padding(start = IrohacoSpacing.s))
                                }
                            }
                            // "Where did I go last summer?" is best answered by the map of that summer.
                            // The period the model showed on the map, else the one the question names.
                            val shown = (turn.answer as? AskResult.Answered)?.map
                            val from = shown?.first ?: read.fromMs
                            val until = shown?.second ?: read.untilMs
                            if (onShowMap != null && from != null && until != null) {
                                TextButton(onClick = { onShowMap(from, until) }) {
                                    Icon(painterResource(IrohacoIcons.Map), contentDescription = null)
                                    Text(stringResource(R.string.ask_show_map), modifier = Modifier.padding(start = IrohacoSpacing.s))
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.xs)) {
            if (models != null && models.all.isNotEmpty()) ModelPicker(models, onChoose, onEffort, loading = loading)
            when {
                loading && turns.isNotEmpty() -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.ask_loading_short), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                load == ModelLoad.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ask_load_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetryLoad) { Text(stringResource(R.string.ask_load_retry)) }
                }
            }
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                placeholder = { Text(hint) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                maxLines = 4,
                shape = RoundedCornerShape(28.dp),
                trailingIcon = {
                    // While an answer is written, the same place stops it.
                    if (busy && onStop != null) {
                        IconButton(onClick = onStop) { Icon(painterResource(IrohacoIcons.Stop), stringResource(R.string.ask_stop)) }
                    } else {
                        IconButton(onClick = send, enabled = question.isNotBlank() && !busy && !loading) {
                            Icon(painterResource(IrohacoIcons.Send), stringResource(R.string.viewer_ask_send))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The user's question, on the right in its own color. */
@Composable
internal fun QuestionBubble(text: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 4.dp),
        modifier = modifier.padding(start = 48.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.m))
    }
}

/** The AI's reply, on the left beside its mark. */
@Composable
internal fun Reply(content: @Composable ColumnScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = CircleShape, modifier = Modifier.size(32.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(IrohacoIcons.SmartToy), contentDescription = null, modifier = Modifier.size(18.dp)) }
        }
        Column(Modifier.weight(1f), content = content)
    }
}

/** Said in place of the examples while the model loads for the first time. */
@Composable
private fun LoadingPanel() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
        modifier = Modifier.fillMaxWidth().padding(vertical = IrohacoSpacing.xl).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.ask_loading_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.ask_loading_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** How long the reply took, and a way to copy an answer's text. */
@Composable
private fun Took(turn: AskTurn) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val text = (turn.answer as? AskResult.Answered)?.let { boldMarked(it.text).text }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.ask_took, "%.1f".format((turn.tookMs ?: 0) / 1000.0)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (text != null) {
            IconButton(onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text))) } }) {
                Icon(painterResource(IrohacoIcons.Copy), stringResource(R.string.ask_copy), Modifier.size(18.dp))
            }
        }
    }
}

/** What can be asked, before the first question. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Examples(examples: List<String>, onAsk: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
        Text(stringResource(R.string.ask_intro), style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
            examples.forEach { example -> SuggestionChip(onClick = { onAsk(example) }, label = { Text(example) }) }
        }
    }
}

/**
 * Which model answers and how deeply it thinks, as chat apps have it: a button with the model in use opens a sheet of
 * the models, grouped by where they run, with the depths the chosen one takes under it. A depth is the service's own
 * effort value as its API names it, or, on the device, with or without thoughts; "Default" sends nothing, so the
 * model's own or the saved setting applies.
 */
@Composable
internal fun ModelPicker(models: AnswerChoices, onChoose: (String) -> Unit, onEffort: (String?) -> Unit, loading: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    val current = models.all.firstOrNull { it.id == models.current }
    // A pill, as on-device chat apps show the model in use; it spins while that model loads.
    TextButton(
        onClick = { open = true },
        contentPadding = PaddingValues(horizontal = IrohacoSpacing.m, vertical = 0.dp),
        colors = ButtonDefaults.textButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.heightIn(min = 32.dp),
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else current?.let { ModelMark(it.name, it.id, service = it.service) }
        Text(
            current?.name ?: stringResource(R.string.ask_model_choose),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = IrohacoSpacing.s),
        )
        models.effort?.let { Text(effortLabel(it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = IrohacoSpacing.xs)) }
        Icon(painterResource(IrohacoIcons.ExpandMore), contentDescription = stringResource(R.string.ask_model_choose), modifier = Modifier.size(18.dp))
    }
    if (open) IrohacoBottomSheet(onDismiss = { open = false }) { ModelList(models, onChoose, onEffort) }
}

/** The models in the sheet, then the depths the chosen one takes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelList(models: AnswerChoices, onChoose: (String) -> Unit, onEffort: (String?) -> Unit) {
    val current = models.all.firstOrNull { it.id == models.current }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = IrohacoSpacing.m).padding(bottom = IrohacoSpacing.l)) {
            Text(
                stringResource(R.string.ask_model_section),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = IrohacoSpacing.m, vertical = IrohacoSpacing.s),
            )
            // The device's models first, then each service's, in the order they were added.
            models.all.groupBy { it.service }.entries.sortedBy { it.key != null }.forEach { (service, choices) ->
                MenuHeading(service, R.string.ask_model_on_device)
                choices.forEach { choice ->
                    val selected = choice.id == models.current
                    NavigationDrawerItem(
                        icon = { ModelMark(choice.name, choice.id, service = choice.service) },
                        label = { Text(choice.name) },
                        badge = if (selected) {
                            { Icon(painterResource(IrohacoIcons.Check), contentDescription = null) }
                        } else {
                            null
                        },
                        selected = selected,
                        onClick = { if (!selected) onChoose(choice.id) },
                    )
                }
            }
            current?.efforts?.takeIf { it.isNotEmpty() }?.let { efforts ->
                HorizontalDivider(Modifier.padding(vertical = IrohacoSpacing.s))
                MenuHeading(null, if (THINK_OFF in efforts) R.string.ask_thinking_section else R.string.ask_effort_section)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s),
                    modifier = Modifier.padding(horizontal = IrohacoSpacing.m),
                ) {
                    (listOf<String?>(null) + efforts).forEach { value ->
                        FilterChip(selected = value == models.effort, onClick = { onEffort(value) }, label = { Text(effortLabel(value)) })
                    }
                }
            }
        }
}

@IrohacoPreviews
@Composable
private fun ModelListPreview() {
    IrohacoTheme {
        Surface {
            ModelList(
                AnswerChoices(
                    listOf(
                        AnswerChoice("gemma", "Gemma 4 E4B", efforts = listOf(THINK_OFF, THINK_ON)),
                        AnswerChoice("lfm", "LFM3-VL 2B", efforts = listOf(THINK_OFF, THINK_ON)),
                        AnswerChoice("claude", "Claude Opus 5.5", "Anthropic", listOf("low", "medium", "high", "max")),
                        AnswerChoice("gpt", "GPT-6", "OpenAI", listOf("low", "medium", "high")),
                        AnswerChoice("gemini", "Gemini 3.5 Pro", "Google"),
                        AnswerChoice("local", "my-model", "my-server.example"),
                    ),
                    current = "claude",
                    effort = "high",
                ),
                onChoose = {},
                onEffort = {},
            )
        }
    }
}

/** A heading in the model sheet: [text] when given, else the string [fallback]. */
@Composable
private fun MenuHeading(text: String?, fallback: Int) {
    Text(
        text ?: stringResource(fallback),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = IrohacoSpacing.m, vertical = IrohacoSpacing.s),
    )
}

@Composable
private fun effortLabel(value: String?): String = when (value) {
    null -> stringResource(R.string.ask_effort_default)
    THINK_OFF -> stringResource(R.string.ask_effort_off)
    THINK_ON -> stringResource(R.string.ask_effort_on)
    else -> value
}

@IrohacoPreviews
@Composable
private fun AskContentPreview() {
    val photo = SearchHit(TimelineItem("p", MediaKind.IMAGE, "content://p", 0), null, emptySet(), null)
    IrohacoTheme(dynamicColor = false) {
        Surface {
            AskContent(
                turns = listOf(
                    AskTurn("What is this?", AskResult.Answered("A pier at dusk [1].", known = true, citations = listOf(Citation(photo, Basis.OBSERVED, 1))), tookMs = 3_200),
                    AskTurn("Where is it?", thought = "A pier and boats, so a harbour. The sign is too small to read."),
                    AskTurn(
                        "Where did I go last summer?",
                        steps = listOf(ToolStep(LibraryTools.PLACES, "2025-07-01 – 2025-08-31", 214), ToolStep(LibraryTools.SEARCH, "“beach” · 2025-07-01 – 2025-08-31 · 沖縄県", 18), ToolStep(LibraryTools.LOOK, "[1] [2]", 2)),
                    ),
                    AskTurn("Fireworks last summer", found = ChatWithLibrary.Found(ReadQuery("fireworks", 1_750_000_000_000, 1_756_000_000_000, MediaKind.IMAGE), (1..4).map { photo.copy(item = photo.item.copy(assetId = "p$it")) })),
                ),
                hint = "Ask about this photo",
                onAsk = {},
                onOpen = {},
                onOpenSettings = {},
                askingLabel = R.string.viewer_asking,
                caution = R.string.viewer_ask_caution,
                models = AnswerChoices(listOf(AnswerChoice("gemma", "Gemma 4 E2B"), AnswerChoice("claude", "Claude", "Anthropic", listOf("low", "high"))), "claude", "high"),
                onStop = {},
            )
        }
    }
}

@IrohacoPreviews
@Composable
private fun AskContentLoadingPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            AskContent(
                turns = emptyList(),
                hint = "Ask about your photos",
                onAsk = {},
                onOpen = {},
                onOpenSettings = {},
                askingLabel = R.string.search_asking,
                caution = R.string.search_ask_caution,
                examples = listOf("Fireworks last summer"),
                load = ModelLoad.LOADING,
                models = AnswerChoices(listOf(AnswerChoice("gemma", "Gemma 4 E2B")), "gemma"),
            )
        }
    }
}

@IrohacoPreviews
@Composable
private fun AskContentEmptyPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            AskContent(
                turns = emptyList(),
                hint = "Ask about your photos",
                onAsk = {},
                onOpen = {},
                onOpenSettings = {},
                askingLabel = R.string.search_asking,
                caution = R.string.search_ask_caution,
                examples = listOf("Fireworks last summer", "Where did I go last summer?"),
            )
        }
    }
}
