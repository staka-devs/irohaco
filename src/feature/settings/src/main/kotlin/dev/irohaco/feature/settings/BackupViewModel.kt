package dev.irohaco.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.irohaco.core.application.ExportBackup
import dev.irohaco.core.application.RestoreBackup
import dev.irohaco.core.contracts.BackupUnreadableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Exports the user's notes and edits to an encrypted file, and restores them from one (ADR-0010). */
class BackupViewModel(
    /** Writes the encrypted backup (UC-BACKUP-01). */
    private val exportBackup: ExportBackup,
    /** Opens a backup, matches its files here and applies it once the user agrees (UC-RESTORE-01). */
    private val restoreBackup: RestoreBackup,
) : ViewModel() {
    private val _exportTarget = MutableStateFlow<String?>(null)

    /** The file the user picked for a backup; the passphrase is asked for next. */
    val exportTarget: StateFlow<String?> = _exportTarget

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState

    fun pickExportTarget(uri: String) {
        _exportTarget.value = uri
    }

    /** Exports to [target]; the passphrase is wiped once the export is over. */
    fun export(target: String, passphrase: CharArray) {
        _exportTarget.value = null
        _exportState.value = ExportState.Running
        viewModelScope.launch {
            _exportState.value = try {
                ExportState.Done(exportBackup(target, passphrase).entries.values.sumOf { it.size })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExportState.Failed
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    fun dismissExport() {
        _exportTarget.value = null
        if (_exportState.value != ExportState.Running) _exportState.value = ExportState.Idle
    }

    private val _restoreSource = MutableStateFlow<String?>(null)

    /** The backup the user picked; its passphrase is asked for next. */
    val restoreSource: StateFlow<String?> = _restoreSource

    private val _restoreState = MutableStateFlow<RestoreState>(RestoreState.Idle)
    val restoreState: StateFlow<RestoreState> = _restoreState

    /** Held between the preview and the user's answer; dropped on dismiss. */
    private var preview: RestoreBackup.Preview? = null

    fun pickRestoreSource(uri: String) {
        _restoreSource.value = uri
    }

    /** Opens and checks [source] and matches its files; the passphrase is wiped once that is over. */
    fun openRestore(source: String, passphrase: CharArray) {
        _restoreSource.value = null
        _restoreState.value = RestoreState.Opening
        viewModelScope.launch {
            _restoreState.value = try {
                val opened = restoreBackup.preview(source, passphrase)
                preview = opened
                with(opened.matches) { RestoreState.Preview(opened.records, matched, needsReview, missing) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupUnreadableException) {
                RestoreState.Failed(unreadable = true)
            } catch (e: Exception) {
                RestoreState.Failed(unreadable = false)
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    fun applyRestore() {
        val opened = preview ?: return
        preview = null
        _restoreState.value = RestoreState.Applying
        viewModelScope.launch {
            _restoreState.value = try {
                restoreBackup.apply(opened).let { RestoreState.Done(it.added.values.sum(), it.skipped) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RestoreState.Failed(unreadable = false)
            }
        }
    }

    fun dismissRestore() {
        _restoreSource.value = null
        preview = null
        if (_restoreState.value != RestoreState.Opening && _restoreState.value != RestoreState.Applying) _restoreState.value = RestoreState.Idle
    }
}
