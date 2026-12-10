package dev.irohaco.infrastructure.media

import android.content.Context
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import dev.irohaco.core.domain.Detail
import dev.irohaco.core.domain.MediaDetailsResult
import dev.irohaco.core.domain.MediaKind
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import kotlin.test.assertEquals

/** A cloud photo's details come from the catalog and its original, not from MediaStore (ADR-0035). */
@RunWith(RobolectricTestRunner::class)
class AndroidMediaDetailsReaderCloudTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun original(): File {
        val file = File(context.cacheDir, "original.jpg")
        javaClass.getResourceAsStream("/plain.jpg")!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:01:02 03:04:05")
            setLatLong(35.0, 139.0)
            saveAttributes()
        }
        return file
    }

    @Test
    fun `a cloud photo shows the catalog's file and the original's EXIF, GPS included`() = runTest {
        val file = original()
        val reader = AndroidMediaDetailsReader(context) { uri ->
            if (uri == "irohaco-cloud://v/1") AndroidMediaDetailsReader.CloudPhoto("a.jpg", "Photos/", 5, "image/jpeg") { file } else null
        }

        val details = (reader.read("irohaco-cloud://v/1", MediaKind.IMAGE) as MediaDetailsResult.Read).details

        assertEquals("a.jpg", details.fileName)
        assertEquals(Detail.Value("Photos/"), details.folder)
        assertEquals(Detail.Value(5L), details.sizeBytes)
        assertEquals(Detail.Value(LocalDateTime.of(2026, 1, 2, 3, 4, 5)), details.takenAt)
        assertEquals(35.0, (details.location as Detail.Value).value.latitude, 1e-4)
    }

    @Test
    fun `a cloud photo whose original cannot be fetched still shows the catalog's file`() = runTest {
        val reader = AndroidMediaDetailsReader(context) { AndroidMediaDetailsReader.CloudPhoto("a.jpg", null, 5, "image/jpeg") { throw IOException("offline") } }

        val details = (reader.read("irohaco-cloud://v/1", MediaKind.IMAGE) as MediaDetailsResult.Read).details

        assertEquals("a.jpg", details.fileName)
        assertEquals(Detail.Unreadable, details.takenAt)
    }
}
