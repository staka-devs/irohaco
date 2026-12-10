package dev.irohaco.core.application

import dev.irohaco.core.contracts.MediaSaver
import dev.irohaco.core.contracts.PhotosPicker
import dev.irohaco.core.contracts.SaveResult
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class ImportGooglePhotosTest {
    private class FakePicker(var pickedAfter: Int, val items: List<PhotosPicker.Picked>) : PhotosPicker {
        var polls = 0
        var ended = false
        val broken = mutableSetOf<String>()

        override suspend fun start(token: String) = PhotosPicker.Session("s", "https://picker", 1_000, 5_000)
        override suspend fun picked(token: String, sessionId: String) = ++polls > pickedAfter
        override suspend fun items(token: String, sessionId: String) = items
        override suspend fun download(token: String, item: PhotosPicker.Picked, to: File) {
            if (item.id in broken) throw IOException("gone")
            to.writeText(item.id)
        }
        override suspend fun end(token: String, sessionId: String) {
            ended = true
        }
    }

    private fun item(id: String) = PhotosPicker.Picked(id, "$id.jpg", "image/jpeg", false, "https://lh3/$id")

    private var clock = 0L
    private var synced = 0
    private val saved = mutableListOf<Pair<String, String>>()
    private val saver = MediaSaver { folder, name, _, file ->
        when {
            name == "dup.jpg" -> SaveResult.ALREADY_THERE
            else -> SaveResult.SAVED.also { saved += folder to file.readText() }
        }
    }

    private fun import(picker: PhotosPicker) =
        ImportGooglePhotos(picker, saver, createTempDirectory().toFile(), { synced++ }, { clock }, wait = { clock += it })

    @Test
    fun `waits for the picking, then saves each photo into the one folder and syncs`() = runTest {
        val picker = FakePicker(pickedAfter = 2, items = listOf(item("a"), item("dup"), item("b")))
        picker.broken += "b"
        val import = import(picker)
        var opened: String? = null

        import("tok") { opened = it }

        assertEquals("https://picker", opened)
        assertEquals(3, picker.polls)
        assertEquals(listOf(ImportGooglePhotos.FOLDER to "a"), saved)
        assertEquals(ImportGooglePhotos.State.Done(saved = 1, already = 1, failed = 1), import.state.value)
        assertEquals(1, synced)
        assertEquals(true, picker.ended)
    }

    @Test
    fun `a user who never finishes picking leaves nothing saved and the session ended`() = runTest {
        val picker = FakePicker(pickedAfter = Int.MAX_VALUE, items = listOf(item("a")))
        val import = import(picker)

        import("tok") {}

        assertEquals(ImportGooglePhotos.State.Idle, import.state.value)
        assertEquals(emptyList(), saved)
        assertEquals(0, synced)
        assertEquals(true, picker.ended)
    }

    @Test
    fun `a failed sign-in shows as a failed import, and is cleared once shown`() {
        val import = import(FakePicker(pickedAfter = 0, items = emptyList()))

        import.failed()
        assertEquals(ImportGooglePhotos.State.Failed, import.state.value)
        import.dismiss()
        assertEquals(ImportGooglePhotos.State.Idle, import.state.value)
    }
}
