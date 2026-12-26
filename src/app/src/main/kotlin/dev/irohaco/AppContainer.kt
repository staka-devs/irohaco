package dev.irohaco

import kotlinx.coroutines.runBlocking
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.DefaultDataSource
import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.OptIn
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import dev.irohaco.core.application.AiBackendChoice
import dev.irohaco.core.application.AiResourceManager
import dev.irohaco.core.application.AskHistory
import dev.irohaco.core.application.AskLibrary
import dev.irohaco.core.application.LibraryTools
import dev.irohaco.core.application.BrowseLibrary
import dev.irohaco.core.application.BrowseMap
import dev.irohaco.core.application.BrowseTrash
import dev.irohaco.core.application.EmbedMediaItem
import dev.irohaco.core.application.EmbedMemo
import dev.irohaco.core.application.GetLibraryAccess
import dev.irohaco.core.application.GetMediaDetails
import dev.irohaco.core.application.GetTimelinePage
import dev.irohaco.core.application.IndexChanges
import dev.irohaco.core.application.IndexJobs
import dev.irohaco.core.application.IndexLocations
import dev.irohaco.core.application.InferPlaces
import dev.irohaco.core.application.ManageAnnotations
import dev.irohaco.core.application.ManageCollections
import dev.irohaco.core.application.GrantedEgressPolicy
import dev.irohaco.core.application.ManageEgress
import dev.irohaco.core.application.RemoteAnswering
import dev.irohaco.core.application.RemoteEmbedding
import dev.irohaco.core.application.ExportBackup
import dev.irohaco.core.application.RestoreBackup
import dev.irohaco.core.database.RoomBackupStore
import dev.irohaco.core.database.RoomRestoreStore
import dev.irohaco.infrastructure.backup.EncryptedBackupArchive
import dev.irohaco.core.application.ImageSpaces
import dev.irohaco.core.application.ManageModels
import dev.irohaco.core.application.MakeImages
import dev.irohaco.core.contracts.ImageSaver
import dev.irohaco.core.application.MarkMedia
import dev.irohaco.core.application.EditMetadata
import dev.irohaco.core.application.WriteMetadataToFile
import dev.irohaco.core.application.NamePlaces
import dev.irohaco.core.application.OrganizeMedia
import dev.irohaco.core.application.PlanMediaIndex
import dev.irohaco.core.application.PrepareShare
import dev.irohaco.core.application.ReconcileIdentity
import dev.irohaco.core.application.SearchByMeaning
import dev.irohaco.core.application.SearchMedia
import dev.irohaco.core.application.SearchPlaces
import dev.irohaco.core.application.SearchText
import dev.irohaco.core.application.SyncMediaCatalog
import dev.irohaco.core.application.ThemeColorSettings
import dev.irohaco.core.contracts.AiBackend
import dev.irohaco.core.contracts.AiPriority
import dev.irohaco.core.contracts.EmbeddingModelSettings
import dev.irohaco.core.contracts.ModelMarks
import dev.irohaco.core.database.IrohacoDatabase
import dev.irohaco.core.database.IrohacoDatabaseFactory
import dev.irohaco.core.database.RoomAnnotationStore
import dev.irohaco.core.database.RoomCatalogStore
import dev.irohaco.core.database.RoomCloudAccountStore
import dev.irohaco.core.application.CloudAccounts
import dev.irohaco.core.application.CloudAwareMediaFiles
import dev.irohaco.core.application.CloudIndexImageReader
import dev.irohaco.core.application.ImportGooglePhotos
import dev.irohaco.core.application.CloudMedia
import dev.irohaco.core.application.ShownSources
import dev.irohaco.core.application.SyncCloudCatalog
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.infrastructure.cloud.HttpCloudLibrary
import dev.irohaco.infrastructure.cloud.HttpPhotosPicker
import dev.irohaco.infrastructure.cloud.OAuthCloudAuthenticator
import dev.irohaco.core.database.RoomCollectionsStore
import dev.irohaco.core.database.RoomEgressGrantStore
import dev.irohaco.infrastructure.remote.ModelsDev
import dev.irohaco.infrastructure.remote.RemoteAnswerSessions
import dev.irohaco.infrastructure.remote.ServiceModelLister
import dev.irohaco.infrastructure.remote.OpenRouterKeySignIn
import dev.irohaco.infrastructure.remote.RemoteCapabilityProbe
import dev.irohaco.infrastructure.remote.RemoteEmbeddingSessionFactory
import dev.irohaco.infrastructure.remote.RemoteImageSessionFactory
import dev.irohaco.core.database.RoomIdentityStore
import dev.irohaco.core.database.RoomMediaIndexStore
import dev.irohaco.core.database.RoomMediaPurge
import dev.irohaco.core.database.RoomIndexJobStore
import dev.irohaco.core.database.RoomLibraryReader
import dev.irohaco.core.database.RoomLocationStore
import dev.irohaco.core.application.LocationHistory
import dev.irohaco.core.contracts.FieldEdit
import dev.irohaco.infrastructure.media.AndroidLocationHistory
import dev.irohaco.core.database.RoomAskHistoryStore
import dev.irohaco.core.database.RoomMarksStore
import dev.irohaco.core.database.RoomMetadataEditStore
import dev.irohaco.core.database.RoomModelProfiles
import dev.irohaco.core.database.RoomTextIndexStore
import dev.irohaco.core.database.RoomTimelineReader
import dev.irohaco.core.database.RoomVectorSearchStore
import dev.irohaco.infrastructure.ai.AndroidResourcePolicy
import dev.irohaco.infrastructure.ai.AndroidModelStorage
import dev.irohaco.infrastructure.ai.HttpModelDownloader
import dev.irohaco.infrastructure.ai.LiteRtEmbeddingRuntime
import dev.irohaco.infrastructure.ai.MlKitCodeReader
import dev.irohaco.infrastructure.ai.MlKitTextRecognizer
import dev.irohaco.infrastructure.media.AndroidIndexImageReader
import dev.irohaco.infrastructure.media.AndroidMediaDetailsReader
import dev.irohaco.core.application.CloudUri
import dev.irohaco.ui.CloudImageFetcher
import dev.irohaco.infrastructure.media.AndroidMediaFiles
import dev.irohaco.infrastructure.media.AndroidMediaFormatProbe
import dev.irohaco.infrastructure.media.AndroidMediaAccessCheck
import dev.irohaco.infrastructure.media.AndroidMediaLibraryAccess
import dev.irohaco.infrastructure.media.AndroidPlaceNames
import dev.irohaco.infrastructure.media.AndroidMetadataFiles
import dev.irohaco.infrastructure.media.AndroidShareFiles
import dev.irohaco.infrastructure.media.AndroidTrashReader
import dev.irohaco.infrastructure.media.MediaStoreCatalogSource
import dev.irohaco.infrastructure.media.MediaStoreImageSaver
import dev.irohaco.infrastructure.preferences.DataStoreAiSettings
import dev.irohaco.infrastructure.preferences.DataStoreConnectionNames
import dev.irohaco.infrastructure.preferences.DataStoreModelParameters
import dev.irohaco.infrastructure.preferences.DataStoreModelMarks
import dev.irohaco.infrastructure.preferences.DataStoreAppearanceSettings
import dev.irohaco.infrastructure.preferences.DataStoreIndexSettings
import dev.irohaco.infrastructure.preferences.DataStoreLibrarySettings
import dev.irohaco.infrastructure.preferences.DataStoreMapSettings
import dev.irohaco.infrastructure.preferences.DataStoreSearchSettings
import dev.irohaco.infrastructure.preferences.DataStoreSharingSettings
import dev.irohaco.infrastructure.preferences.DataStoreTimelineSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/** Wires adapters to use cases (CONTRIBUTING §3.1: the app module is where dependencies are assembled). */
class AppContainer(context: Context, private val databaseName: String = IrohacoDatabaseFactory.NAME) {
    private val appContext = context.applicationContext

