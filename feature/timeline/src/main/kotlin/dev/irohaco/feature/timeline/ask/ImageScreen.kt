package dev.irohaco.feature.timeline.ask

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.AnswerChoices
import dev.irohaco.core.application.MakeImages
import dev.irohaco.core.contracts.EgressDeniedException
import dev.irohaco.core.designsystem.component.GridThumbnail
import dev.irohaco.core.designsystem.component.MediaThumbnail
import dev.irohaco.core.designsystem.component.remoteFailureText
import dev.irohaco.core.designsystem.icon.IrohacoIcons
import dev.irohaco.core.designsystem.preview.IrohacoPreviews
import dev.irohaco.core.designsystem.theme.IrohacoTheme
import dev.irohaco.core.designsystem.tokens.IrohacoSpacing
import dev.irohaco.feature.timeline.R
import dev.irohaco.core.designsystem.component.label
import dev.irohaco.feature.timeline.viewer.ModelPicker
import dev.irohaco.feature.timeline.viewer.QuestionBubble
import dev.irohaco.feature.timeline.viewer.Reply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One request: the words, and what came back; [saved] holds, by image, whether saving it worked. */
data class ImageTurn(val prompt: String, val result: MakeImages.Result? = null, val saved: Map<Int, Boolean> = emptyMap())

/**
 * Images made from words in the AI tab, or [start] changed from the viewer, with the remote model the user picked. A made
 * image can become what the next request changes, so a picture is changed step by step.
 */
class ImageViewModel(private val make: MakeImages, private val start: MakeImages.Source? = null) : ViewModel() {
    private val _turns = MutableStateFlow<List<ImageTurn>>(emptyList())
    val turns: StateFlow<List<ImageTurn>> = _turns.asStateFlow()
    private val _source = MutableStateFlow(start)
    val source: StateFlow<MakeImages.Source?> = _source.asStateFlow()
    private var making: Job? = null

    val models: StateFlow<AnswerChoices?> = make.choices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun choose(id: String) {
        viewModelScope.launch { make.choose(id) }
    }

    /** Sends [prompt]; a turn that failed or waited for consent is replaced rather than kept. */
    fun make(prompt: String) {
        if (prompt.isBlank()) return
        val kept = _turns.value.filter { it.result is MakeImages.Result.Made }
        _turns.value = kept + ImageTurn(prompt.trim())
        making?.cancel()
        making = viewModelScope.launch {
            val result = make.make(prompt, _source.value)
            _turns.update { it.dropLast(1) + it.last().copy(result = result) }
        }
    }

    /** Stops the request; the service may still finish it and bill for it. */
    fun stop() {
        making?.cancel()
        _turns.update { turns -> if (turns.lastOrNull()?.result == null) turns.dropLast(1) else turns }
    }

    fun clear() {
        making?.cancel()
        _turns.value = emptyList()
        _source.value = start
    }

    /** The next request changes this made image instead. */
    fun editFrom(turn: Int, image: Int) {
        val made = _turns.value.getOrNull(turn)?.result as? MakeImages.Result.Made ?: return
        _source.value = MakeImages.Source.Made(made.images[image])
    }

    /** Back to what the screen opened with: the viewer's photo, or nothing to change. */
    fun dropSource() {
        _source.value = start
    }

