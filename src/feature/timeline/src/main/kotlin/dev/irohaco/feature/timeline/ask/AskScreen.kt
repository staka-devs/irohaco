package dev.irohaco.feature.timeline.ask

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.irohaco.core.application.AskHistory
import dev.irohaco.core.contracts.AskConversation
import dev.irohaco.core.designsystem.component.IrohacoBottomSheet
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import java.text.DateFormat
import java.util.Date
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.AnswerChoices
import dev.irohaco.core.application.AskLibrary
import dev.irohaco.core.application.AskResult
import dev.irohaco.core.application.ChatWithLibrary
import dev.irohaco.core.application.ModelLoad
import dev.irohaco.feature.timeline.viewer.ModelPicker
import androidx.compose.foundation.layout.Arrangement
import dev.irohaco.core.application.ReadQuery
import dev.irohaco.core.application.SearchHit
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.viewer.AskContent
import dev.irohaco.feature.timeline.viewer.AskTurn
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Free questions about the library, answered from the photos and scenes the AI finds for each (#202). */
class AskViewModel(
    private val chat: ChatWithLibrary,
    private val library: AskLibrary? = null,
    private val history: AskHistory? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _turns = MutableStateFlow<List<AskTurn>>(emptyList())
    val turns: StateFlow<List<AskTurn>> = _turns.asStateFlow()
    private var asking: Job? = null
    private val _maps = Channel<Pair<Long, Long>>(Channel.CONFLATED)

    /** The periods the model opened the map of (show_map), each opened once its answer is written. */
    val maps: Flow<Pair<Long, Long>> = _maps.receiveAsFlow()

    private val _conversation = MutableStateFlow<String?>(null)

    /** The conversation on screen, once its first turn is kept; null for a new one. */
    val conversation: StateFlow<String?> = _conversation.asStateFlow()

    /** The kept conversations, the last asked in first (#302). */
    val conversations: StateFlow<List<AskConversation>> =
        (history?.conversations() ?: flowOf(emptyList())).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun newConversation() {
        asking?.cancel()
        _turns.value = emptyList()
        _conversation.value = null
    }

    /** Starts a conversation from a search's results, as if they were asked for here, so the next question is about them. */
    fun askAbout(query: String, found: ChatWithLibrary.Found) {
        newConversation()
        _turns.value = listOf(AskTurn(query, found = found, answering = false))
        viewModelScope.launch { keep(_turns.value.last()) }
    }

    fun open(id: String) {
        val history = history ?: return
        asking?.cancel()
        viewModelScope.launch {
            _turns.value = history.open(id).map { AskTurn(it.question, answer = it.answer, found = it.found, answering = it.answer != null, read = it.read) }
            _conversation.value = id
        }
    }

    fun delete(id: String) {
        val history = history ?: return
        viewModelScope.launch {
            history.delete(id)
            if (id == _conversation.value) newConversation()
        }
    }

    /** Keeps a turn that has the photos it asked for or its answer; a failed one is asked again rather than kept. */
    private suspend fun keep(turn: AskTurn) {
        val history = history ?: return
        val answer = turn.answer as? AskResult.Answered
        if (turn.found == null && answer == null) return
        val id = _conversation.value ?: history.newConversationId().also { _conversation.value = it }
        history.keep(id, AskHistory.Turn(turn.question, turn.read, turn.found, answer))
    }

    /** Loads the model while the user types the first question; also loads it again after it failed. */
    fun warmUp() = chat.warmUp()

    /** Whether the device's model is loading, for the screen to say so and hold questions until it is ready. */
    val load: StateFlow<ModelLoad> = library?.load ?: MutableStateFlow(ModelLoad.READY)

    /** Stops the answer being written; what was written so far stays, and the turn is not kept. */
    fun stop() {
        asking?.cancel()
        _turns.update { turns ->
            val last = turns.lastOrNull()?.takeIf { it.answer == null && it.found == null } ?: return@update turns
            if (last.partial.isBlank()) turns.dropLast(1)
            else turns.dropLast(1) + last.copy(answer = AskResult.Answered(last.partial, known = true, citations = emptyList(), thought = last.thought, steps = last.steps), stopped = true)
        }
    }

    /** The models that can answer, switched above the question field. */
    val models: StateFlow<AnswerChoices?> =
        (library?.choices ?: flowOf(null)).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The thinking depth the next questions ask for; null for the model's own. */
    fun chooseEffort(value: String?) {
        library?.chooseEffort(value)
    }

    fun choose(id: String) {
        val library = library ?: return
        viewModelScope.launch {
            library.choose(id)
            library.warmUp()
        }
    }

    fun ask(question: String) {
        if (question.isBlank()) return
        // A failed turn is asked again rather than kept.
        val kept = _turns.value.filterNot { it.answer is AskResult.Failed || it.answer is AskResult.NeedsConsent }
        val earlier = kept.mapNotNull { turn -> (turn.answer as? AskResult.Answered)?.let { ChatWithLibrary.Turn(turn.question, it) } }
        val started = now()
        _turns.value = kept + AskTurn(question.trim(), answering = false)
        asking?.cancel()
        asking = viewModelScope.launch {
            val reading = chat.read(question, kept.lastOrNull()?.found)
            if (reading.show) {
                val found = chat.find(reading.read)
                _turns.update { it.dropLast(1) + it.last().copy(found = found, tookMs = now() - started) }
                keep(_turns.value.last())
                return@launch
            }
            _turns.update { it.dropLast(1) + it.last().copy(read = reading.read, answering = true) }
            val answer = chat.answer(question, reading.read, earlier) { so -> _turns.update { it.dropLast(1) + it.last().copy(partial = so.text, thought = so.thought, steps = so.steps) } }
            _turns.update { it.dropLast(1) + it.last().copy(answer = answer, partial = "", thought = "", steps = emptyList(), tookMs = now() - started) }
            (answer as? AskResult.Answered)?.map?.let { _maps.trySend(it) }
            keep(_turns.value.last())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskScreen(
    viewModel: AskViewModel,
    onOpen: (SearchHit) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: (() -> Unit)? = null,
    onShowPhotos: ((ReadQuery) -> Unit)? = null,
    onShowMap: ((fromMs: Long, untilMs: Long) -> Unit)? = null,
    /** Making images, switched with the chat at the top; null leaves the chat alone. */
    images: ImageViewModel? = null,
) {
    val turns by viewModel.turns.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val conversation by viewModel.conversation.collectAsStateWithLifecycle()
    val load by viewModel.load.collectAsStateWithLifecycle()
    var listing by rememberSaveable { mutableStateOf(false) }
    var making by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel) { viewModel.warmUp() }
    val showMap by rememberUpdatedState(onShowMap)
    LaunchedEffect(viewModel) { viewModel.maps.collect { (from, until) -> showMap?.invoke(from, until) } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (images == null) {
                        Text(stringResource(R.string.ask_title))
                    } else {
                        SingleChoiceSegmentedButtonRow {
                            listOf(Triple(R.string.ask_mode_chat, IrohacoIcons.Chat, false), Triple(R.string.ask_mode_image, IrohacoIcons.Photo, true)).forEachIndexed { i, (label, icon, image) ->
                                SegmentedButton(
                                    selected = making == image,
                                    onClick = { making = image },
                                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                                    icon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(SegmentedButtonDefaults.IconSize)) },
                                ) {
                                    // The row sizes by the narrowest wrap, one character in Japanese, which would eat the padding.
                                    Text(stringResource(label), modifier = Modifier.width(IntrinsicSize.Max))
                                }
                            }
                        }
                    }
                },
                // A tab of its own has no way back; null leaves the arrow out.
                navigationIcon = { onBack?.let { IconButton(onClick = it) { Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.viewer_back)) } } },
                actions = {
                    if (making && images != null) {
                        IconButton(onClick = images::clear) { Icon(painterResource(IrohacoIcons.Add), stringResource(R.string.image_new)) }
                    } else {
                        IconButton(onClick = viewModel::newConversation) { Icon(painterResource(IrohacoIcons.Add), stringResource(R.string.ask_new_conversation)) }
                        IconButton(onClick = { listing = true }) { Icon(painterResource(IrohacoIcons.History), stringResource(R.string.ask_conversations)) }
                    }
                },
            )
        },
    ) { padding ->
        if (making && images != null) {
            ImageContent(images, onOpenSettings, Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }
        if (listing) {
            IrohacoBottomSheet(onDismiss = { listing = false }) {
                ConversationList(
                    conversations = conversations,
                    current = conversation,
                    onNew = {
                        listing = false
                        viewModel.newConversation()
                    },
                    onOpen = {
                        listing = false
                        viewModel.open(it)
                    },
                    onDelete = viewModel::delete,
                )
            }
        }
        AskContent(
            turns = turns,
            hint = stringResource(R.string.ask_hint),
            onAsk = viewModel::ask,
            onOpen = onOpen,
            onOpenSettings = onOpenSettings,
            askingLabel = R.string.search_asking,
            caution = R.string.search_ask_caution,
            modifier = Modifier.padding(padding).fillMaxSize(),
            load = if (models?.all?.firstOrNull { it.id == models?.current }?.service != null) ModelLoad.READY else load,
            onRetryLoad = viewModel::warmUp,
            onStop = viewModel::stop,
            onShowPhotos = onShowPhotos,
            onShowMap = onShowMap,
            // The model in use sits over the field, by the thumb, as in the sheet.
            models = models,
            onChoose = viewModel::choose,
            onEffort = viewModel::chooseEffort,
            examples = listOf(stringResource(R.string.ask_example_find), stringResource(R.string.ask_example_question)),
        )
    }
}

