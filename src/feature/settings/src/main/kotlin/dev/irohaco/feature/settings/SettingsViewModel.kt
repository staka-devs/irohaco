package dev.irohaco.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.AiBackendChoice
import dev.irohaco.core.application.AskLibrary
import dev.irohaco.core.application.BrowseLibrary
import dev.irohaco.core.application.ManageEgress
import dev.irohaco.core.application.ManageModels
import dev.irohaco.core.application.RemoteAnswering
import dev.irohaco.core.application.RemoteEmbedding
import dev.irohaco.core.application.MakeImages
import dev.irohaco.core.application.ThemeColorSettings
import dev.irohaco.core.contracts.AiBackend
import dev.irohaco.core.contracts.EgressGrant
import dev.irohaco.core.contracts.KeySignIn
import dev.irohaco.core.contracts.EmbeddingModelSettings
import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.GpuCheck
import dev.irohaco.core.contracts.MapSettings
import dev.irohaco.core.contracts.ModelArtifact
import dev.irohaco.core.contracts.ModelMarks
import dev.irohaco.core.contracts.ModelInstallState
import dev.irohaco.core.contracts.ModelCapability
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.ListedModel
import dev.irohaco.core.contracts.ModelKind
import dev.irohaco.core.contracts.ModelOptions
import dev.irohaco.core.contracts.RemoteModel
import dev.irohaco.core.contracts.RemoteProtocol
import dev.irohaco.core.contracts.TaskType
import dev.irohaco.core.contracts.ShareLocationPolicy
import dev.irohaco.core.contracts.TimelineSettings
import dev.irohaco.core.contracts.SharingSettings
import dev.irohaco.core.domain.ThemeColor
import dev.irohaco.core.domain.ThemeContrast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The display, library, privacy and model settings; the index and the backup have their own view models. */
class SettingsViewModel(
    private val settings: ThemeColorSettings,
    private val sharing: SharingSettings,
    private val map: MapSettings,
    private val library: BrowseLibrary,
    private val models: ManageModels,
    /** Starts a model download that outlives this screen, so the file is checked even if the user leaves. */
    private val startDownload: (String) -> Unit,
    private val aiBackends: AiBackendChoice,
    /** The model that answers questions from search results (RAG-001); the user picks among those installed. */
    private val ask: AskLibrary,
    private val timeline: TimelineSettings,
    private val egress: ManageEgress,
    /** The remote model the next index uses; null for the model on this device (ADR-0032). */
    private val embeddingSettings: EmbeddingModelSettings,
    /** The colors and pictures the user gave the models' marks. */
    private val marks: ModelMarks,
    /** The remote models that make images, and the one in use. */
    private val images: MakeImages,
    /** OpenRouter's sign-in, which issues an API key in place of one the user copies. */
    private val keySignIn: KeySignIn,
) : ViewModel() {
    /** The models the app knows, and where each stands (M2-02). */
    val modelCatalog: List<ModelArtifact> = models.catalog

    val modelStates: StateFlow<Map<String, ModelInstallState>> = models.states

    private val _importResult = MutableStateFlow<ModelInstallState?>(null)

    /** What the last import ended in, for one line under the import button. */
    val importResult: StateFlow<ModelInstallState?> = _importResult

    fun downloadModel(id: String) = startDownload(id)

    fun pauseDownload(id: String) {
        models.pause(id)
    }

    fun cancelDownload(id: String) {
        viewModelScope.launch { models.cancel(id) }
    }

    fun importModel(uri: String) {
        viewModelScope.launch { _importResult.value = models.import(uri) }
    }

    fun deleteModel(id: String) {
        viewModelScope.launch { models.delete(id) }
    }

    /** The GPU or the CPU the user chose, null before they choose (#169). */
    val aiBackend: StateFlow<AiBackend?> = aiBackends.backend.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val gpuCheck: StateFlow<GpuCheck?> = aiBackends.gpuCheck.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectAiBackend(backend: AiBackend) {
        viewModelScope.launch { aiBackends.select(backend) }
    }

    val answerModels: List<ModelArtifact> = ask.catalog

    /** Remote models whose connection test found what answering needs (ADR-0032). */
    val remoteAnswerModels: StateFlow<List<RemoteModel>> = egress.models()
        .map { models -> models.filter { it.capabilities.containsAll(RemoteAnswering.NEEDED) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The answer model in use: the picked one while installed or registered, else the first installed one; null without any. */
    val answerModel: StateFlow<String?> = combine(ask.chosen, modelStates, remoteAnswerModels) { picked, states, remote ->
        val installed = answerModels.map { it.id }.filter { states[it] is ModelInstallState.Installed }
        picked?.takeIf { it in installed || remote.any { model -> model.profileId == it } } ?: installed.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setMarkColor(id: String, color: Long?) {
        viewModelScope.launch { marks.setColor(id, color) }
    }

    /** A picture the app cannot read is left off; the mark keeps its letter. */
    fun setMarkImage(id: String, uri: String?) {
        viewModelScope.launch { runCatching { marks.setImage(id, uri) } }
    }

    fun selectAnswerModel(id: String) {
        viewModelScope.launch {
            grantFor(RemoteRole.ANSWER, id)
            ask.choose(id)
        }
    }

    /** Remote models that can index photos and search them by text (ADR-0032). */
    val remoteEmbeddingModels: StateFlow<List<RemoteModel>> = egress.models()
        .map { models -> models.filter { RemoteEmbedding.usable(it) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The remote model the next index uses while it is registered; null for the model on this device. */
    val embeddingModel: StateFlow<String?> = combine(embeddingSettings.embeddingModel, remoteEmbeddingModels) { picked, remote ->
        picked?.takeIf { id -> remote.any { it.profileId == id } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectEmbeddingModel(id: String?) {
        viewModelScope.launch {
            id?.let { grantFor(RemoteRole.INDEX, it) }
            embeddingSettings.setEmbeddingModel(id)
        }
    }

    /** Remote models whose connection test made the sample picture. */
    val remoteImageModels: StateFlow<List<RemoteModel>> =
        images.models.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The model that makes images: the picked one while registered, else the first; null without any. */
    val imageModel: StateFlow<String?> = images.chosen.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectImageModel(id: String) {
        viewModelScope.launch {
            grantFor(RemoteRole.IMAGE, id)
            images.choose(id)
        }
    }

    /** Picking a remote model is the consent to send it what its job needs (ADR-0032); a model on the device needs none. */
    private suspend fun grantFor(role: RemoteRole, profileId: String) {
        val connectionId = egress.models().first().firstOrNull { it.profileId == profileId }?.connectionId ?: return
        role.tasks.forEach { task -> ManageEgress.offered.getValue(task).forEach { egress.set(EgressGrant(connectionId, task, it), true) } }
    }

    /**
     * Adds a remote model for [role] in one go: the connection when it is new, then the model's test, then
     * the model is put to use. A new connection is taken back when the test fails, so retrying adds no copies.
     */
    fun addRemoteModel(role: RemoteRole, connectionId: String?, newConnection: NewConnection?, modelId: String, displayName: String) {
        _modelTest.value = ModelTest.Running
        viewModelScope.launch {
            var created: String? = null
            _modelTest.value = try {
                val id = connectionId ?: egress.add(newConnection!!.protocol, newConnection.baseUrl, newConnection.apiKey, newConnection.name).also { created = it }
                val capabilities = egress.addModel(id, modelId, displayName)
                val model = egress.models().first().last { it.connectionId == id && it.modelId == modelId.trim() }
                val usable = when (role) {
                    RemoteRole.ANSWER -> capabilities.containsAll(RemoteAnswering.NEEDED)
                    RemoteRole.INDEX -> RemoteEmbedding.usable(model)
                    RemoteRole.IMAGE -> ModelCapability.OUTPUT_IMAGE in capabilities
                }
                if (usable) {
                    when (role) {
                        RemoteRole.ANSWER -> selectAnswerModel(model.profileId)
                        RemoteRole.INDEX -> selectEmbeddingModel(model.profileId)
                        RemoteRole.IMAGE -> selectImageModel(model.profileId)
                    }
                }
                ModelTest.Added(capabilities, usable)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                created?.let { egress.remove(it) }
                ModelTest.Failed(e)
            }
        }
    }

    /** Folders hidden from the Photos tab, by path, for the Library page (GAL-002). */
    val excludedFolders: StateFlow<List<FolderRef>> = library.excludedFolders()
        .map { folders -> folders.sortedWith(compareBy({ it.volumeId }, { it.relativePath })) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun showFolder(folder: FolderRef) {
        viewModelScope.launch { library.setExcluded(folder, false) }
    }

    val themeColor: StateFlow<ThemeColor> =
        settings.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeColor.Device)

    val contrast: StateFlow<ThemeContrast> =
        settings.observeContrast().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeContrast.DEVICE)

    /** What to do with a shared photo's GPS by default (PRD MET-003). */
    val shareLocationPolicy: StateFlow<ShareLocationPolicy> =
        sharing.shareLocationPolicy
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShareLocationPolicy.ASK)

    fun select(color: ThemeColor) {
        viewModelScope.launch { settings.set(color) }
    }

    fun selectContrast(contrast: ThemeContrast) {
        viewModelScope.launch { settings.setContrast(contrast) }
    }

    /** Whether the online map is allowed (ADR-0011); off, the map asks again before it next loads. */
    val mapAllowed: StateFlow<Boolean> = map.allowed.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setMapAllowed(allowed: Boolean) {
        viewModelScope.launch { map.setAllowed(allowed) }
    }

    /** Whether the timeline pins photos and videos that have a place. */
    val locationPin: StateFlow<Boolean> = timeline.locationPin.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setLocationPin(shown: Boolean) {
        viewModelScope.launch { timeline.setLocationPin(shown) }
    }

    /** The remote connections and what each may get (API-007); all off until the user turns one on. */
    val remoteConnections: StateFlow<List<RemoteConnection>> =
        egress.connections().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val egressGrants: StateFlow<Set<EgressGrant>> =
        egress.grants().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun setEgress(grant: EgressGrant, allowed: Boolean) {
        viewModelScope.launch { egress.set(grant, allowed) }
    }

    private val _connectionFailed = MutableStateFlow(false)

    /** The last connection could not be added, such as when the key could not be stored; the screen says so. */
    val connectionFailed: StateFlow<Boolean> = _connectionFailed

    fun addConnection(protocol: RemoteProtocol, baseUrl: String, apiKey: String) {
        viewModelScope.launch {
            try {
                egress.add(protocol, baseUrl, apiKey)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _connectionFailed.value = true
            }
        }
    }

    fun dismissConnectionFailed() {
        _connectionFailed.value = false
    }

    /** A blank [name] goes back to the suggested one. */
    fun renameConnection(id: String, name: String) {
        viewModelScope.launch { egress.rename(id, name) }
    }

    fun removeConnection(id: String) {
        viewModelScope.launch { egress.remove(id) }
    }

    /** The connection test while it runs, then what it found or why it failed; null when none was run. */
    private val _modelTest = MutableStateFlow<ModelTest?>(null)
    val modelTest: StateFlow<ModelTest?> = _modelTest

    sealed interface ModelTest {
        data object Running : ModelTest

        /** [usable] says whether the model can do the job it was added for. */
        data class Added(val capabilities: Set<ModelCapability>, val usable: Boolean = true) : ModelTest

        data class Failed(val cause: Throwable) : ModelTest
    }

    fun dismissModelTest() {
        _modelTest.value = null
    }

    fun removeModel(profileId: String) {
        viewModelScope.launch { egress.removeModel(profileId) }
    }

    fun setModelParameters(profileId: String, values: Map<String, String>) {
        viewModelScope.launch { egress.setParameters(profileId, values) }
    }

    /** models.dev being read for one model, then what it says; null until the user asks. */
    private val _optionsLookup = MutableStateFlow<OptionsLookup?>(null)
    val optionsLookup: StateFlow<OptionsLookup?> = _optionsLookup

    sealed interface OptionsLookup {
        data object Running : OptionsLookup

        /** [options] is null when the model is not listed. */
        data class Found(val options: ModelOptions?) : OptionsLookup

        data class Failed(val cause: Throwable) : OptionsLookup
    }

    fun lookUpOptions(model: RemoteModel) {
        _optionsLookup.value = OptionsLookup.Running
        viewModelScope.launch {
            _optionsLookup.value = try {
                OptionsLookup.Found(egress.options(model))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OptionsLookup.Failed(e)
            }
        }
    }

    fun dismissOptions() {
        _optionsLookup.value = null
    }

    /** The models offered while adding one for a job, read when the user asks; null until then. */
    private val _modelList = MutableStateFlow<ModelList?>(null)
    val modelList: StateFlow<ModelList?> = _modelList

    sealed interface ModelList {
        data object Running : ModelList

        data class Found(val models: List<ListedModel>) : ModelList

        data class Failed(val cause: Throwable) : ModelList
    }

    /** Lists [connectionId]'s models, or those of [newConnection] before it is added, keeping the ones [role] can use. */
    fun listModels(role: RemoteRole, connectionId: String?, newConnection: NewConnection?, endpoint: String?) {
        _modelList.value = ModelList.Running
        viewModelScope.launch {
            _modelList.value = try {
                val all = if (connectionId != null) egress.listModels(connectionId, endpoint)
                else egress.listModels(newConnection!!.protocol, newConnection.baseUrl, newConnection.apiKey, endpoint)
                ModelList.Found(all.filter { role.lists(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ModelList.Failed(e)
            }
        }
    }

    fun dismissModelList() {
        _modelList.value = null
    }

    /** Where the sign-in that issues a key stands: its page to open, the key, or a failure; null when none is under way. */
    sealed interface KeyIssue {
        data class Page(val url: String) : KeyIssue

        class Issued(val key: String) : KeyIssue

        data object Failed : KeyIssue
    }

    private val _keyIssue = MutableStateFlow<KeyIssue?>(null)
    val keyIssue: StateFlow<KeyIssue?> = _keyIssue

    fun issueKey() {
        viewModelScope.launch {
            _keyIssue.value = try {
                KeyIssue.Issued(keySignIn.signIn { _keyIssue.value = KeyIssue.Page(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KeyIssue.Failed
            }
        }
    }

    /** The page was opened or the key taken, so the screen does not act on it again. */
    fun keyIssueSeen() {
        _keyIssue.value = null
    }

    fun selectShareLocationPolicy(policy: ShareLocationPolicy) {
        viewModelScope.launch { sharing.setShareLocationPolicy(policy) }
    }
}

/**
 * Whether a listed model can do [this] job: answering needs a chat model that is not known to be blind, indexing a vector
 * model; an image format's list holds its image models, which lists call chat models or other kinds.
 */
internal fun RemoteRole.lists(model: ListedModel): Boolean = when (this) {
    RemoteRole.ANSWER -> model.kind != ModelKind.EMBEDDING && model.kind != ModelKind.OTHER && model.readsImages != false
    RemoteRole.INDEX -> model.kind == ModelKind.EMBEDDING || model.kind == null
    RemoteRole.IMAGE -> model.kind != ModelKind.EMBEDDING
}

/** What a remote model is added for; each job sends its own kinds of content (ManageEgress.offered). */
enum class RemoteRole(val tasks: List<TaskType>) {
    ANSWER(listOf(TaskType.RAG)),
    INDEX(listOf(TaskType.IMAGE_INDEX, TaskType.VIDEO_INDEX, TaskType.SEARCH_QUERY)),
    IMAGE(listOf(TaskType.IMAGE_GENERATE, TaskType.IMAGE_EDIT)),
}

/** A connection typed in while adding a model; the key goes straight to the Keystore. */
class NewConnection(val protocol: RemoteProtocol, val baseUrl: String, val apiKey: String, val name: String = "")
