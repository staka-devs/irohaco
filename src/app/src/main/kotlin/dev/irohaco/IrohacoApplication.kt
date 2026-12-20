package dev.irohaco

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.video.VideoFrameDecoder
import dev.irohaco.ui.CloudImageFetcher
import dev.irohaco.ui.GridThumbnailFetcher

class IrohacoApplication : Application(), SingletonImageLoader.Factory {
    val container by lazy { AppContainer(this) }

    // Memory pressure, in the background or not, frees the local model (ARCHITECTURE §10.1). Android 14 stopped
    // sending the RUNNING_ levels, but minSdk 33 still gets them, so the deprecated constant stays.
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) container.trimMemory()
    }

    /**
     * Grid cells come from MediaStore's small copies (M1-25); a video without one falls back to a
     * decoded frame, so the timeline can mix photos and videos (PRD GAL-001).
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context).components {
            // Before the MediaStore fetcher, which cannot read a cloud photo.
            add(CloudImageFetcher.GridFactory({ container.cloudMedia }, cacheDir))
            add(CloudImageFetcher.OriginalFactory({ container.cloudMedia }, cacheDir))
            add(GridThumbnailFetcher.Factory(this@IrohacoApplication))
            add(GridThumbnailFetcher.Key())
            add(VideoFrameDecoder.Factory())
        }
            // A little more than the default, so the thumbnails of a dense grid scrolled back to are still kept.
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.3).build() }
            .build()
}