    /** Opens on first use; the caller must be off the main thread. */
    val database: IrohacoDatabase by lazy { IrohacoDatabaseFactory.open(appContext, databaseName) }

    private val libraryAccess by lazy { AndroidMediaLibraryAccess(appContext) }

    val getLibraryAccess by lazy { GetLibraryAccess(libraryAccess) }

    /** One DataStore per file for the whole process, as DataStore requires. */
    private val settingsStore by lazy { PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("settings") } }

    val themeColorSettings by lazy { ThemeColorSettings(DataStoreAppearanceSettings(settingsStore)) }

    val timelineSettings by lazy { DataStoreTimelineSettings(settingsStore) }
    val modelMarks: ModelMarks by lazy { DataStoreModelMarks(settingsStore) { appContext.contentResolver } }
    private val egressStore by lazy { RoomEgressGrantStore(database) }
    private val connectionNames by lazy { DataStoreConnectionNames(settingsStore) }
    private val modelParameters by lazy { DataStoreModelParameters(settingsStore) }
    private val modelsDev by lazy { ModelsDev() }
    private val credentials by lazy { KeystoreCredentials(appContext) }
    /**
     * Cloud accounts (ADR-0035); a service without a client ID in local.properties is left out, and so is Google
     * ドライブ on a device without Play services.
     */
    val cloudAccounts by lazy {
        CloudAccounts(
            RoomCloudAccountStore(database),
            OAuthCloudAuthenticator(
                mapOf(
                    CloudService.PCLOUD to BuildConfig.PCLOUD_CLIENT_ID,
                    CloudService.DROPBOX to BuildConfig.DROPBOX_CLIENT_ID,
                    CloudService.ONEDRIVE to BuildConfig.ONEDRIVE_CLIENT_ID,
                ),
                GoogleDriveAuthorization.tokens(appContext).takeIf { GoogleDriveAuthorization.available(appContext) },
            ),
            KeystoreCredentials(appContext, folder = "cloud-tokens"),
            { UUID.randomUUID().toString() },
        )
    }
    private val cloudLibrary by lazy { HttpCloudLibrary() }

    /** Brings the connected accounts' photos into the catalog with the device's (ADR-0035). */
    val syncCloudCatalog by lazy {
        SyncCloudCatalog(cloudAccounts, cloudLibrary, RoomCatalogStore(database), { UUID.randomUUID().toString() }, System::currentTimeMillis) { service, e ->
            Log.w("Irohaco", "$service listing failed: ${e.javaClass.simpleName} ${answered(e)}")
        }
    }

    /** Copies photos picked in Google フォト into the device's library (ADR-0035). */
    val importGooglePhotos by lazy {
        ImportGooglePhotos(HttpPhotosPicker(), AndroidMediaFiles(appContext), appContext.cacheDir, ::syncCatalog, System::currentTimeMillis)
    }

    /** Runs [importGooglePhotos] past the screen that started it, since the user leaves for Google フォト meanwhile. */
    fun importGooglePhotos(token: String, open: (String) -> Unit) {
        scope.launch { importGooglePhotos.invoke(token, open) }
    }

    /** Small copies and originals of cloud photos, for the screens and the index. */
    val cloudMedia by lazy { CloudMedia(cloudAccounts, cloudLibrary, System::currentTimeMillis) }
    private val indexImages by lazy { CloudIndexImageReader(AndroidIndexImageReader(appContext), cloudMedia) }

    val manageEgress by lazy {
        ManageEgress(egressStore, egressStore, credentials, { UUID.randomUUID().toString() }, egressStore, RemoteCapabilityProbe(), connectionNames, modelParameters, modelsDev, ServiceModelLister(modelsDev))
    }

    /** OpenRouter's sign-in, which issues the user an API key in place of one they copy. */
    val keySignIn by lazy { OpenRouterKeySignIn(CloudSignInActivity.KEY_ISSUED) }

    /** Remote models the user registered for questions, each request checked by the egress policy (API-007). */
    val remoteAnswering by lazy { RemoteAnswering(egressStore, credentials, RemoteAnswerSessions, GrantedEgressPolicy(egressStore), connectionNames, modelParameters, RemoteCapabilityProbe()) }

    /** Remote models the user registered to index and search photos with, each request checked first (API-007). */
    val remoteEmbedding by lazy { RemoteEmbedding(egressStore, credentials, RemoteEmbeddingSessionFactory, GrantedEgressPolicy(egressStore)) }

    /**
     * Images made or changed by the remote model the user picked, each request checked first (API-007). A photo to change
     * goes at 1,536 px, re-encoded; a saved image joins the library at once.
     */
    val makeImages by lazy {
        MakeImages(
            egressStore, credentials, RemoteImageSessionFactory, GrantedEgressPolicy(egressStore), DataStoreAiSettings(settingsStore),
            sources = CloudIndexImageReader(AndroidIndexImageReader(appContext, sidePx = 1536), cloudMedia),
            saver = ImageSaver { bytes -> MediaStoreImageSaver(appContext).save(bytes).also { scope.launch { syncCatalog() } } },
            names = connectionNames,
            parameters = modelParameters,
        )
    }

    /** The encrypted backup file, in a document the user picked (ADR-0010). */
    private val backupArchive by lazy {
        val resolver = appContext.contentResolver
        EncryptedBackupArchive(
            openOutput = { uri -> checkNotNull(resolver.openOutputStream(Uri.parse(uri), "wt")) { "Cannot write the backup" } },
            openInput = { uri -> checkNotNull(resolver.openInputStream(Uri.parse(uri))) { "Cannot read the backup" } },
            delete = { uri -> DocumentsContract.deleteDocument(resolver, Uri.parse(uri)) },
        )
    }

    val exportBackup by lazy { ExportBackup(RoomBackupStore(database), backupArchive, { UUID.randomUUID().toString() }, System::currentTimeMillis) }

    val restoreBackup by lazy { RestoreBackup(backupArchive, RoomRestoreStore(database), { UUID.randomUUID().toString() }, System::currentTimeMillis) }

    /** The remote model indexing uses now; null for the local model. */
    val embeddingModelSettings: EmbeddingModelSettings by lazy { DataStoreAiSettings(settingsStore) }

    /** The space the next index fills: the picked remote model's, or the local model's when none is picked or it is gone. */
    private suspend fun indexSpec() = embeddingModelSettings.embeddingModel.first()?.let { remoteEmbedding.spec(it) } ?: ImageSpaces.LOCAL

    /** The remote model a space was built with; null for the local model's. */
    private suspend fun spaceModel(spaceId: String) = vectorSearchStore.space(spaceId)?.let { remoteEmbedding.embedder(it.modelProfileId) }

    val sharingSettings by lazy { DataStoreSharingSettings(settingsStore) }

    val browseLibrary by lazy { BrowseLibrary(RoomLibraryReader(database), DataStoreLibrarySettings(settingsStore)) }

    /**
     * One player per open viewer; the viewer's ViewModel releases it. Decoder fallback retries with
     * another decoder when one fails to start. The emulator's goldfish H.264 decoder fails on CI's
     * software GPU, so emulator-only goldfish codecs go last; real devices have none.
     */
    @OptIn(UnstableApi::class)
    fun newVideoPlayer(): Player {
        val selector = MediaCodecSelector { mimeType, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling).sortedBy { it.name.startsWith("c2.goldfish.") }
        }
        val renderers = DefaultRenderersFactory(appContext).setMediaCodecSelector(selector).setEnableDecoderFallback(true)
        // A cloud video is read from the service's link, asked for again each time the player opens it (a seek, say).
        val sources = ResolvingDataSource.Factory(DefaultDataSource.Factory(appContext)) { spec ->
            if (spec.uri.scheme != CloudUri.SCHEME) {
                spec
            } else {
                val stream = runBlocking { cloudMedia.stream(spec.uri.toString()) }
                spec.withUri(Uri.parse(stream.url)).withAdditionalHeaders(stream.headers)
            }
        }
        return ExoPlayer.Builder(appContext, renderers).setMediaSourceFactory(DefaultMediaSourceFactory(sources)).build()
    }

    val mediaFormatProbe by lazy { AndroidMediaFormatProbe(appContext) }

    val getMediaDetails by lazy {
        GetMediaDetails(
            AndroidMediaDetailsReader(appContext) { uri ->
                val (volumeId, itemId) = CloudUri.parse(uri) ?: return@AndroidMediaDetailsReader null
                val row = database.catalogDao().cloudFile(volumeId, itemId) ?: return@AndroidMediaDetailsReader null
                AndroidMediaDetailsReader.CloudPhoto(row.name, row.folder, row.sizeBytes, row.mimeType) {
                    CloudImageFetcher.cached(uri, null, cloudMedia, appContext.cacheDir)
                }
            },
        )
    }

    val prepareShare by lazy { PrepareShare(AndroidMediaDetailsReader(appContext), AndroidShareFiles(appContext)) }

    val browseTrash by lazy { BrowseTrash(AndroidTrashReader(appContext), RoomMediaPurge(database)) }

    val mapSettings by lazy { DataStoreMapSettings(settingsStore) }

    val searchSettings by lazy { DataStoreSearchSettings(settingsStore) }

    private val locationStore by lazy { RoomLocationStore(database) }

    val browseMap by lazy { BrowseMap(locationStore, mapSettings, AndroidPlaceNames(appContext), ::hiddenMedia) }

    /** Reads the GPS of files not read yet; cancelling it (the app leaving the screen) pauses it (GAL-017). */
    suspend fun indexLocations() {
        try {
            withContext(Dispatchers.IO) {
                IndexLocations(locationStore, AndroidMediaDetailsReader(appContext))()
                // Then names for the points, with the map consent only, and guesses for the files without GPS (M2-13).
                NamePlaces(locationStore, AndroidPlaceNames(appContext), browseMap.allowed)()
                InferPlaces(locationStore)()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next resume carries on from where this stopped.
            Log.w("Irohaco", "Location indexing failed: ${e.javaClass.name}") // the message can hold a content URI or path
        }
    }

    val getTimelinePage by lazy { GetTimelinePage(RoomTimelineReader(database)) }

    val markMedia by lazy { MarkMedia(RoomMarksStore(database)) }

    /** The conversations of the Ask screen, kept to open again (#302). */
    val askHistory by lazy { AskHistory(RoomAskHistoryStore(database), RoomTimelineReader(database), { UUID.randomUUID().toString() }, System::currentTimeMillis) }

    private val metadataEdits by lazy { RoomMetadataEditStore(database) }

    val editMetadata by lazy { EditMetadata(metadataEdits) }

    val locationHistory by lazy {
        LocationHistory(locationStore, AndroidLocationHistory(appContext), { assetId, point -> editMetadata.setLocation(assetId, FieldEdit.Set(point)) })
    }

    val writeMetadataToFile by lazy { WriteMetadataToFile(metadataEdits, metadataEdits, AndroidMetadataFiles(appContext, cloud = cloudMedia)) }

    val manageCollections by lazy { ManageCollections(RoomCollectionsStore(database)) }

    val organizeMedia by lazy {
        OrganizeMedia(
            CloudAwareMediaFiles(
                AndroidMediaFiles(appContext),
                cloudMedia,
                name = { uri -> CloudUri.parse(uri)?.let { (volumeId, itemId) -> database.catalogDao().cloudFile(volumeId, itemId)?.name } },
                folders = { volumeId -> database.catalogDao().cloudFolders(volumeId) },
                changed = { syncCloudCatalog(force = true) },
            ),
        )
    }

    val syncMediaCatalog: SyncMediaCatalog by lazy {
        SyncMediaCatalog(
            source = MediaStoreCatalogSource(appContext),
            access = libraryAccess,
            store = RoomCatalogStore(database),
            newId = { UUID.randomUUID().toString() },
            now = System::currentTimeMillis,
        )
    }

    /** The asset of a photo another app hands over by its MediaStore id. */
    suspend fun assetOf(mediaStoreId: Long): String? = RoomCatalogStore(database).assetOf(mediaStoreId)

    /** Background work that outlives a screen, such as freeing the model when it sits unused. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Downloads, imports and checks model files (M2-02). */
    val manageModels by lazy {
        ManageModels(AndroidModelStorage(appContext), HttpModelDownloader(), RoomModelProfiles(database))
    }

    /** Starts or resumes a model download that keeps going after the screen that asked for it closes. */
    fun downloadModel(id: String) = ModelDownloadService.start(appContext, id)

    /** Shows installed models, and downloads a stopped process left part of as paused. */
    fun resumeModelDownloads() {
        scope.launch(Dispatchers.IO) {
            manageModels.refresh()
            // An app update can bring another model file: its old spaces show as needing a new index.
            searchByMeaning.retireOldSpaces()
        }
    }

    val indexSettings by lazy { DataStoreIndexSettings(settingsStore) }

    /** Indexes new and changed files by itself when the user turned it on (M2-12); the app is in front during a sync. */
    private val indexChanges by lazy {
        IndexChanges(planMediaIndex, indexJobs, searchByMeaning, indexSettings, { appContext.getSystemService(BatteryManager::class.java).isCharging }) { jobId ->
            try {
                IndexingService.start(appContext, jobId)
                true
            } catch (e: IllegalStateException) {
                false // ForegroundServiceStartNotAllowedException: the app went to the background meanwhile
            }
        }
    }

    private val aiLazy: Lazy<AiResourceManager> = lazy {
        AiResourceManager(
            locator = manageModels.embeddingLocator,
            runtime = LiteRtEmbeddingRuntime(appContext.cacheDir.path),
            io = Dispatchers.IO,
            scope = scope,
            backendFor = aiBackendChoice::resolve,
        )
    }

    /** The GPU or the CPU (#169); the GPU is tried in a separate process before the app loads the model on it. */
    val aiBackendChoice: AiBackendChoice by lazy {
        AiBackendChoice(DataStoreAiSettings(settingsStore), { GpuProbeService.gpuWorks(appContext, it) }) { aiResourceManager.release() }
    }

    /** The local model's one owner; it loads the model only when inference is first asked for (MOD-004). */
    val aiResourceManager by aiLazy

    private val mediaIndexStore by lazy { RoomMediaIndexStore(database) }

    val textIndexStore by lazy { RoomTextIndexStore(database) }

    /** Finds files by the text OCR read in them (M2-07); the search screen (M2-09) shows the matches. */
    val searchText by lazy { SearchText(textIndexStore) }

    /** The search screen: by meaning and by text, fused by rank (M2-09). */
    val searchMedia by lazy { SearchMedia(searchByMeaning, searchText, RoomTimelineReader(database), AndroidMediaAccessCheck(appContext, libraryAccess), SearchPlaces(locationStore), ::hiddenFromSearch) }

    /** Files in the folders hidden from the timeline; search and the map leave them out too (GAL-002). */
    private suspend fun hiddenMedia(): Set<String> = RoomTimelineReader(database).onlyIn(browseLibrary.excludedFolders().first())

    /** Search also leaves out the places unchecked in the Photos tab's side sheet (ADR-0035). */
    private suspend fun hiddenFromSearch(): Set<String> = hiddenMedia() + RoomTimelineReader(database).onlyFromHidden(shownSources.hidden.first())

    /** This device and the connected accounts, as the Photos tab's side sheet shows or hides them (ADR-0035). */
    val shownSources by lazy { ShownSources(DataStoreLibrarySettings(settingsStore), cloudAccounts) }

    private val vectorSearchStore by lazy { RoomVectorSearchStore(database) }

    /** Searches by meaning in one embedding space at a time (M2-08); the query runs before any indexing. */
    val searchByMeaning by lazy {
        SearchByMeaning(
            vectorSearchStore, embedText = { text -> aiResourceManager.withEmbedding(AiPriority.USER_SEARCH) { it.embedText(text) } },
            remote = remoteEmbedding, folders = indexSettings.indexFolders, place = shownSources.place,
        )
    }

    private val embedMemo by lazy {
        EmbedMemo(
            mediaIndexStore,
            searchByMeaning,
            embedText = { text -> aiResourceManager.withEmbedding(AiPriority.INTERACTIVE_EDIT) { it.embedText(text) } },
            newId = { UUID.randomUUID().toString() },
            now = System::currentTimeMillis,
            remote = remoteEmbedding,
        )
    }

    /** Search memos (M2-11); an edit re-embeds that memo only, after the screen has moved on. */
    val manageAnnotations by lazy {
        ManageAnnotations(RoomAnnotationStore(database), { UUID.randomUUID().toString() }, System::currentTimeMillis) { annotationId ->
            scope.launch(Dispatchers.IO) { embedMemo(annotationId) }
        }
    }

    /** Indexing jobs (M2-03); [IndexingService] runs them, one at a time. */
    val indexJobs by lazy {
        IndexJobs(
            store = RoomIndexJobStore(database),
            processor = EmbedMediaItem(
                mediaIndexStore,
                indexImages,
                MlKitTextRecognizer(),
                textIndexStore,
                embedText = { text -> aiResourceManager.withEmbedding(AiPriority.BACKGROUND_INDEX) { it.embedText(text) } },
                embed = { bytes -> aiResourceManager.withEmbedding(AiPriority.BACKGROUND_INDEX) { it.embedImage(bytes) } },
                remote = ::spaceModel,
            ),
            policy = AndroidResourcePolicy(appContext),
            newId = { UUID.randomUUID().toString() },
            now = System::currentTimeMillis,
        )
    }

    /** Plans an index of images and video frames the user asked for (M2-05, M2-06); the indexing screen (M2-04) starts the job. */
    val planMediaIndex by lazy { PlanMediaIndex(mediaIndexStore, indexJobs, { UUID.randomUUID().toString() }, System::currentTimeMillis, ::indexSpec) }

    private val askLazy: Lazy<AskLibrary> = lazy {
        AskLibrary(
            installed = manageModels::installed,
            settings = DataStoreAiSettings(settingsStore),
            runtime = AnswerService.Runtime(appContext),
            images = indexImages,
            io = Dispatchers.IO,
            scope = scope,
            // shortcut: the GPU check ran the embedding model, not the answer model; probe the answer model
            // in its own process too if a GPU driver turns out to crash on it alone.
            backend = {
                aiBackendChoice.backend.first() ?: if (aiBackendChoice.gpuCheck.first()?.works == true) AiBackend.GPU else AiBackend.CPU
            },
            remote = remoteAnswering,
            places = locationStore,
            // The language the app's own text resolved to, not the device's: a device in French sees the app in English.
            language = { Locale.forLanguageTag(appContext.getString(R.string.answer_language)) },
        )
    }

    /** Answers questions from the search results with a local model the user picked (RAG-001〜003). */
    val askLibrary by askLazy

    /** The library as tools for a model that looks things up to answer, made anew for each question (ADR-0034). */
    fun libraryTools() = LibraryTools(
        searchMedia, RoomTimelineReader(database), locationStore, indexImages, ::hiddenFromSearch,
        files = AndroidMediaDetailsReader(appContext), collections = RoomCollectionsStore(database),
        memos = RoomAnnotationStore(database), text = textIndexStore, codes = MlKitCodeReader(),
    )

    /** Frees the models when the system runs short of memory; nothing to do if they never loaded. */
    fun trimMemory() {
        if (aiLazy.isInitialized()) scope.launch { aiResourceManager.release() }
        if (askLazy.isInitialized()) scope.launch { askLibrary.release() }
    }

    val reconcileIdentity by lazy { ReconcileIdentity(RoomIdentityStore(database), ::syncCatalog, System::currentTimeMillis) }

    /** Moves cloud photos to their services' trash, then lists the accounts again so they leave the grid (ADR-0035). */
    suspend fun trashCloud(contentUris: List<String>) {
        try {
            cloudMedia.trash(contentUris)
        } catch (e: Exception) {
            if (e !is CancellationException) Log.w("Irohaco", "Cloud trash failed: ${e.javaClass.name} ${answered(e)}")
            throw e
        } finally {
            withContext(NonCancellable) { syncCloudCatalog(force = true) }
        }
    }

    /** Runs on resume and after the app changes files itself; new files are then matched against missing ones. */
    suspend fun syncCatalog() {
        try {
            withContext(Dispatchers.IO) {
                val changed = syncMediaCatalog()
                val cloudChanged = syncCloudCatalog()
                RoomIdentityStore(database).findCandidates()
                indexChanges(changed || cloudChanged)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed sync leaves the catalog as it was; the gallery keeps working and the next resume retries.
            Log.w("Irohaco", "Catalog sync failed: ${e.javaClass.name}") // the message can hold a content URI or path
        }
    }
}

/** What may be logged of a cloud failure: the service's code and pCloud's fixed error text; an HTTP body can hold file names. */
private fun answered(e: Throwable): String {
    val code = e.message?.let { Regex("answered (-?\\d+)(: .*)?").find(it) } ?: return ""
    return code.groupValues[1] + code.groupValues[2].takeIf { code.groupValues[1].length == 4 }.orEmpty()
}
