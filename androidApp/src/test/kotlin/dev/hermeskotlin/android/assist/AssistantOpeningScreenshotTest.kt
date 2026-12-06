package dev.hermeskotlin.android.assist

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
class AssistantOpeningScreenshotTest {
    private val geometry = OpeningScreenGeometry(100, 200, 0)
    private val clip = Rect(0, 10, 100, 190)
    private fun image() = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.RED)
        setPixel(50, 100, Color.BLUE)
    }
    private fun start(effect: AssistantOpeningScreenshot, now: Long = 0) =
        effect.begin(expected = true, resume = false, safe = true, geometry = geometry, now = now)
    private fun render(effect: AssistantOpeningScreenshot, progress: Float, now: Long = 10,
        geometry: OpeningScreenGeometry = this.geometry, x: Int = 0) =
        Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).also {
            effect.draw(Canvas(it), geometry, x, 0, clip, progress, now)
        }

    @Test fun scalesOnlyTheBackgroundAndReturnsToExactIdentityBeforeRelease() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        val source = image()
        effect.offer(source, 1)
        val initial = render(effect, 0f)
        assertEquals(Color.BLUE, initial.getPixel(50, 100))
        assertEquals(Color.TRANSPARENT, initial.getPixel(50, 5), "System bars stay live")
        val peak = render(effect, 0.25f)
        assertEquals(Color.TRANSPARENT, peak.getPixel(0, 100), "Background contracts around display center")
        val aligned = render(effect, 0.95f)
        for (y in 10 until 190) for (x in 0 until 100) {
            assertEquals(source.getPixel(x, y), aligned.getPixel(x, y), "Exact identity before removal")
        }
        assertTrue(effect.hasImage)
        render(effect, 1f)
        assertFalse(effect.hasImage)
        assertFalse(source.isRecycled, "Attachment/crop owner keeps its bitmap")
        System.getenv("KYLLENE_OPENING_EVIDENCE_DIR")?.let { directory ->
            val target = java.io.File(directory).apply { mkdirs() }
            for ((name, bitmap) in listOf("initial" to initial, "peak" to peak, "aligned" to aligned)) {
                java.io.File(target, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    @Test fun firstPaintWithoutImagePermanentlyRejectsLateScreenshot() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        render(effect, 0f)
        effect.offer(image(), 20)
        assertFalse(effect.hasImage)
    }

    @Test fun skippedTailFramesStillPaintIdentityBeforeNormalRelease() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        val source = image()
        effect.offer(source, 1)
        render(effect, 0.25f)
        val finalFrame = render(effect, 1.2f, now = 220)
        for (y in 10 until 190) for (x in 0 until 100) {
            assertEquals(source.getPixel(x, y), finalFrame.getPixel(x, y))
        }
        assertFalse(effect.hasImage)
    }

    @Test fun missingBlockedResumeReducedMotionAndUnsafeScreensNeverRetainAnImage() {
        for ((expected, resume, safe) in listOf(Triple(false, false, true), Triple(true, true, true), Triple(true, false, false))) {
            val effect = AssistantOpeningScreenshot()
            effect.begin(expected, resume, safe, geometry, 0)
            effect.offer(image(), 1)
            assertFalse(effect.hasImage)
        }
        val effect = AssistantOpeningScreenshot()
        start(effect)
        effect.offer(null, 1)
        effect.offer(image(), 2)
        assertFalse(effect.hasImage)
    }

    @Test fun lateAdmissionWrongSizeRecycledAndOversizedImagesAreSkipped() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        effect.offer(image(), 101)
        assertFalse(effect.hasImage)
        for (bitmap in listOf(Bitmap.createBitmap(10, 20, Bitmap.Config.ARGB_8888), image().apply { recycle() })) {
            val next = AssistantOpeningScreenshot()
            start(next)
            next.offer(bitmap, 1)
            assertFalse(next.hasImage)
        }
        val large = AssistantOpeningScreenshot()
        large.begin(true, false, true, OpeningScreenGeometry(3000, 3000, 0), 0)
        assertFalse(large.accepting)
    }

    @Test fun unresolvedPreviousInvocationPermanentlyDisablesAmbiguousCallbacks() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        effect.cancel()
        start(effect, 10)
        effect.offer(image(), 11) // Could be the first invocation's late callback.
        assertFalse(effect.hasImage)
        start(effect, 20)
        effect.offer(image(), 21)
        assertFalse(effect.hasImage)
    }

    @Test fun completedCallbackAllowsFreshReopenButNeverReusesThePreviousImage() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        effect.offer(image(), 1)
        effect.cancel()
        start(effect, 10)
        assertFalse(effect.hasImage)
        effect.offer(image(), 11)
        assertTrue(effect.hasImage)
    }

    @Test fun pixelAlignmentIgnoresBitmapDensity() {
        val effect = AssistantOpeningScreenshot()
        start(effect)
        val source = image().apply { density = 640 }
        effect.offer(source, 1)
        val aligned = render(effect, 0.95f)
        assertEquals(Color.BLUE, aligned.getPixel(50, 100))
        assertEquals(Color.RED, aligned.getPixel(99, 189))
    }

    @Test fun backdropReleasesEvenWithoutAttachmentOrFrameDeliveryAndOnExit() {
        val view = AssistantBackdropView(org.robolectric.RuntimeEnvironment.getApplication())
        start(view.openingScreenshot)
        view.openingScreenshot.offer(image(), 1)
        view.boundOpeningScreenshot()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(301))
        assertFalse(view.openingScreenshot.hasImage)
        start(view.openingScreenshot, 310)
        view.openingScreenshot.offer(image(), 311)
        view.settleForExit()
        assertFalse(view.openingScreenshot.hasImage)
    }

    @Test fun reducedMotionAtWindowOpeningDropsAnAlreadyDeliveredImage() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val view = AssistantBackdropView(context)
        start(view.openingScreenshot)
        view.openingScreenshot.offer(image(), 1)
        android.provider.Settings.Global.putFloat(context.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
        view.open()
        assertFalse(view.openingScreenshot.hasImage)
        assertEquals(1f, view.reveal)
    }

    @Test fun geometryChangeOffsetCloseCirclingAndDeadlineDropTheReference() {
        for (reason in 0..4) {
            val effect = AssistantOpeningScreenshot()
            start(effect)
            effect.offer(image(), 1)
            when (reason) {
                0 -> render(effect, 0.2f, geometry = geometry.copy(rotation = 1))
                1 -> render(effect, 0.2f, x = 1)
                2 -> effect.cancel() // Hide/destroy/circling all use this terminal cancellation.
                3 -> render(effect, 0.2f, now = 301)
                4 -> effect.expire()
            }
            assertFalse(effect.hasImage)
            effect.offer(image(), 12)
            assertFalse(effect.hasImage)
        }
    }
}
