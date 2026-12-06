package dev.hermeskotlin.android.assist

import android.app.Application
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AssistantEdgeDialogTest {
    @Test
    fun hiddenRootCannotRetainPaintWhenItsFrameCallbackStopsRunning() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val clock = Shadows.shadowOf(android.os.Looper.getMainLooper())
        var releases = 0
        val dim = AssistantBackdropView(activity)
        val dialog = AssistantEdgeDialog(activity, dim) { releases++ }
        dialog.setContentView(dim)
        try {
            dialog.show()
            clock.idleFor(Duration.ofMillis(32))
            dialog.hide()
            val field = AssistantEdgeDialog::class.java.getDeclaredField("pending").apply { isAccessible = true }
            dialog.window!!.decorView.removeCallbacks(field.get(dialog) as Runnable)
            clock.idleFor(Duration.ofMillis(1000))
            assertEquals(1, releases)
            assertEquals(false, dialog.window!!.decorView.isAttachedToWindow)
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    fun hideRendersUniformBackdropBeforeNativeExitAndReopenCancelsOldCleanup() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val dim = AssistantBackdropView(activity)
        var releases = 0
        val dialog = AssistantEdgeDialog(activity, dim) { releases++ }
        dialog.setContentView(dim)
        val clock = Shadows.shadowOf(android.os.Looper.getMainLooper())
        try {
            dialog.show()
            dim.reveal = 0.4f
            dialog.hide()
            assertTrue(dialog.window!!.decorView.visibility == android.view.View.VISIBLE)
            clock.idleFor(Duration.ofMillis(100))
            assertEquals(android.view.View.GONE, dialog.window!!.decorView.visibility)
            assertEquals(0, releases)
            dialog.show()
            clock.idleFor(Duration.ofMillis(500))
            assertEquals(0, releases)
            assertEquals(android.view.View.VISIBLE, dialog.window!!.decorView.visibility)
            dialog.hide()
            clock.idleFor(Duration.ofMillis(500))
            assertEquals(1, releases)
            assertEquals(false, dialog.window!!.decorView.isAttachedToWindow, "Exit completion must remove the paint window")
            dialog.show()
            assertEquals(android.view.View.VISIBLE, dialog.window!!.decorView.visibility)
            clock.idleFor(Duration.ofMillis(32))
            assertTrue(dialog.window!!.decorView.isAttachedToWindow)
            dialog.hide()
            dialog.dismiss()
            clock.idleFor(Duration.ofMillis(500))
            assertEquals(1, releases)
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    fun reducedMotionHidesAndReleasesImmediately() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(activity.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
        var releases = 0
        val dim = AssistantBackdropView(activity)
        val dialog = AssistantEdgeDialog(activity, dim) { releases++ }
        dialog.setContentView(dim)
        try {
            dialog.show()
            dialog.hide()
            assertEquals(false, dialog.window!!.decorView.isAttachedToWindow)
            assertEquals(1, releases)
        } finally {
            dialog.dismiss()
        }
    }
}
