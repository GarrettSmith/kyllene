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
    fun compositedFadeIsVisibleAboveTheCardNotHiddenUnderIt() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 360, 1000)
        view.setAccent(Color.rgb(47, 107, 245))
        view.setPanelTop(800f)
        view.reveal = 1f
        view.glowReveal = 1f
        for (background in listOf(Color.WHITE, Color.rgb(24, 24, 24))) {
            fun draw(enabled: Boolean) = Bitmap.createBitmap(360, 1000, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(background)
                view.setAccent(Color.rgb(47, 107, 245), enabled)
                view.draw(Canvas(it))
            }
            val off = draw(false)
            val on = draw(true)
            val delta = Color.blue(on.getPixel(180, 675)) - Color.blue(off.getPixel(180, 675)) -
                (Color.red(on.getPixel(180, 675)) - Color.red(off.getPixel(180, 675)))
            println("Backdrop composited background=$background midpoint chroma delta=$delta")
            assertTrue(delta >= 30, "Visible accent halfway up the exposed fade, not just beneath the opaque card: $delta")
            assertEquals(off.getPixel(180, 549), on.getPixel(180, 549))
            System.getenv("ASSISTANT_BACKDROP_EVIDENCE")?.let { path ->
                val dir = java.io.File(path).apply { mkdirs() }
                java.io.File(dir, "composited-$background.png").outputStream().use {
                    on.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }

    @Test
    fun firstLaidOutTopRemainsTheAnchorWhenContentOrImeChanges() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 360, 1000)
        view.setAccent(Color.RED)
        view.setPanelTop(800f)
        view.reveal = 1f
        view.glowReveal = 1f
        fun draw() = Bitmap.createBitmap(360, 1000, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        val first = draw()
        view.setPanelTop(600f)
        assertEquals(first.getPixel(180, 500), draw().getPixel(180, 500), "Later content must not raise the original cutoff")
        assertEquals(first.getPixel(180, 700), draw().getPixel(180, 700))
        view.open()
        view.setPanelTop(600f)
        view.reveal = 1f
        view.glowReveal = 1f
        assertTrue(Color.red(draw().getPixel(180, 500)) > 0, "Reopening measures a fresh anchor")
        view.clearAnimation()
    }

    @Test
    fun fadeUsesFullDisplayHeightEvenWhenTheBackdropWindowIsShorter() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 360, 800)
        view.setAccent(Color.RED)
        view.setPanelTop(600f, displayHeight = 1200f)
        view.reveal = 1f
        view.glowReveal = 1f
        val image = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        assertEquals(0, Color.red(image.getPixel(180, 299)))
        assertTrue(Color.red(image.getPixel(180, 350)) > 0, "Fade reaches 300px above first top, not 200px")
    }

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
        assertEquals(view.reveal, view.glowReveal, "Dim and stationary glow share the 1200 ms entrance")
        repeat(20) { clock.idleFor(Duration.ofMillis(16)) }
        assertTrue(view.reveal < 1f, "Dim and glow must still be entering after 600 ms")
        assertEquals(view.reveal, view.glowReveal)
        repeat(32) { clock.idleFor(Duration.ofMillis(16)) }
        assertTrue(view.reveal < 1f, "The entrance must not finish before 1200 ms")
        repeat(8) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(1f, view.reveal, "The backdrop settles after its 1200 ms entry")
        assertEquals(1f, view.glowReveal)

        view.open()
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(8) { clock.idleFor(Duration.ofMillis(16)) }
        val beforeExit = view.reveal
        val glowBeforeExit = view.glowReveal
        view.settleForExit()
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(beforeExit, view.reveal, "Exit cancels entry frames")
        assertEquals(glowBeforeExit, view.glowReveal, "Native exit retains the current glow opacity")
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
    fun movingDimFrontIsUncoloredAboveTheStationaryBottomGlow() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.setAccent(Color.rgb(40, 90, 180))
        view.layout(0, 0, 100, 1000)
        view.setPanelTop(950f)
        view.glowReveal = 1f
        for (progress in listOf(0.25f, 0.5f, 0.75f)) {
            view.reveal = progress
            val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertTrue((0 until 700).all { y -> Color.blue(bitmap.getPixel(50, y)) == 0 },
                "The dim wave must never carry an accent crest")
        }
    }

    @Test
    fun stationaryGlowUsesUnbrightenedAccentAndSurvivesSettlementAndExitSnapshot() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        view.setPanelTop(800f)
        view.glowReveal = 1f
        fun draw(): Bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
        view.setAccent(Color.rgb(180, 40, 80))
        view.reveal = 1f
        val red = draw().getPixel(50, 950)
        assertTrue(Color.red(red) > 0, "The stationary glow remains at rest")
        assertTrue(Color.red(red) <= 180 && Color.green(red) <= 40 && Color.blue(red) <= 80,
            "Use the theme accent, not a brightened crest")
        view.settleForExit()
        val exit = draw()
        assertEquals(red, exit.getPixel(50, 950), "Native exit fades the retained glow without a pop")
        view.open()
        view.setPanelTop(800f)
        view.reveal = 1f
        view.glowReveal = 1f
        val settled = draw()
        assertEquals(red, settled.getPixel(50, 950))
        view.clearAnimation()
    }

    @Test
    fun reducedMotionSettlesDimAndGlowWithoutQueuedEntry() {
        val context = RuntimeEnvironment.getApplication()
        android.provider.Settings.Global.putFloat(context.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
        val view = AssistantBackdropView(context)
        view.setAccent(Color.RED)
        view.layout(0, 0, 100, 1000)
        view.setPanelTop(800f)
        view.open()
        view.setPanelTop(800f)
        val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(1f, view.reveal)
        assertEquals(Color.argb(61, 0, 0, 0), bitmap.getPixel(50, 416))
        assertEquals(1f, view.glowReveal)
        assertTrue(Color.red(bitmap.getPixel(50, 950)) > 0)
    }

    @Test
    fun glowRetainsFirstCardTopNotWavePositionAndHonorsGlowSwitch() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 360, 1000)
        view.setAccent(Color.RED)
        view.reveal = 1f
        view.glowReveal = 1f
        fun draw() = Bitmap.createBitmap(360, 1000, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        assertEquals(0, Color.red(draw().getPixel(180, 900)), "No guessed card height")
        view.setPanelTop(800f)
        val low = draw()
        assertEquals(0, Color.red(low.getPixel(180, 549)), "Transparent a quarter display above the measured top")
        assertTrue(Color.red(low.getPixel(180, 700)) > 0)
        view.reveal = 0.5f
        val moving = draw()
        assertTrue(kotlin.math.abs(Color.red(low.getPixel(180, 700)) - Color.red(moving.getPixel(180, 700))) <= 1,
            "Stationary glow does not ride the moving front")
        view.setPanelTop(600f)
        assertEquals(0, Color.red(draw().getPixel(180, 500)), "Remeasured card does not move the first anchor")
        view.setAccent(Color.RED, enabled = false)
        assertEquals(0, Color.red(draw().getPixel(180, 950)))
        view.setAccent(Color.RED, enabled = true)
        view.setPanelTop(null)
        assertEquals(0, Color.red(draw().getPixel(180, 950)), "Circling has no card glow")
        view.setPanelTop(600f)
        assertEquals(low.getPixel(180, 700), draw().getPixel(180, 700), "Returning from circling retains the original extent")
    }

    @Test
    @Config(sdk = [28])
    fun frameDrivenGlowFadesWithoutMovingItsExtent() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(activity.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val view = AssistantBackdropView(activity)
        activity.setContentView(view)
        view.layout(0, 0, 360, 1000)
        view.setAccent(Color.rgb(47, 107, 245))
        view.setPanelTop(760f)
        view.open()
        view.setPanelTop(760f)
        fun capture(frame: Int) {
            // The host Activity's traversal otherwise restores its default 320x470 frame.
            view.layout(0, 0, 360, 1000)
            val bitmap = Bitmap.createBitmap(360, 1000, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertEquals(0, Color.blue(bitmap.getPixel(180, 509)), "Glow cutoff stays at measured top minus 250px")
            System.getenv("ASSISTANT_BACKDROP_EVIDENCE")?.let { path ->
                val dir = java.io.File(path).apply { mkdirs() }
                java.io.File(dir, "frame-%03d.png".format(frame)).outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
        capture(0)
        val clock = Shadows.shadowOf(android.os.Looper.getMainLooper())
        var previous = 0f
        repeat(80) { i ->
            clock.idleFor(Duration.ofMillis(16))
            capture(i + 1)
            assertTrue(view.glowReveal >= previous, "Entrance opacity is monotonic")
            previous = view.glowReveal
        }
        assertEquals(1f, view.glowReveal)
        assertEquals(1f, view.reveal)
        val settled = Bitmap.createBitmap(360, 1000, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(settled))
        assertTrue(Color.blue(settled.getPixel(180, 700)) > 0, "Capture must include visible glow above the card")
        assertEquals(Color.argb(61, 0, 0, 0), settled.getPixel(180, 100))
        view.settleForExit()
        capture(81)
        activity.finish()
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
