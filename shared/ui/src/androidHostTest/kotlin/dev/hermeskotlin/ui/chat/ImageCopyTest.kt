package dev.hermeskotlin.ui.chat

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.os.ParcelFileDescriptor
import org.robolectric.shadows.ShadowContentResolver
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeUp
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.chat.ChatMessage
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.hermesTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A long press on a picture opens the platform's floating Copy image toolbar and leaves the clipboard alone; only Copy puts the picture's own file
 * (not the address, not the downscaled preview) on the clipboard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "w360dp-h720dp-mdpi",
    shadows = [ShadowAttachmentsProvider::class],
    instrumentedPackages = ["androidx.core.content"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageCopyTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val app = RuntimeEnvironment.getApplication()
                Shadows.shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
                base.evaluate()
            }
        }
    }).around(compose)

    private val app get() = RuntimeEnvironment.getApplication()
    private val clipboard get() = app.getSystemService(ClipboardManager::class.java)

    /** Wider than the inline preview's 1280 px edge, so a copy of the preview wouldn't match. */
    private val png: ByteArray = Bitmap.createBitmap(2000, 1200, Bitmap.Config.ARGB_8888)
        .apply { eraseColor(android.graphics.Color.RED) }
        .let { bitmap -> ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }

    @Test
    fun outsideNativeToolbarTapIsSwallowedBeforeInlineClickAndNextTapStillOpens() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        val image = compose.onNodeWithContentDescription(PREVIEW)
        val window = compose.activity.window
        val activity = window.callback
        val delivered = mutableListOf<Int>()
        val traced = object : android.view.Window.Callback by activity {
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                delivered += event.actionMasked
                return activity.dispatchTouchEvent(event)
            }
        }
        compose.runOnIdle { window.callback = traced }
        image.performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val bounds = image.fetchSemanticsNode().boundsInRoot
        dispatchTap(window, bounds.center.x, bounds.center.y + windowTop())
        assertNull(nativeCopyAction(), "outside tap did not dismiss native toolbar")
        assertEquals(emptyList(), delivered, "dismissal reached Activity/Compose")
        assertTrue(window.callback === traced, "original window callback was not restored")
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip())
        dispatchTap(window, bounds.center.x, bounds.center.y + windowTop())
        assertEquals(listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP), delivered)
        compose.onNodeWithContentDescription(VIEWER).assertExists()
    }

    private fun dispatchTap(window: android.view.Window, x: Float, y: Float) = dispatchTap(window.decorView, x, y)

    private fun dispatchTap(root: View, x: Float, y: Float) {
        compose.runOnIdle {
            val now = android.os.SystemClock.uptimeMillis()
            listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP).forEachIndexed { i, action ->
                android.view.MotionEvent.obtain(now, now + i * 20, action, x, y, 0).also {
                    root.dispatchTouchEvent(it)
                    it.recycle()
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun dismissalOwnsTheWholeGestureAcrossRecompositionAndCancelRestoresDispatch() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        val image = compose.onNodeWithContentDescription(PREVIEW)
        val window = compose.activity.window
        val original = window.callback
        val bounds = image.fetchSemanticsNode().boundsInRoot.translate(0f, windowTop().toFloat())
        for (terminal in listOf(android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL)) {
            image.performTouchInput { longClick() }
            assertNotNull(nativeCopyAction())
            val down = android.os.SystemClock.uptimeMillis()
            fun send(action: Int) {
                compose.runOnIdle {
                    android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, bounds.center.x, bounds.center.y, 0).also {
                        window.decorView.dispatchTouchEvent(it)
                        it.recycle()
                    }
                }
                compose.waitForIdle()
            }
            send(android.view.MotionEvent.ACTION_DOWN)
            assertNotNull(nativeCopyAction(), "DOWN must reserve the gesture without dismissing")
            assertTrue(window.callback !== original, "callback restored before gesture ended")
            send(android.view.MotionEvent.ACTION_MOVE)
            send(terminal)
            if (terminal == android.view.MotionEvent.ACTION_CANCEL) {
                assertNotNull(nativeCopyAction(), "CANCEL must leave BackHandler active")
                dispatchBack(window)
            }
            assertNull(nativeCopyAction())
            assertTrue(window.callback === original, "callback not restored at gesture end")
            compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
        }
        dispatchTap(window, bounds.center.x, bounds.center.y)
        compose.onNodeWithContentDescription(VIEWER).assertExists()
    }

    @Test
    fun cancelledOutsideGestureThenBackLeavesTheViewerOpen() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)
        val window = viewerWindow()
        val original = window.callback
        compose.onNodeWithContentDescription(VIEWER).performTouchInput { longClick() }
        dispatchMotion(window, android.view.MotionEvent.ACTION_DOWN)
        dispatchMotion(window, android.view.MotionEvent.ACTION_CANCEL)
        // Flush recomposition before Back, as happens when the system claims an edge swipe.
        dispatchBack(window)
        assertNull(nativeCopyAction())
        compose.onNodeWithContentDescription(VIEWER).assertExists()
        assertTrue(window.callback === original)
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun cancelledOutsideGestureThenBackDoesNotReachTheActivityScreen() {
        var screenBacks = 0
        compose.setContent {
            androidx.activity.compose.BackHandler { screenBacks++ }
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                CompositionLocalProvider(LocalMediaLoader provides { png }) {
                    ReplyMediaList(listOf(ReplyMedia("/fixture/chart.png", PREVIEW, isImage = true)))
                }
            }
        }
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        val window = compose.activity.window
        val original = window.callback
        compose.onNodeWithContentDescription(PREVIEW).performTouchInput { longClick() }
        dispatchMotion(window, android.view.MotionEvent.ACTION_DOWN)
        dispatchMotion(window, android.view.MotionEvent.ACTION_CANCEL)
        dispatchBack(window)
        assertEquals(0, screenBacks, "Back escaped the toolbar")
        assertNull(nativeCopyAction())
        assertTrue(window.callback === original)
        dispatchBack(window)
        assertEquals(1, screenBacks, "screen Back handler was not restored")
    }

    private fun dispatchMotion(window: android.view.Window, action: Int) {
        compose.runOnIdle {
            val now = android.os.SystemClock.uptimeMillis()
            android.view.MotionEvent.obtain(now, now, action, 180f, 120f, 0).also {
                window.decorView.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        compose.waitForIdle()
    }

    private fun dispatchBack(window: android.view.Window) {
        compose.runOnIdle {
            window.decorView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            window.decorView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
    }

    @Test
    fun reentrantStartWhileSwallowingRestoresExactCallbackOnFinishAndDisposal() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        val window = compose.activity.window
        val original = window.callback
        // Exercise the private lifecycle directly: an assistive reopen can run between touch events.
        val type = Class.forName("dev.hermeskotlin.ui.chat.FloatingCopyBar")
        val constructor = type.declaredConstructors.single().apply { isAccessible = true }
        var dismissals = 0
        val bar = compose.runOnIdle {
            constructor.newInstance(window.decorView.findViewById<View>(android.R.id.content),
                { "Copy image" }, { androidx.compose.ui.geometry.Rect(80f, 180f, 128f, 228f) }, {}, { dismissals++ })
        }
        fun call(name: String) = compose.runOnIdle { type.getDeclaredMethod(name).apply { isAccessible = true }.invoke(bar) }
        for (dispose in listOf(false, true)) {
            call("start")
            val wrapper = window.callback
            dispatchMotion(window, android.view.MotionEvent.ACTION_DOWN)
            call("finish")
            call("start")
            assertTrue(window.callback === wrapper, "reopen chained its own interceptor")
            if (dispose) call("dispose") else {
                dispatchMotion(window, android.view.MotionEvent.ACTION_UP)
                call("finish")
            }
            assertTrue(window.callback === original, "exact original callback not restored")
        }
        // If the platform ends the mode mid-gesture, the reserved UP only restores dispatch.
        call("start")
        dispatchMotion(window, android.view.MotionEvent.ACTION_DOWN)
        compose.runOnIdle {
            (type.getDeclaredField("mode").apply { isAccessible = true }.get(bar) as android.view.ActionMode).finish()
        }
        val ended = dismissals
        dispatchMotion(window, android.view.MotionEvent.ACTION_UP)
        assertEquals(ended, dismissals, "UP dismissed an already-ended toolbar twice")
        assertTrue(window.callback === original)
    }

    @Test
    fun viewerBackDismissesOnlyTheToolbarAndRestoresWindowCallback() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)
        val window = viewerWindow()
        val original = window.callback
        compose.onNodeWithContentDescription(VIEWER).performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        compose.runOnIdle {
            val decor = window.decorView
            decor.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            decor.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
        assertNull(nativeCopyAction())
        assertTrue(window.callback === original)
        compose.onNodeWithContentDescription(VIEWER).assertExists()
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun outsideTapElsewhereDoesNotCopyAndNextTapWorks() {
        showAssistantReply("Words.\n\n![Chart](/fixture/chart.png)")
        compose.waitUntilExactlyOneExists(hasContentDescription("chart.png"), 5_000)
        compose.onNodeWithContentDescription("chart.png").performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val bounds = copyButton().fetchSemanticsNode().boundsInRoot
        dispatchTap(compose.activity.window, bounds.center.x, bounds.center.y + windowTop())
        assertNull(nativeCopyAction())
        compose.onNodeWithText("Copy text").assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip())
        dispatchTap(compose.activity.window, bounds.center.x, bounds.center.y + windowTop())
        compose.onNodeWithText("Copy text").assertExists()
    }

    @Test
    fun viewerOutsideTapDoesNotCloseAndNextTapWorks() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)
        val window = viewerWindow()
        val originalCallback = window.callback
        compose.onNodeWithContentDescription(VIEWER).performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val close = compose.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot.center
        dispatchTap(window, close.x, close.y)
        assertNull(nativeCopyAction())
        assertTrue(window.callback === originalCallback, "exact original callback was not restored")
        compose.onNodeWithContentDescription(VIEWER).assertExists()
        assertFalse(clipboard.hasPrimaryClip())
        dispatchTap(window, close.x, close.y)
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
    }

    private fun viewerWindow(): android.view.Window = compose.runOnIdle {
        WindowInspector.getGlobalWindowViews().asSequence()
            .flatMap { root -> descendants(root) }
            .filterIsInstance<androidx.compose.ui.window.DialogWindowProvider>().first().window
    }

    private fun tapNativeCopy(copy: View) {
        val at = compose.runOnIdle {
            val item = IntArray(2).also(copy::getLocationOnScreen)
            val root = IntArray(2).also(copy.rootView::getLocationOnScreen)
            androidx.compose.ui.geometry.Offset(item[0] - root[0] + copy.width / 2f, item[1] - root[1] + copy.height / 2f)
        }
        dispatchTap(copy.rootView, at.x, at.y)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    @Test
    fun inlineNativeToolbarAnchorsAtOffCenterPressAndAccessibilityFallsBackToImage() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        val image = compose.onNodeWithContentDescription(PREVIEW)
        val bounds = image.fetchSemanticsNode().boundsInRoot.translate(0f, windowTop().toFloat())
        val press = androidx.compose.ui.geometry.Offset(60f, 54f)
        image.performTouchInput { longClick(press) }
        assertNextTo(androidx.compose.ui.geometry.Rect(bounds.topLeft + press, 24f), assertNotNull(nativeCopyAction()))
        captureMenu("inline-off-center.png")
        dispatchTap(compose.activity.window, bounds.center.x, bounds.center.y)
        image.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        assertNextTo(bounds, assertNotNull(nativeCopyAction()))
        captureMenu("inline-accessibility.png")
    }

    @Test
    fun partiallyClippedInlineImageUsesItsUnclippedPressOriginAndFollowsScroll() {
        val scroll = ScrollState(0)
        val portrait = Bitmap.createBitmap(1200, 2000, Bitmap.Config.ARGB_8888)
            .apply { eraseColor(android.graphics.Color.BLUE) }
            .let { bitmap -> ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        compose.setContent {
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                CompositionLocalProvider(LocalMediaLoader provides { portrait }) {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        ReplyMediaList(listOf(ReplyMedia("/fixture/portrait.png", PREVIEW, isImage = true)))
                        Box(Modifier.height(1200.dp))
                    }
                }
            }
        }
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        val image = compose.onNodeWithContentDescription(PREVIEW)
        compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(300) } }
        val original = compose.activity.window.callback
        val bounds = image.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.height < 200f, "fixture image was not clipped")
        val press = androidx.compose.ui.geometry.Offset(60f, 60f)
        image.performTouchInput { longClick(press) }
        val point = bounds.topLeft + press + androidx.compose.ui.geometry.Offset(0f, windowTop().toFloat())
        val copy = assertNotNull(nativeCopyAction())
        assertNextTo(androidx.compose.ui.geometry.Rect(point, 24f), copy)
        captureMenu("inline-clipped-press.png")
        val before = compose.runOnIdle { IntArray(2).also(copy.rootView::getLocationOnScreen)[1] }
        compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(320) } }
        compose.waitForIdle()
        val after = compose.runOnIdle { IntArray(2).also(copy.rootView::getLocationOnScreen)[1] }
        assertEquals(before - 20, after, "touch anchor did not follow the unclipped image origin")
        captureMenu("inline-clipped-follow.png")
        // The picture is still partly visible, but the pressed region has left its clipped frame.
        compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(420) } }
        compose.waitForIdle()
        assertTrue(image.fetchSemanticsNode().boundsInRoot.height > 0f)
        assertNull(nativeCopyAction())
        assertTrue(compose.activity.window.callback === original, "empty anchor only hid the popup instead of dismissing it")
    }

    @Test
    fun followedPressAnchorIsClippedToVisibleFrameAndDismissesWhenEmpty() {
        val anchor = mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
        val type = Class.forName("dev.hermeskotlin.ui.chat.PictureCopy")
        val haptics = object : androidx.compose.ui.hapticfeedback.HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: androidx.compose.ui.hapticfeedback.HapticFeedbackType) = Unit
        }
        val copy = type.declaredConstructors.single().apply { isAccessible = true }.newInstance("Copy image", anchor, haptics)

        // Offset is a Kotlin value class; invoke its mangled methods using their actual JVM signatures.
        fun invoke(name: String, vararg args: Any?) = type.declaredMethods.single { it.name.substringBefore('-') == name && !it.name.endsWith("\$default") }
            .apply { isAccessible = true }.invoke(copy, *args)
        val origin = androidx.compose.ui.geometry.Offset(0f, -100f)
        val press = androidx.compose.ui.geometry.Rect(40f, 110f, 88f, 158f)
        invoke("open", press, origin)
        val frame = androidx.compose.ui.geometry.Rect(0f, 100f, 360f, 300f)
        invoke("follow", frame, androidx.compose.ui.geometry.Offset(0f, -130f).packedValue)
        assertEquals(androidx.compose.ui.geometry.Rect(40f, 100f, 88f, 128f), anchor.value, "followed press escaped visible frame")
        invoke("follow", frame, androidx.compose.ui.geometry.Offset(0f, -200f).packedValue)
        assertNull(anchor.value, "empty press intersection must dismiss")
        invoke("open", frame, null)
        val moved = androidx.compose.ui.geometry.Rect(0f, 100f, 360f, 280f)
        invoke("follow", moved, androidx.compose.ui.geometry.Offset(0f, -220f).packedValue)
        assertEquals(moved, anchor.value, "assistive fallback must follow visible image bounds")
    }

    @Test
    fun chatStillScrollsAfterDismissingTheNativeToolbar() {
        val scroll = ScrollState(0)
        var opened = false
        compose.setContent {
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                CompositionLocalProvider(
                    LocalMediaLoader provides { png },
                    LocalOpenImage provides { opened = true },
                ) {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        AssistantReply(
                            ChatMessage.Assistant(key = "reply", text = "![Chart](/fixture/chart.png)"),
                            onBranch = null, onRegenerate = null, last = true,
                        )
                        Box(Modifier.height(1200.dp))
                    }
                }
            }
        }
        compose.waitUntilExactlyOneExists(hasContentDescription("chart.png"), 5_000)
        val image = compose.onNodeWithContentDescription("chart.png")
        image.performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val bounds = image.fetchSemanticsNode().boundsInRoot
        dispatchTap(compose.activity.window, bounds.center.x, bounds.center.y + windowTop())
        assertNull(nativeCopyAction())
        image.performTouchInput { swipeUp() }
        assertTrue(scroll.value > 0, "fresh swipe did not scroll")
        assertFalse(opened, "swipe opened the viewer")
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun viewerSameImageDismissalDoesNotBecomeATapAndFreshDoubleTapAndPinchStillZoom() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)
        val window = viewerWindow()
        val original = window.callback
        val image = compose.onNodeWithContentDescription(VIEWER)
        image.performTouchInput { longClick(androidx.compose.ui.geometry.Offset(60f, 300f)) }
        assertNotNull(nativeCopyAction())
        dispatchTap(window, 180f, 360f)
        assertNull(nativeCopyAction())
        assertTrue(window.callback === original)
        assertEquals(android.graphics.Color.BLACK, viewerPixel(window, 180, 220))
        // A swallowed dismissal must not become the first half of a double-tap.
        dispatchTap(window, 180f, 360f)
        compose.mainClock.advanceTimeBy(80)
        assertEquals(android.graphics.Color.BLACK, viewerPixel(window, 180, 220))
        compose.mainClock.advanceTimeBy(500)
        image.performTouchInput { doubleClick() }
        compose.waitForIdle()
        assertEquals(android.graphics.Color.RED, viewerPixel(window, 180, 220), "fresh double-tap did not zoom")
        captureMenu("viewer-double-tap-after-dismiss.png")
        image.performTouchInput { doubleClick() }
        assertEquals(android.graphics.Color.BLACK, viewerPixel(window, 180, 220), "double-tap did not reset")
        image.performTouchInput {
            pinch(
                androidx.compose.ui.geometry.Offset(90f, 360f), androidx.compose.ui.geometry.Offset(270f, 360f),
                androidx.compose.ui.geometry.Offset(30f, 360f), androidx.compose.ui.geometry.Offset(330f, 360f),
            )
        }
        assertEquals(android.graphics.Color.RED, viewerPixel(window, 180, 220), "pinch did not zoom")
    }

    private fun viewerPixel(window: android.view.Window, x: Int, y: Int): Int = compose.runOnIdle {
        val root = window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        bitmap.getPixel(x, y).also { bitmap.recycle() }
    }

    @Test
    fun viewerNativeToolbarAnchorsAtOffCenterPress() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)
        val press = androidx.compose.ui.geometry.Offset(60f, 300f)
        compose.onNodeWithContentDescription(VIEWER).performTouchInput { longClick(press) }
        assertNextTo(androidx.compose.ui.geometry.Rect(press, 24f), assertNotNull(nativeCopyAction()))
        captureMenu("viewer-off-center.png")
    }

    @Test
    fun aLongPressOnAReplyPictureOpensItsMenuAndOnlyCopyFillsTheClipboard() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)

        compose.onNodeWithContentDescription(PREVIEW).performTouchInput { longClick() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        compose.onNodeWithText("Copy image").assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip(), "a long press alone copied")
        captureMenu("inline-copy-image-menu.png")
        // The long press didn't also open the viewer.
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()

        tapNativeCopy(copy)
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())
        assertNull(nativeCopyAction(), "the toolbar stayed after Copy")
        // Android 13 and later confirm a copy themselves.
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun inlineImageGeometryDoesNotChangeWhileItsMenuOpensAndDismisses() {
        showAssistantReply("Above.\n\n![Chart](/fixture/chart.png)")
        compose.waitUntilExactlyOneExists(hasContentDescription("chart.png"), 5_000)
        val image = compose.onNodeWithContentDescription("chart.png")
        compose.waitForIdle()
        val before = image.fetchSemanticsNode().boundsInRoot
        captureMenu("inline-before.png")
        image.performTouchInput { longClick() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        compose.waitForIdle()
        val opened = image.fetchSemanticsNode().boundsInRoot
        // Touch anchors by the press; assistive activation below still uses the picture bounds.
        assertNextTo(androidx.compose.ui.geometry.Rect(before.center + androidx.compose.ui.geometry.Offset(0f, windowTop().toFloat()), 24f), copy)
        captureMenu("inline-open.png")
        // The floating toolbar takes no focus, so Back reaches the activity; it ends the toolbar without copying.
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            decor.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            decor.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
        assertNull(nativeCopyAction(), "Back left the toolbar up")
        val dismissed = image.fetchSemanticsNode().boundsInRoot
        captureMenu("inline-dismissed.png")
        System.getProperty("rtl.geometry")?.let { File(it, "inline-geometry.txt").writeText("before=$before\nopen=$opened\ndismissed=$dismissed\n") }
        assertFalse(clipboard.hasPrimaryClip())
        assertEquals(before, opened, "opening the popup moved the image")
        assertEquals(before, dismissed, "dismissing the popup moved the image")
    }

    @Test
    fun aLongPressInTheViewerOpensItsMenuAndOnlyCopyFillsTheClipboard() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)

        compose.onNodeWithContentDescription(VIEWER).performTouchInput { longClick() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        compose.onNodeWithText("Copy image").assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip(), "a long press alone copied")
        captureMenu("viewer-copy-image-menu.png")

        tapNativeCopy(copy)
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())
        assertNull(nativeCopyAction(), "the toolbar stayed after Copy")
        // The viewer stays open on its picture, and assistive input can open the same toolbar.
        compose.onNodeWithContentDescription(VIEWER).assertExists()
        val copiedUri = clipboard.primaryClip!!.getItemAt(0).uri
        viewerLongClickAction().performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        assertNotNull(nativeCopyAction(), "assistive long click opened no toolbar")
        assertEquals(copiedUri, clipboard.primaryClip!!.getItemAt(0).uri)
    }

    @Test
    fun theViewersToolbarSitsByTheFittedPictureAndEndsWithTheViewer() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)
        val window = viewerWindow()
        val original = window.callback

        // Assistive input has no press point, so the toolbar anchors to the picture as fitted (2000x1200 in a
        // 360x720 screen leaves 216 px of picture between black bars), not to the full-screen container.
        viewerLongClickAction().performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        assertNextTo(androidx.compose.ui.geometry.Rect(0f, 252f, 360f, 468f), copy)
        captureMenu("viewer-fitted-anchor.png")

        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
        assertNull(nativeCopyAction(), "the toolbar outlived the viewer")
        assertTrue(window.callback === original, "viewer disposal did not restore its exact callback")
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun theViewersSaveTellsItsResultInANativeToast() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)

        var publish = true
        var refuse = false
        val savedFile = File(app.cacheDir, "explicit-image-save.png")
        val savedUri = Uri.parse("content://media/external_primary/images/media/1")
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri {
                check(!refuse) { "storage refused" }
                return savedUri
            }
            override fun openFile(uri: Uri, mode: String) = ParcelFileDescriptor.open(
                savedFile, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY,
            )
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = if (publish) 1 else 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                savedFile.delete()
                return 1
            }
        }
        provider.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        assertNull(ShadowToast.getLatestToast(), "background preview loading must not toast")
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() != null }
        assertEquals("Saved to Pictures/Kyllene", ShadowToast.getTextOfLatestToast())
        assertContentEquals(png, savedFile.readBytes())
        compose.onNodeWithText("Saved to Pictures/Kyllene").assertDoesNotExist()

        // Writing bytes without publishing the pending row is a failure, not a successful download.
        publish = false
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == "Couldn’t save Chart viewer.png." }
        assertFalse(savedFile.exists())
        compose.onNodeWithText("Couldn’t save Chart viewer.png.").assertDoesNotExist()

        refuse = true
        ShadowToast.reset()
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == "Couldn’t save Chart viewer.png." }
    }

    @Test
    fun copyUnderATextOnlyReplyCopiesItsTextAtOnce() {
        val requests = showAssistantReply("Here is the answer.")

        copyButton().performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertEquals("Here is the answer.", clipboard.primaryClip!!.getItemAt(0).text.toString())
        compose.onNodeWithText("Copy text").assertDoesNotExist()
        assertEquals(emptyList(), requests)
    }

    @Test
    fun copyUnderAPictureOnlyReplyCopiesThePicturesOwnFileAtOnce() {
        showAssistantReply("![Chart](/fixture/chart.png)")
        compose.waitUntilExactlyOneExists(hasContentDescription("chart.png"), 5_000)

        copyButton().performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())
        compose.onNodeWithText("Copy image").assertDoesNotExist()
    }

    @Test
    fun copyUnderTextAndAPictureAsksWhichAndCopiesOnlyThePick() {
        showAssistantReply("Here it is.\n\n![Chart](/fixture/chart.png)")
        compose.waitUntilExactlyOneExists(hasContentDescription("chart.png"), 5_000)

        copyButton().performClick()
        compose.onNodeWithText("Copy text").assertExists()
        compose.onNodeWithText("Copy image").assertExists()
        assertFalse(clipboard.hasPrimaryClip(), "opening the menu copied")
        captureMenu("reply-copy-mixed-menu.png")

        compose.onNodeWithText("Copy image").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())

        copyButton().performClick()
        compose.onNodeWithText("Copy text").performClick()
        compose.waitUntil(5_000) { clipboard.primaryClip?.getItemAt(0)?.text != null }
        // The picture's Markdown was taken out of the text, so only the words are copied.
        assertEquals("Here it is.", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun copyUnderSeveralPicturesOffersEachByThumbnailAndCopiesThePickedSource() {
        showAssistantReply("Two takes.\n\n![First](/one/chart.png)\n\n![Second](/two/chart.png)")
        copyButton().performClick()
        compose.onNodeWithText("Copy text").assertExists()
        // Both pictures are called chart.png; their place in the reply (and their thumbnail) tells them apart.
        compose.onNodeWithContentDescription("Copy image 1: chart.png").assertExists()
        compose.onNodeWithContentDescription("Copy image 2: chart.png").assertExists()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(REPLY_COPY_THUMBNAIL_TAG), useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        assertFalse(clipboard.hasPrimaryClip(), "opening the menu copied")
        assertEquals(2, compose.onAllNodes(androidx.compose.ui.test.hasText("Copy chart.png")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Copy image 1: chart.png").assertDoesNotExist()
        val textBounds = compose.onNodeWithText("Copy text", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val imageBounds = compose.onAllNodes(androidx.compose.ui.test.hasText("Copy chart.png"), useUnmergedTree = true).fetchSemanticsNodes()
        imageBounds.forEach { assertEquals(textBounds.left, it.boundsInRoot.left, "menu text leading edges") }
        captureMenu("reply-copy-several-menu.png")

        compose.onNodeWithContentDescription("Copy image 2: chart.png").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(secondPng, clippedBytes())
    }

    @Test
    fun aBlockedWebPictureIsNotFetchedForTheMenuAndCopyingItAsksFirst() {
        var opened: ViewerImage? = null
        val requests = showAssistantReply("Look.\n\n![Pic](https://pictures.example/pic.png)") { opened = it }
        compose.onNodeWithText("Picture from pictures.example").assertExists()

        copyButton().performClick()
        compose.onNodeWithText("Copy image").assertExists()
        compose.waitForIdle()
        assertEquals(emptyList(), requests, "the menu fetched a picture the user hasn't allowed")

        compose.onNodeWithText("Copy image").performClick()
        compose.waitForIdle()
        assertEquals(emptyList(), requests, "copying fetched a picture the user hasn't allowed")
        assertFalse(clipboard.hasPrimaryClip())
        // It opens the picture where the user can allow it, the reply's own consent.
        val gallery = assertNotNull(opened?.gallery)
        assertEquals(WEB_PICTURE, opened?.source)
        assertEquals(WEB_PICTURE, gallery.selected.source)
        assertFalse(gallery.canLoad(gallery.selected))

        // Allowed in the reply, it copies from the same state.
        compose.onNodeWithText("Picture from pictures.example").performClick()
        copyButton().performClick()
        compose.onNodeWithText("Copy image").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())
    }

    @Test
    fun openingASeveralPictureMenuDoesNotFetchABlockedWebThumbnail() {
        val requests = showAssistantReply("Two pictures.\n\n![Local](/fixture/chart.png)\n\n![Web]($WEB_PICTURE)")
        copyButton().performClick()
        compose.onNodeWithContentDescription("Copy image 1: chart.png").assertExists()
        compose.onNodeWithContentDescription("Copy image 2: pic.png").assertExists()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(REPLY_COPY_THUMBNAIL_TAG), useUnmergedTree = true).fetchSemanticsNodes().size == 2
        }
        compose.waitForIdle()
        assertFalse(WEB_PICTURE in requests, "the menu thumbnail fetched a blocked web picture")
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun aStreamingReplyHasNoCopy() {
        showAssistantReply("Here it is.\n\n![Chart](/fixture/chart.png)", streaming = true)
        compose.waitForIdle()
        compose.onNode(copyMatcher).assertDoesNotExist()
    }

    private val secondPng: ByteArray = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        .apply { eraseColor(android.graphics.Color.BLUE) }
        .let { bitmap -> ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }

    private val copyMatcher = hasContentDescription("Copy") and hasClickAction()

    private fun copyButton() = compose.onNode(copyMatcher)

    /** Shows a finished reply as the chat does; returns the sources asked of the loader. */
    private fun showAssistantReply(
        text: String,
        streaming: Boolean = false,
        onOpen: (ViewerImage) -> Unit = {},
    ): List<String> {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val bytes = mapOf("/fixture/chart.png" to png, "/one/chart.png" to png, "/two/chart.png" to secondPng, WEB_PICTURE to png)
        compose.setContent {
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                CompositionLocalProvider(
                    LocalMediaLoader provides { source -> requests += source; bytes[source] },
                    LocalOpenImage provides onOpen,
                ) {
                    AssistantReply(
                        ChatMessage.Assistant(key = "reply", text = text, streaming = streaming),
                        onBranch = null,
                        onRegenerate = null,
                        last = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        return requests
    }

    private fun captureMenu(name: String) {
        System.getProperty("rtl.geometry")?.let { directory ->
            val file = File(directory, name).apply { parentFile!!.mkdirs() }
            compose.waitForIdle()
            compose.runOnIdle {
                val views = WindowInspector.getGlobalWindowViews()
                val bitmap = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                views.forEach { view ->
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    canvas.save()
                    canvas.translate(location[0].toFloat(), location[1].toFloat())
                    view.draw(canvas)
                    canvas.restore()
                }
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
    }

    private fun viewerLongClickAction() = compose.onNode(
        androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick) and
            androidx.compose.ui.test.hasAnyDescendant(hasContentDescription(VIEWER)),
    )

    private fun windowTop(): Int = compose.runOnIdle {
        IntArray(2).also(compose.activity.window.decorView.findViewById<View>(android.R.id.content)::getLocationOnScreen)[1]
    }

    /**
     * The clickable Copy image item of the platform's floating toolbar. It lives in its own popup window, outside
     * Compose semantics, so it's found among the window views; null when no such toolbar is showing.
     */
    private fun nativeCopyAction(): View? {
        compose.waitForIdle()
        return compose.runOnIdle {
            WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { shownText(it, "Copy image") }
                ?.let { label -> generateSequence(label) { it.parent as? View }.firstOrNull(View::isClickable) }
        }
    }

    private fun shownText(view: View, text: String): View? = when {
        view is TextView && view.text.toString() == text && view.isShown -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { shownText(view.getChildAt(it), text) }
        else -> null
    }

    /** The toolbar is just above or below [anchor] (screen pixels) and overlaps it sideways. */
    private fun assertNextTo(anchor: androidx.compose.ui.geometry.Rect, item: View) {
        val (left, top, right, bottom) = compose.runOnIdle {
            val at = IntArray(2).also(item.rootView::getLocationOnScreen)
            listOf(at[0], at[1], at[0] + item.rootView.width, at[1] + item.rootView.height).map(Int::toFloat)
        }
        System.getProperty("rtl.geometry")?.let {
            File(it, "toolbar-anchor.txt").apply { parentFile!!.mkdirs() }.appendText("anchor=$anchor toolbar=[$left, $top, $right, $bottom]\n")
        }
        // The toolbar's popup includes a shadow margin, so allow some slack around the anchor's edge.
        val slack = 64f
        val above = bottom in (anchor.top - slack)..(anchor.top + slack)
        val below = top in (anchor.bottom - slack)..(anchor.bottom + slack)
        assertTrue(above || below, "toolbar [$top, $bottom] isn't next to $anchor")
        assertTrue(right > anchor.left && left < anchor.right, "toolbar [$left, $right] doesn't overlap $anchor")
    }

    private fun clippedBytes(): ByteArray {
        val uri = clipboard.primaryClip!!.getItemAt(0).uri
        return app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
    }

    private fun showReply() {
        compose.setContent {
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                var viewer by remember { mutableStateOf<ViewerImage?>(null) }
                CompositionLocalProvider(
                    LocalMediaLoader provides { png },
                    LocalOpenImage provides { viewer = ViewerImage(VIEWER, source = it.source) },
                ) {
                    ReplyMediaList(listOf(ReplyMedia("/fixture/chart.png", PREVIEW, isImage = true)))
                    viewer?.let { ImageViewer(it) { viewer = null } }
                }
            }
        }
    }

    private companion object {
        const val PREVIEW = "Chart preview"
        const val VIEWER = "Chart viewer"
        const val WEB_PICTURE = "https://pictures.example/pic.png"
    }
}

/**
 * The app's manifest declares the attachments provider and its folders, which this library's tests don't have; a
 * plain file address stands in for its content address (androidApp's ImageClipboardTest covers the real one).
 */
@Implements(FileProvider::class)
class ShadowAttachmentsProvider {
    companion object {
        @JvmStatic
        @Implementation
        fun getUriForFile(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") authority: String, file: File): Uri =
            Uri.fromFile(file)
    }
}
