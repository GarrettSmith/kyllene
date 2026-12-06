package dev.hermeskotlin.android.assist

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class AssistantBackdropTest {
    @Test
    @Config(sdk = [28])
    fun openingAdvancesOnFramesWithoutAParentLegacyAnimationDraw() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(activity.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val view = AssistantBackdropView(activity)
        view.layout(0, 0, 100, 1000)
        val clock = Shadows.shadowOf(android.os.Looper.getMainLooper())
        view.open()
        // A slow first composition must not consume the entrance before its first draw.
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(0f, view.reveal)

        activity.setContentView(view)
        view.layout(0, 0, 100, 1000)
        assertTrue(view.isAttachedToWindow)
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(0f, view.reveal, "Wait for the panel's resolved theme before spending entry")
        view.setAccent(Color.BLUE)
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(8) { clock.idleFor(Duration.ofMillis(16)) }

        assertTrue(view.reveal > 0f && view.reveal < 1f, "A real frame must advance the painted sweep: ${view.reveal}")
        repeat(12) { clock.idleFor(Duration.ofMillis(16)) }
        assertTrue(view.reveal < 1f, "The backdrop must still be moving after the panel's 300 ms entry")
        repeat(20) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(1f, view.reveal, "The backdrop settles after its doubled 600 ms entry")

        view.open()
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(8) { clock.idleFor(Duration.ofMillis(16)) }
        val beforeExit = view.reveal
        view.settleForExit()
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(beforeExit, view.reveal, "Exit cancels entry frames")
        view.open()
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(6) { clock.idleFor(Duration.ofMillis(16)) }
        assertTrue(view.reveal > 0f && view.reveal < 1f, "Reopen starts a fresh wave")
        activity.setContentView(android.view.View(activity))
        val detached = view.reveal
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(detached, view.reveal, "Detach cancels pending frames")
    }

    @Test
    fun movingFrontHasOneSoftBrightCrestNotAStaticStrip() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.setAccent(Color.rgb(40, 90, 180))
        view.layout(0, 0, 100, 1000)
        fun crestAt(progress: Float): Int {
            view.reveal = progress
            val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val rows = (0 until 1000).filter { y -> Color.blue(bitmap.getPixel(50, y)) > 80 }
            assertTrue(rows.isNotEmpty(), "The moving front needs a colored highlight")
            assertEquals((rows.first()..rows.last()).toList(), rows, "Only one soft crest")
            assertTrue(rows.size < 160, "No full-screen accent wash")
            return rows[rows.size / 2]
        }
        assertTrue(crestAt(0.25f) > crestAt(0.5f))
        assertTrue(crestAt(0.5f) > crestAt(0.75f))
    }

    @Test
    fun crestUsesBrightenedCustomAccentAndLeavesNoColourAtRestOrExit() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        fun draw(): Bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
        view.setAccent(Color.rgb(180, 40, 80))
        view.reveal = 0.5f
        val red = draw().getPixel(50, 416)
        assertTrue(Color.red(red) > 180 && Color.green(red) > 40 && Color.blue(red) > 80)
        assertTrue(Color.red(red) > Color.blue(red), "Custom red, not a hardcoded blue crest")
        view.setAccent(Color.rgb(40, 90, 180))
        assertTrue(Color.blue(draw().getPixel(50, 416)) > Color.red(draw().getPixel(50, 416)))
        view.settleForExit()
        val exit = draw()
        assertEquals(exit.getPixel(50, 50), exit.getPixel(50, 950))
        assertEquals(0, Color.blue(exit.getPixel(50, 416)))
        view.open()
        view.reveal = 1f
        val settled = draw()
        assertEquals(Color.argb(61, 0, 0, 0), settled.getPixel(50, 416))
        view.clearAnimation()
    }

    @Test
    fun reducedMotionSettlesWithoutACrestOrQueuedEntry() {
        val context = RuntimeEnvironment.getApplication()
        android.provider.Settings.Global.putFloat(context.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
        val view = AssistantBackdropView(context)
        view.setAccent(Color.RED)
        view.layout(0, 0, 100, 1000)
        view.open()
        val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(1f, view.reveal)
        assertEquals(Color.argb(61, 0, 0, 0), bitmap.getPixel(50, 416))
    }

    @Test
    fun openingSweepsUpWithASoftFrontThenSettlesAtTwentyFourPercent() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        fun alpha(y: Int): Int {
            val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return Color.alpha(bitmap.getPixel(50, y))
        }
        view.reveal = 0f
        assertEquals(0, alpha(999))
        view.reveal = 0.5f
        assertEquals(0, alpha(100))
        assertTrue(alpha(500) in 1..60)
        assertEquals(61, alpha(900))
        view.reveal = 1f
        assertEquals(61, alpha(0))
        assertEquals(61, alpha(999))
    }

    @Test
    fun interruptedOpeningDismissesUniformlyWithoutIncreasingItsDim() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        view.reveal = 0.4f
        view.settleForExit()
        val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        assertEquals(Color.alpha(bitmap.getPixel(50, 50)), Color.alpha(bitmap.getPixel(50, 950)))
        assertTrue(Color.alpha(bitmap.getPixel(50, 50)) in 1..60)
    }
}
