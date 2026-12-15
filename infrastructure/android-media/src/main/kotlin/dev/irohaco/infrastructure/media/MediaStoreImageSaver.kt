package dev.irohaco.infrastructure.media

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import dev.irohaco.core.contracts.ImageSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Adds a made image to Pictures/Irohaco as a new file; an app needs no permission for files it adds itself. The file
 * stays pending until written, so a failed write leaves nothing half-made behind.
 */
class MediaStoreImageSaver(private val context: Context, private val now: () -> Long = System::currentTimeMillis) : ImageSaver {
    override suspend fun save(bytes: ByteArray): String = withContext(Dispatchers.IO) {
        val (mimeType, extension) = typeOf(bytes)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Irohaco_${now()}.$extension")
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Irohaco")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("The photo library took no new image")
        try {
            checkNotNull(resolver.openOutputStream(uri)) { "The new image cannot be written" }.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        uri.toString()
    }

    private fun typeOf(bytes: ByteArray): Pair<String, String> = when {
        bytes.startsWith(0x89, 'P'.code, 'N'.code, 'G'.code) -> "image/png" to "png"
        bytes.startsWith('R'.code, 'I'.code, 'F'.code, 'F'.code) -> "image/webp" to "webp"
        else -> "image/jpeg" to "jpg"
    }

    private fun ByteArray.startsWith(vararg head: Int) = size >= head.size && head.indices.all { this[it] == head[it].toByte() }
}
