package dev.irohaco.feature.timeline.ask

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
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
import dev.irohaco.core.application.ReadQuery
import dev.irohaco.core.application.SearchHit
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.feature.timeline.R
import dev.irohaco.feature.timeline.viewer.AskContent
import dev.irohaco.feature.timeline.viewer.AskTurn
import kotlinx.coroutines.Job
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
) : ViewModel() {
    private val _turns = MutableStateFlow<List<AskTurn>>(emptyList())
    val turns: StateFlow<List<AskTurn>> = _turns.asStateFlow()
    private var asking: Job? = null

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

    /** Loads the model while the user types the first question. */
    fun warmUp() = chat.warmUp()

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
        _turns.value = kept + AskTurn(question.trim(), answering = false)
        asking?.cancel()
        asking = viewModelScope.launch {
            val reading = chat.read(question, kept.lastOrNull()?.found)
            if (reading.show) {
                val found = chat.find(reading.read)
                _turns.update { it.dropLast(1) + it.last().copy(found = found) }
                keep(_turns.value.last())
                return@launch
            }
            _turns.update { it.dropLast(1) + it.last().copy(read = reading.read, answering = true) }
            val answer = chat.answer(question, reading.read, earlier) { so -> _turns.update { it.dropLast(1) + it.last().copy(partial = so.text, thought = so.thought, steps = so.steps) } }
            _turns.update { it.dropLast(1) + it.last().copy(answer = answer, partial = "", thought = "", steps = emptyList()) }
            keep(_turns.value.last())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskScreen(viewModel: AskViewModel, onOpen: (SearchHit) -> Unit, onOpenSettings: () -> Unit, onBack: () -> Unit, onShowPhotos: ((ReadQuery) -> Unit)? = null) {
    val turns by viewModel.turns.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val conversation by viewModel.conversation.collectAsStateWithLifecycle()
    var listing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel) { viewModel.warmUp() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ask_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.viewer_back)) } },
                actions = {
                    IconButton(onClick = viewModel::newConversation) { Icon(painterResource(IrohacoIcons.Add), stringResource(R.string.ask_new_conversation)) }
                    IconButton(onClick = { listing = true }) { Icon(painterResource(IrohacoIcons.History), stringResource(R.string.ask_conversations)) }
                },
            )
        },
    ) { padding ->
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
            models = models,
            onChoose = viewModel::choose,
            onEffort = viewModel::chooseEffort,
            onShowPhotos = onShowPhotos,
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
