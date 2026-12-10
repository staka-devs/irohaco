package dev.irohaco.core.application

import dev.irohaco.core.contracts.MediaSaver
import dev.irohaco.core.contracts.PhotosPicker
import dev.irohaco.core.contracts.SaveResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Copies the photos the user picks in Google フォト into the device's library (ADR-0035): other apps can read only
 * what the user picks there. The copies go to one folder and are then the device's own photos, listed and indexed
 * like any other; a file already there by name and size is not saved twice.
 */
class ImportGooglePhotos(
    private val picker: PhotosPicker,
    private val saver: MediaSaver,
    private val scratch: File,
    private val sync: suspend () -> Unit,
    private val now: () -> Long,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    sealed interface State {
        data object Idle : State

        /** Google フォト is open, and the app waits for the user to finish picking. */
        data object Picking : State

        data class Saving(val done: Int, val total: Int) : State

        data class Done(val saved: Int, val already: Int, val failed: Int) : State

        data object Failed : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    /** Starts a picking session and opens its page with [open]; returns once the picked photos are saved. */
    suspend operator fun invoke(token: String, open: (String) -> Unit) {
        if (_state.value is State.Picking || _state.value is State.Saving) return
        _state.value = State.Picking
        val session = try {
            picker.start(token)
        } catch (e: IOException) {
            _state.value = State.Failed
            return
        }
        try {
            open(session.pickerUri)
            val until = now() + session.timeoutMs
            while (!picker.picked(token, session.id)) {
                if (now() >= until) {
                    _state.value = State.Idle // the user left without picking
                    return
                }
                wait(session.pollMs)
            }
            _state.value = save(token, picker.items(token, session.id))
        } catch (e: IOException) {
            _state.value = State.Failed
        } finally {
            withContext(NonCancellable) { runCatching { picker.end(token, session.id) } }
            if (_state.value is State.Picking || _state.value is State.Saving) _state.value = State.Idle // cancelled
        }
    }

    /** Google's sign-in failed before the import could start, so the screen says it could not import. */
    fun failed() {
        if (_state.value == State.Idle) _state.value = State.Failed
    }

    /** Clears a finished import's result once the screen has shown it. */
    fun dismiss() {
        if (_state.value is State.Done || _state.value is State.Failed) _state.value = State.Idle
    }

    private suspend fun save(token: String, items: List<PhotosPicker.Picked>): State.Done {
        var saved = 0
        var already = 0
        var failed = 0
        items.forEachIndexed { i, item ->
            _state.value = State.Saving(i, items.size)
            val file = File.createTempFile("picked", null, scratch)
            try {
                picker.download(token, item, file)
                when (saver.save(FOLDER, item.fileName, item.mimeType, file)) {
                    SaveResult.SAVED -> saved++
                    SaveResult.ALREADY_THERE -> already++
                    SaveResult.FAILED -> failed++
                }
            } catch (e: IOException) {
                failed++
            } finally {
                file.delete()
            }
        }
        if (saved > 0) sync()
        return State.Done(saved, already, failed)
    }

    companion object {
        const val FOLDER = "Pictures/Irohaco/Google フォト/"
    }
}
