package dev.irohaco.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogDao {
    @Query(
        """SELECT v.volume_id AS volumeId, v.provider_volume_name AS providerVolumeName,
                  s.media_store_version AS mediaStoreVersion, s.last_generation AS lastGeneration
           FROM storage_volumes v LEFT JOIN catalog_sync_state s ON s.volume_id = v.volume_id
           WHERE v.volume_kind = 'DEVICE'""",
    )
    suspend fun volumes(): List<VolumeRow>

    @Query(
        """SELECT s.source_id AS sourceId, s.media_store_id AS mediaStoreId, s.provider_item_id AS providerItemId, a.media_kind AS mediaKind,
                  s.access_state AS accessState
           FROM media_sources s JOIN media_assets a ON a.asset_id = s.asset_id
           WHERE s.volume_id = :volumeId""",
    )
    suspend fun sources(volumeId: String): List<SourceRow>

    @Query("SELECT provider_cursor FROM catalog_sync_state WHERE volume_id = :volumeId")
    suspend fun cloudCursor(volumeId: String): String?

    @Query(
        """SELECT display_name AS name, relative_path AS folder, mime_type AS mimeType, file_size_bytes AS sizeBytes
           FROM media_sources WHERE volume_id = :volumeId AND provider_item_id = :itemId""",
    )
    suspend fun cloudFile(volumeId: String, itemId: String): CloudFileRow?

    @Query("SELECT DISTINCT relative_path FROM media_sources WHERE volume_id = :volumeId AND relative_path IS NOT NULL ORDER BY relative_path")
    suspend fun cloudFolders(volumeId: String): List<String>

    @Query("SELECT asset_id FROM media_sources WHERE media_store_id = :mediaStoreId AND access_state = 'AVAILABLE' LIMIT 1")
    suspend fun assetOf(mediaStoreId: Long): String?

    @Insert suspend fun insertVolumes(volumes: List<StorageVolumesEntity>)

    @Query("UPDATE storage_volumes SET state = :state WHERE volume_id IN (:volumeIds)")
    suspend fun setVolumeState(volumeIds: Collection<String>, state: String)

    @Query("UPDATE media_sources SET media_store_id = NULL WHERE source_id IN (:sourceIds)")
    suspend fun detach(sourceIds: Collection<String>)

    @Insert suspend fun insertDiscoveries(discoveries: List<MediaDiscoveriesEntity>)

    @Insert suspend fun insertAssets(assets: List<MediaAssetsEntity>)

    @Insert suspend fun insertResolutions(resolutions: List<IdentityResolutionsEntity>)

    @Insert suspend fun insertSources(sources: List<MediaSourcesEntity>)

    @Query(
        """UPDATE media_sources SET content_uri = :contentUri, display_name = :displayName,
                  relative_path = :relativePath, mime_type = :mimeType, file_size_bytes = :sizeBytes,
                  observed_modified_at = :modifiedAt, observed_taken_at = :takenAt,
                  observed_duration_ms = :durationMs, access_state = 'AVAILABLE'
           WHERE source_id = :sourceId""",
    )
    suspend fun refresh(
        sourceId: String,
        contentUri: String,
        displayName: String,
        relativePath: String?,
        mimeType: String,
        sizeBytes: Long,
        modifiedAt: Long?,
        takenAt: Long?,
        durationMs: Long?,
    )

    @Query("UPDATE media_sources SET access_state = :state WHERE source_id = :sourceId")
    suspend fun setAvailability(sourceId: String, state: String)

    @Query("SELECT source_id AS sourceId, access_state AS accessState FROM media_sources WHERE source_id IN (:sourceIds)")
    suspend fun states(sourceIds: Collection<String>): List<SourceState>

    @Insert suspend fun insertAccessEvents(events: List<MediaAccessEventsEntity>)

    @Upsert suspend fun upsertSyncStates(states: List<CatalogSyncStateEntity>)

    @Query(
        """SELECT volume_id AS volumeId, volume_kind AS volumeKind, account_name AS accountName, state
           FROM storage_volumes WHERE volume_kind != 'DEVICE' ORDER BY account_name, volume_id""",
    )
    fun cloudVolumes(): Flow<List<CloudVolumeRow>>

    @Query("SELECT volume_id FROM storage_volumes WHERE provider_volume_name = :providerVolumeName")
    suspend fun volumeIdOf(providerVolumeName: String): String?

    @Query("UPDATE storage_volumes SET state = 'ONLINE', account_name = :accountName WHERE volume_id = :volumeId")
    suspend fun reconnect(volumeId: String, accountName: String)

    @Query("SELECT source_id FROM media_sources WHERE volume_id = :volumeId AND access_state != 'INACCESSIBLE'")
    suspend fun accessibleSources(volumeId: String): List<String>
}

data class CloudVolumeRow(val volumeId: String, val volumeKind: String, val accountName: String?, val state: String)

data class CloudFileRow(val name: String, val folder: String?, val mimeType: String, val sizeBytes: Long)

data class VolumeRow(val volumeId: String, val providerVolumeName: String, val mediaStoreVersion: String?, val lastGeneration: Long?)

data class SourceRow(val sourceId: String, val mediaStoreId: Long?, val providerItemId: String?, val mediaKind: String, val accessState: String)

data class SourceState(val sourceId: String, val accessState: String)
