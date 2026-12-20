package dev.irohaco.benchmark

import android.os.SystemClock
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Cold start and the timeline's scrolling, on whatever media the device holds (src/benchmark/seed_media.py makes 10,500). */
@RunWith(AndroidJUnit4::class)
class GalleryBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test
    fun coldStart() = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(StartupTimingMetric()),
        iterations = 10,
        startupMode = StartupMode.COLD,
        setupBlock = {
            allowMedia()
            pressHome()
        },
    ) { startActivityAndWait() }

    @Test
    fun scrollTimeline() = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        setupBlock = {
            allowMedia()
            killProcess()
            startActivityAndWait()
            // The resume-time sync and the first thumbnails are not what this measures.
            SystemClock.sleep(SETTLE_MS)
        },
    ) {
        val x = device.displayWidth / 2
        repeat(FLINGS) { i ->
            val (from, to) = if (i < FLINGS * 2 / 3) 0.75 to 0.3 else 0.3 to 0.75
            device.swipe(x, (device.displayHeight * from).toInt(), x, (device.displayHeight * to).toInt(), SWIPE_STEPS)
            // Let each fling run out, as a hand does; back-to-back swipes measure the injection instead.
            SystemClock.sleep(FLING_MS)
        }
    }

    private fun MacrobenchmarkScope.allowMedia() {
        for (p in listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO")) device.executeShellCommand("pm grant $APP android.permission.$p")
    }

    private companion object {
        const val APP = "dev.irohaco"
        const val SETTLE_MS = 6_000L
        const val FLINGS = 9
        const val SWIPE_STEPS = 12
        const val FLING_MS = 1_500L
    }
}