/** The kept conversations, newest first, with a way to start a new one and to delete each (#302). */
@Composable
internal fun ConversationList(
    conversations: List<AskConversation>,
    current: String?,
    onNew: () -> Unit,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = IrohacoSpacing.m).padding(bottom = IrohacoSpacing.l)) {
        Text(
            stringResource(R.string.ask_conversations),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = IrohacoSpacing.m, vertical = IrohacoSpacing.s),
        )
        NavigationDrawerItem(
            icon = { Icon(painterResource(IrohacoIcons.Add), contentDescription = null) },
            label = { Text(stringResource(R.string.ask_new_conversation)) },
            selected = current == null,
            onClick = onNew,
        )
        if (conversations.isEmpty()) {
            Text(
                stringResource(R.string.ask_conversations_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(IrohacoSpacing.m),
            )
        }
        conversations.forEach { c ->
            NavigationDrawerItem(
                label = {
                    Column {
                        Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(format.format(Date(c.updatedAtMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                badge = {
                    IconButton(onClick = { onDelete(c.id) }) {
                        Icon(painterResource(IrohacoIcons.Delete), stringResource(R.string.ask_conversation_delete, c.title))
                    }
                },
                selected = c.id == current,
                onClick = { onOpen(c.id) },
            )
        }
    }
}

@IrohacoPreviews
@Composable
private fun ConversationListPreview() {
    IrohacoTheme {
        Surface {
            ConversationList(
                conversations = listOf(
                    AskConversation("a", "去年の夏はどこに行った？", 1_765_000_000_000),
                    AskConversation("b", "花火の写真を見せて", 1_764_000_000_000),
                    AskConversation("c", "猫の写真は何枚ある？とても長い質問の場合はここで切れて省略される", 1_763_000_000_000),
                ),
                current = "a",
                onNew = {},
                onOpen = {},
                onDelete = {},
            )
        }
    }
}
