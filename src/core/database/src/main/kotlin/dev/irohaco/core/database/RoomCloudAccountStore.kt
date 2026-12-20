package dev.irohaco.core.database

import androidx.room.withTransaction
import dev.irohaco.core.contracts.CatalogChanges
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudAccountStore
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.VolumeState
import dev.irohaco.core.domain.AssetAvailability
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Cloud accounts as storage volumes (ADR-0035); a volume's provider_volume_name is the service and its account id. */
class RoomCloudAccountStore(private val db: IrohacoDatabase, private val now: () -> Long = System::currentTimeMillis) : CloudAccountStore {
    private val dao = db.catalogDao()

    override fun accounts(): Flow<List<CloudAccount>> = dao.cloudVolumes().map { rows ->
        rows.map { CloudAccount(it.volumeId, CloudService.valueOf(it.volumeKind), it.accountName.orEmpty(), VolumeState.valueOf(it.state)) }
    }

    override suspend fun connect(service: CloudService, accountKey: String, name: String, newVolumeId: String): String =
        db.withTransaction {
            val key = "${service.name}:$accountKey"
            dao.volumeIdOf(key)?.also { dao.reconnect(it, name) }
                ?: newVolumeId.also { dao.insertVolumes(listOf(StorageVolumesEntity(it, key, "ONLINE", service.name, name))) }
        }

    override suspend fun markInaccessible(volumeId: String) {
        db.withTransaction {
            dao.setVolumeState(listOf(volumeId), "INACCESSIBLE")
            // Through the catalog, so each source leaves the same access event as one the OS took away (ADR-0009).
            val sources = dao.accessibleSources(volumeId)
            if (sources.isNotEmpty()) {
                RoomCatalogStore(db).apply(CatalogChanges(observedAtMs = now(), availability = sources.associateWith { AssetAvailability.INACCESSIBLE }))
            }
        }
    }
}
