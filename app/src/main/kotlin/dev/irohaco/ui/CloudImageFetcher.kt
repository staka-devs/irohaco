package dev.irohaco.ui

import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import dev.irohaco.core.application.CloudMedia
import dev.irohaco.core.application.CloudUri
import dev.irohaco.core.designsystem.component.GridThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.security.MessageDigest

/**
 * Loads cloud photos (ADR-0035): a grid cell from the service's small copy, and the viewer from the original. Both are
 * kept in the app's cache folder, so a photo seen once opens without the network until the system clears the cache.
 */
class CloudImageFetcher(
    private val contentUri: String,
    /** The small copy's side, or null for the original. */
    private val sidePx: Int?,
    private val media: () -> CloudMedia,
    private val cacheDir: File,
) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(LOADS) {
        // shortcut: the cache grows until the system clears it; trim it by age if it turns out large.
        val file = File(cacheDir, "cloud/" + sha(contentUri) + (sidePx?.let { "-$it" } ?: ""))
        if (!file.exists()) {
            val bytes = if (sidePx != null) media().thumbnail(contentUri, sidePx) else media().original(contentUri)
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part").apply { writeBytes(bytes) }
            part.renameTo(file)
        }
        SourceFetchResult(ImageSource(file.toOkioPath(), FileSystem.SYSTEM), mimeType = null, dataSource = DataSource.NETWORK)
    }

    /** Grid cells; any other cell is left to [GridThumbnailFetcher]. */
    class GridFactory(private val media: () -> CloudMedia, private val cacheDir: File) : Fetcher.Factory<GridThumbnail> {
        override fun create(data: GridThumbnail, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (CloudUri.parse(data.contentUri) == null) null
            else CloudImageFetcher(data.contentUri, GridThumbnail.stepPx(options.size.width.pxOrElse { GridThumbnail.LARGEST }), media, cacheDir)
    }

    /** The viewer, which asks by the content URI. */
    class OriginalFactory(private val media: () -> CloudMedia, private val cacheDir: File) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme != CloudUri.SCHEME) null else CloudImageFetcher(data.toString(), null, media, cacheDir)
    }

    private companion object {
        val LOADS = Dispatchers.IO.limitedParallelism(4)

        fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