    fun save(turn: Int, image: Int) {
        val made = _turns.value.getOrNull(turn)?.result as? MakeImages.Result.Made ?: return
        viewModelScope.launch {
            val worked = try {
                make.save(made.images[image])
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            _turns.update { turns -> turns.mapIndexed { i, t -> if (i == turn) t.copy(saved = t.saved + (image to worked)) else t } }
        }
    }
}

/** Changing a photo, opened from the viewer: the same requests as the AI tab's images, with the photo sent along. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageScreen(viewModel: ImageViewModel, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.image_edit_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(IrohacoIcons.ArrowBack), stringResource(R.string.viewer_back)) } },
            )
        },
    ) { padding -> ImageContent(viewModel, onOpenSettings, Modifier.padding(padding).fillMaxSize()) }
}

@Composable
internal fun ImageContent(viewModel: ImageViewModel, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val turns by viewModel.turns.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val source by viewModel.source.collectAsStateWithLifecycle()
    ImageContent(
        turns = turns,
        models = models,
        source = source,
        onMake = viewModel::make,
        onStop = viewModel::stop,
        onChoose = viewModel::choose,
        onSave = viewModel::save,
        onEditFrom = viewModel::editFrom,
        onDropSource = viewModel::dropSource.takeIf { source is MakeImages.Source.Made },
        onOpenSettings = onOpenSettings,
        modifier = modifier,
    )
}

/** The requests as a chat: the words on the right, the images under them with a button that saves each to the library. */
@Composable
internal fun ImageContent(
    turns: List<ImageTurn>,
    models: AnswerChoices?,
    source: MakeImages.Source?,
    onMake: (String) -> Unit,
    onStop: () -> Unit,
    onChoose: (String) -> Unit,
    onSave: (turn: Int, image: Int) -> Unit,
    onEditFrom: (turn: Int, image: Int) -> Unit,
    /** Null when there is no made image to let go of. */
    onDropSource: (() -> Unit)?,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var prompt by rememberSaveable { mutableStateOf("") }
    val busy = turns.lastOrNull()?.result == null && turns.isNotEmpty()
    val send = {
        if (prompt.isNotBlank() && !busy) {
            onMake(prompt)
            prompt = ""
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(turns.size, turns.lastOrNull()?.result) { scroll.animateScrollTo(scroll.maxValue) }
    Column(modifier.fillMaxWidth().navigationBarsPadding().imePadding(), verticalArrangement = Arrangement.Bottom) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s),
            verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.m),
        ) {
            if (turns.isEmpty()) {
                Text(stringResource(if (source == null) R.string.image_intro else R.string.image_edit_intro), style = MaterialTheme.typography.bodyLarge)
            }
            turns.forEachIndexed { index, turn ->
                QuestionBubble(turn.prompt, Modifier.align(Alignment.End))
                Reply {
                    ImageReply(
                        turn,
                        onRetry = { onMake(turn.prompt) },
                        onSave = { onSave(index, it) },
                        onEditFrom = { onEditFrom(index, it) },
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
        Column(Modifier.padding(horizontal = IrohacoSpacing.l, vertical = IrohacoSpacing.s), verticalArrangement = Arrangement.spacedBy(IrohacoSpacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
                when (source) {
                    null -> Unit
                    is MakeImages.Source.Photo -> MediaThumbnail(
                        GridThumbnail(source.contentUri),
                        stringResource(R.string.image_source),
                        selected = false,
                        modifier = Modifier.size(48.dp),
                    )
                    is MakeImages.Source.Made -> MadeImage(source.bytes, Modifier.size(48.dp), ContentScale.Crop, stringResource(R.string.image_source_made))
                }
                if (onDropSource != null) {
                    IconButton(onClick = onDropSource) { Icon(painterResource(IrohacoIcons.Close), stringResource(R.string.image_source_drop)) }
                }
                if (models != null && models.all.isNotEmpty()) ModelPicker(models, onChoose, onEffort = {})
            }
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                placeholder = { Text(stringResource(if (source == null) R.string.image_hint else R.string.image_edit_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                maxLines = 4,
                shape = RoundedCornerShape(28.dp),
                trailingIcon = {
                    if (busy) {
                        IconButton(onClick = onStop) { Icon(painterResource(IrohacoIcons.Stop), stringResource(R.string.image_stop)) }
                    } else {
                        IconButton(onClick = send, enabled = prompt.isNotBlank()) { Icon(painterResource(IrohacoIcons.Send), stringResource(R.string.image_make)) }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ImageReply(turn: ImageTurn, onRetry: () -> Unit, onSave: (Int) -> Unit, onEditFrom: (Int) -> Unit, onOpenSettings: () -> Unit) {
    val body = MaterialTheme.typography.bodyMedium
    when (val result = turn.result) {
        null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IrohacoSpacing.s)) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.image_making), style = body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        MakeImages.Result.NoModel -> {
            Text(stringResource(R.string.image_no_model), style = body)
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.search_open_settings)) }
        }
        is MakeImages.Result.CannotEdit -> {
            Text(stringResource(R.string.image_cannot_edit, result.model), style = body)
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.search_open_settings)) }
        }
        is MakeImages.Result.NeedsConsent -> {
            val what = result.payloads.map { stringResource(it.label()) }.joinToString(" / ")
            Text(stringResource(R.string.image_consent, result.model, result.service, what), style = body)
            TextButton(onClick = { result.agree(); onRetry() }) { Text(stringResource(R.string.search_ask_consent_send)) }
        }
        is MakeImages.Result.Failed -> {
            Text(remoteFailureText(result.cause) ?: stringResource(R.string.image_failed), style = body)
            // A refusal is not retried until the user changes the grants (AC-009).
            if (result.cause is EgressDeniedException) {
                TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.search_open_settings)) }
            } else {
                TextButton(onClick = onRetry) { Text(stringResource(R.string.search_ask_retry)) }
            }
        }
        is MakeImages.Result.Made -> {
            result.images.forEachIndexed { i, bytes ->
                MadeImage(bytes, Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (turn.saved[i]) {
                        true -> Text(stringResource(R.string.image_saved), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        false -> TextButton(onClick = { onSave(i) }) { Text(stringResource(R.string.image_save_failed)) }
                        null -> TextButton(onClick = { onSave(i) }) {
                            Icon(painterResource(IrohacoIcons.Download), contentDescription = null)
                            Text(stringResource(R.string.image_save), modifier = Modifier.padding(start = IrohacoSpacing.s))
                        }
                    }
                    TextButton(onClick = { onEditFrom(i) }) {
                        Icon(painterResource(IrohacoIcons.Edit), contentDescription = null)
                        Text(stringResource(R.string.image_edit_this), modifier = Modifier.padding(start = IrohacoSpacing.s))
                    }
                }
            }
            result.text?.let { Text(it, style = body) }
            Text(stringResource(R.string.image_made_by, result.model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A made image, decoded once; one the app cannot read says so instead. */
@Composable
private fun MadeImage(
    bytes: ByteArray,
    modifier: Modifier,
    scale: ContentScale = ContentScale.FillWidth,
    description: String = stringResource(R.string.image_made),
) {
    val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    if (bitmap == null) {
        Text(stringResource(R.string.image_unreadable), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Image(bitmap, contentDescription = description, contentScale = scale, modifier = modifier.clip(RoundedCornerShape(12.dp)))
}

@IrohacoPreviews
@Composable
private fun ImageContentPreview() {
    IrohacoTheme(dynamicColor = false) {
        Surface {
            ImageContent(
                turns = listOf(
                    ImageTurn("A cat on a beach at sunset", MakeImages.Result.Made(emptyList(), "Here is your cat.", "GPT Image")),
                    ImageTurn("Make it a watercolor"),
                ),
                models = null,
                source = null,
                onMake = {},
                onStop = {},
                onChoose = {},
                onSave = { _, _ -> },
                onEditFrom = { _, _ -> },
                onDropSource = null,
                onOpenSettings = {},
            )
        }
    }
}
