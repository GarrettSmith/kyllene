package dev.hermeskotlin.ui.chat

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.chat.ChatMessage
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.hermesTheme
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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

/**
 * A long press on a picture opens the platform's floating Copy image toolbar and leaves the clipboard alone; only Copy puts the picture's own file
 * (not the address, not the downscaled preview) on the clipboard.
 */
class ImageCopyTest : ImageCopyHarness() {
    @Test
    fun outsideNativeToolbarTapIsSwallowedBeforeInlineClickAndNextTapStillOpens() {
        val image = showReply()
        val window = compose.activity.window
        val activity = window.callback
        val delivered = mutableListOf<Int>()
        val traced = object : Window.Callback by activity {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                delivered += event.actionMasked
                return activity.dispatchTouchEvent(event)
            }
        }
        compose.runOnIdle { window.callback = traced }
        image.performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val bounds = image.fetchSemanticsNode().boundsInRoot
        dispatchTap(window.decorView, bounds.center.x, bounds.center.y + windowTop())
        assertNull(nativeCopyAction(), "outside tap did not dismiss native toolbar")
        assertEquals(emptyList(), delivered, "dismissal reached Activity/Compose")
        assertTrue(window.callback === traced, "original window callback was not restored")
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip())
        dispatchTap(window.decorView, bounds.center.x, bounds.center.y + windowTop())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), delivered)
        compose.onNodeWithContentDescription(VIEWER).assertExists()
    }

    @Test
    fun dismissalOwnsTheWholeGestureAcrossRecompositionAndCancelRestoresDispatch() {
        val image = showReply()
        val window = compose.activity.window
        val original = window.callback
        val point = image.fetchSemanticsNode().boundsInRoot.translate(0f, windowTop().toFloat()).center
        for (terminal in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            image.performTouchInput { longClick() }
            assertNotNull(nativeCopyAction())
            val down = SystemClock.uptimeMillis()
            dispatchMotion(window, MotionEvent.ACTION_DOWN, down, point)
            assertNotNull(nativeCopyAction(), "DOWN must reserve the gesture without dismissing")
            assertTrue(window.callback !== original, "callback restored before gesture ended")
            dispatchMotion(window, MotionEvent.ACTION_MOVE, down, point)
            dispatchMotion(window, terminal, down, point)
            if (terminal == MotionEvent.ACTION_CANCEL) {
                assertNotNull(nativeCopyAction(), "CANCEL must leave BackHandler active")
                dispatchBack(window)
            }
            assertNull(nativeCopyAction())
            assertTrue(window.callback === original, "callback not restored at gesture end")
            compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
        }
        dispatchTap(window.decorView, point.x, point.y)
        compose.onNodeWithContentDescription(VIEWER).assertExists()
    }

    @Test
    fun viewerBackDismissesOnlyTheToolbarWithOrWithoutACancelledGesture() {
        val image = openViewer()
        val window = viewerWindow()
        val original = window.callback
        for (cancelGesture in listOf(false, true)) {
            image.performTouchInput { longClick() }
            assertNotNull(nativeCopyAction())
            if (cancelGesture) cancelOutsideTouch(window)
            dispatchBack(window)
            assertNull(nativeCopyAction())
            image.assertExists()
            assertTrue(window.callback === original)
            assertFalse(clipboard.hasPrimaryClip())
        }
    }

    @Test
    fun cancelledOutsideGestureThenBackDoesNotReachTheActivityScreen() {
        var screenBacks = 0
        val image = showReply { screenBacks++ }
        val window = compose.activity.window
        val original = window.callback
        image.performTouchInput { longClick() }
        cancelOutsideTouch(window)
        dispatchBack(window)
        assertEquals(0, screenBacks, "Back escaped the toolbar")
        assertNull(nativeCopyAction())
        assertTrue(window.callback === original)
        dispatchBack(window)
        assertEquals(1, screenBacks, "screen Back handler was not restored")
    }

    private fun cancelOutsideTouch(window: Window) {
        val down = SystemClock.uptimeMillis()
        dispatchMotion(window, MotionEvent.ACTION_DOWN, down)
        // Flush recomposition before Back, as when the system claims an edge swipe.
        dispatchMotion(window, MotionEvent.ACTION_CANCEL, down)
    }

    private fun dispatchMotion(window: Window, action: Int, down: Long, at: Offset = Offset(180f, 120f)) {
        compose.runOnIdle {
            window.decorView.sendMotion(action, at, down, SystemClock.uptimeMillis())
        }
        compose.waitForIdle()
    }

    private fun dispatchBack(window: Window) {
        compose.runOnIdle {
            window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
    }

    @Test
    fun reentrantStartWhileSwallowingRestoresExactCallbackOnFinishAndDisposal() {
        showReply()
        val window = compose.activity.window
        val original = window.callback
        // Exercise the private lifecycle directly: an assistive reopen can run between touch events.
        val type = Class.forName("dev.hermeskotlin.ui.chat.FloatingCopyBar")
        val constructor = type.declaredConstructors.single().apply { isAccessible = true }
        var dismissals = 0
        fun newBar() = compose.runOnIdle {
            constructor.newInstance(window.decorView.findViewById<View>(android.R.id.content),
                { "Copy image" }, { Rect(80f, 180f, 128f, 228f) }, {}, { dismissals++ })
        }
        val bar = newBar()
        fun call(name: String, target: Any = bar) = compose.runOnIdle {
            type.getDeclaredMethod(name).apply { isAccessible = true }.invoke(target)
        }
        for (dispose in listOf(false, true)) {
            call("start")
            val wrapper = window.callback
            val down = SystemClock.uptimeMillis()
            dispatchMotion(window, MotionEvent.ACTION_DOWN, down)
            call("finish")
            call("start")
            assertTrue(window.callback === wrapper, "reopen chained its own interceptor")
            if (dispose) call("dispose") else {
                dispatchMotion(window, MotionEvent.ACTION_UP, down)
                call("finish")
            }
            assertTrue(window.callback === original, "exact original callback not restored")
        }
        // If the platform ends the mode mid-gesture, the reserved UP only restores dispatch.
        call("start")
        val down = SystemClock.uptimeMillis()
        dispatchMotion(window, MotionEvent.ACTION_DOWN, down)
        compose.runOnIdle {
            (type.getDeclaredField("mode").apply { isAccessible = true }.get(bar) as android.view.ActionMode).finish()
        }
        val ended = dismissals
        dispatchMotion(window, MotionEvent.ACTION_UP, down)
        assertEquals(ended, dismissals, "UP dismissed an already-ended toolbar twice")
        assertTrue(window.callback === original)

        call("start")
        val wrapper = window.callback
        val nextDown = SystemClock.uptimeMillis()
        dispatchMotion(window, MotionEvent.ACTION_DOWN, nextDown)
        val second = newBar()
        call("start", second)
        call("dispose")
        assertTrue(window.callback === wrapper, "another image wrapped or detached the active interceptor")
        dispatchMotion(window, MotionEvent.ACTION_UP, nextDown)
        assertNull(nativeCopyAction())
        assertTrue(window.callback === original)
    }

    @Test
    fun viewerOutsideTapDoesNotCloseAndNextTapWorks() {
        val image = openViewer()
        val window = viewerWindow()
        val originalCallback = window.callback
        image.performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val close = compose.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot.center
        dispatchTap(window.decorView, close.x, close.y)
        assertNull(nativeCopyAction())
        assertTrue(window.callback === originalCallback, "exact original callback was not restored")
        compose.onNodeWithContentDescription(VIEWER).assertExists()
        assertFalse(clipboard.hasPrimaryClip())
        dispatchTap(window.decorView, close.x, close.y)
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()
    }

    private fun viewerWindow(): Window = compose.runOnIdle {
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
        val image = showReply()
        val bounds = image.fetchSemanticsNode().boundsInRoot.translate(0f, windowTop().toFloat())
        val press = Offset(60f, 54f)
        image.performTouchInput { longClick(press) }
        assertNextTo(Rect(bounds.topLeft + press, 24f), assertNotNull(nativeCopyAction()))
        dispatchTap(compose.activity.window.decorView, bounds.center.x, bounds.center.y)
        image.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        assertNextTo(bounds, assertNotNull(nativeCopyAction()))
    }

    @Test
    fun partiallyClippedInlineImageUsesItsUnclippedPressOriginAndFollowsScroll() {
        val scroll = ScrollState(0)
        val portrait = pngFixture(1200, 2000, Color.BLUE)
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
        val image = awaitImage(PREVIEW)
        compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(300) } }
        val original = compose.activity.window.callback
        val bounds = image.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.height < 200f, "fixture image was not clipped")
        val press = Offset(60f, 60f)
        image.performTouchInput { longClick(press) }
        val point = bounds.topLeft + press + Offset(0f, windowTop().toFloat())
        val copy = assertNotNull(nativeCopyAction())
        assertNextTo(Rect(point, 24f), copy)

        val before = compose.runOnIdle { IntArray(2).also(copy.rootView::getLocationOnScreen)[1] }
        compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(320) } }
        compose.waitForIdle()
        val after = compose.runOnIdle { IntArray(2).also(copy.rootView::getLocationOnScreen)[1] }
        assertEquals(before - 20, after, "touch anchor did not follow the unclipped image origin")

        // The picture is still partly visible, but the pressed region has left its clipped frame.
        compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(420) } }
        compose.waitForIdle()
        assertTrue(image.fetchSemanticsNode().boundsInRoot.height > 0f)
        assertNull(nativeCopyAction())
        assertTrue(compose.activity.window.callback === original, "empty anchor only hid the popup instead of dismissing it")
    }

    @Test
    fun followedPressAnchorIsClippedToVisibleFrameAndDismissesWhenEmpty() {
        val copy = PictureCopy("Copy image", object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
        }) {}
        val origin = Offset(0f, -100f)
        val press = Rect(40f, 110f, 88f, 158f)
        copy.open(press, origin)
        val frame = Rect(0f, 100f, 360f, 300f)
        copy.follow(frame, Offset(0f, -130f))
        assertEquals(Rect(40f, 100f, 88f, 128f), copy.anchor, "followed press escaped visible frame")
        copy.follow(frame, Offset(0f, -200f))
        assertNull(copy.anchor, "empty press intersection must dismiss")
        copy.open(frame, null)
        val moved = Rect(0f, 100f, 360f, 280f)
        copy.follow(moved, Offset(0f, -220f))
        assertEquals(moved, copy.anchor, "assistive fallback must follow visible image bounds")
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
        val image = awaitImage("chart.png")
        image.performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val bounds = image.fetchSemanticsNode().boundsInRoot
        dispatchTap(compose.activity.window.decorView, bounds.center.x, bounds.center.y + windowTop())
        assertNull(nativeCopyAction())
        image.performTouchInput { swipeUp() }
        assertTrue(scroll.value > 0, "fresh swipe did not scroll")
        assertFalse(opened, "swipe opened the viewer")
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun viewerSameImageDismissalDoesNotBecomeATapAndFreshDoubleTapAndPinchStillZoom() {
        val image = openViewer()
        val window = viewerWindow()
        val original = window.callback
        val press = Offset(60f, 300f)
        image.performTouchInput { longClick(press) }
        assertNextTo(Rect(press, 24f), assertNotNull(nativeCopyAction()))
        dispatchTap(window.decorView, 180f, 360f)
        assertNull(nativeCopyAction())
        assertTrue(window.callback === original)
        assertEquals(Color.BLACK, viewerPixel(window, 180, 220), "dismissal zoomed the viewer")
        // A swallowed dismissal must not become the first half of a double-tap.
        dispatchTap(window.decorView, 180f, 360f)
        compose.mainClock.advanceTimeBy(80)
        assertEquals(Color.BLACK, viewerPixel(window, 180, 220), "dismissal was counted as a tap")
        compose.mainClock.advanceTimeBy(500)
        image.performTouchInput { doubleClick() }
        compose.waitForIdle()
        assertEquals(Color.RED, viewerPixel(window, 180, 220), "fresh double-tap did not zoom")

        image.performTouchInput { doubleClick() }
        assertEquals(Color.BLACK, viewerPixel(window, 180, 220), "double-tap did not reset")
        image.performTouchInput {
            pinch(
                Offset(90f, 360f), Offset(270f, 360f),
                Offset(30f, 360f), Offset(330f, 360f),
            )
        }
        assertEquals(Color.RED, viewerPixel(window, 180, 220), "pinch did not zoom")
    }

    private fun viewerPixel(window: Window, x: Int, y: Int): Int = compose.runOnIdle {
        val root = window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        bitmap.getPixel(x, y).also { bitmap.recycle() }
    }

    @Test
    fun aLongPressOnAReplyPictureOpensItsMenuAndOnlyCopyFillsTheClipboard() {
        showReply().performTouchInput { longClick() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        compose.onNodeWithText("Copy image").assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip(), "a long press alone copied")

        // The long press didn't also open the viewer.
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()

        tapNativeCopy(copy)
        assertCopiedImage()
        assertNull(nativeCopyAction(), "the toolbar stayed after Copy")
        // Android 13 and later confirm a copy themselves.
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun inlineImageGeometryDoesNotChangeWhileItsMenuOpensAndDismisses() {
        showReply(asAssistant = true)
        val image = awaitImage("chart.png")
        compose.waitForIdle()
        val before = image.fetchSemanticsNode().boundsInRoot
        image.performTouchInput { longClick() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        compose.waitForIdle()
        assertEquals(before, image.fetchSemanticsNode().boundsInRoot, "opening the popup moved the image")
        assertNextTo(Rect(before.center + Offset(0f, windowTop().toFloat()), 24f), copy)
        // The floating toolbar takes no focus, so Back reaches the activity; it ends the toolbar without copying.
        dispatchBack(compose.activity.window)
        assertNull(nativeCopyAction(), "Back left the toolbar up")
        assertFalse(clipboard.hasPrimaryClip())
        assertEquals(before, image.fetchSemanticsNode().boundsInRoot, "dismissing the popup moved the image")
    }

    @Test
    fun aLongPressInTheViewerOpensItsMenuAndOnlyCopyFillsTheClipboard() {
        val image = openViewer()
        image.performTouchInput { longClick() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        compose.onNodeWithText("Copy image").assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip(), "a long press alone copied")

        tapNativeCopy(copy)
        assertCopiedImage()
        assertNull(nativeCopyAction(), "the toolbar stayed after Copy")
        // The viewer stays open on its picture, and assistive input can open the same toolbar.
        image.assertExists()
        val copiedUri = clipboard.primaryClip!!.getItemAt(0).uri
        viewerLongClickAction().performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        assertNotNull(nativeCopyAction(), "assistive long click opened no toolbar")
        assertEquals(copiedUri, clipboard.primaryClip!!.getItemAt(0).uri)
    }

    @Test
    fun theViewersToolbarSitsByTheFittedPictureAndEndsWithTheViewer() {
        val image = openViewer()
        val window = viewerWindow()
        val original = window.callback

        // Assistive input has no press point, so the toolbar anchors to the picture as fitted (2000x1200 in a
        // 360x720 screen leaves 216 px of picture between black bars), not to the full-screen container.
        viewerLongClickAction().performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        val copy = assertNotNull(nativeCopyAction(), "no floating Copy image toolbar")
        assertNextTo(Rect(0f, 252f, 360f, 468f), copy)

        compose.onNodeWithContentDescription("Close").performClick()
        image.assertDoesNotExist()
        assertNull(nativeCopyAction(), "the toolbar outlived the viewer")
        assertTrue(window.callback === original, "viewer disposal did not restore its exact callback")
        assertFalse(clipboard.hasPrimaryClip())
    }

    private fun viewerLongClickAction() = compose.onNode(
        androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick) and
            androidx.compose.ui.test.hasAnyDescendant(hasContentDescription(VIEWER)),
    )

    /** The toolbar is just above or below [anchor] (screen pixels) and overlaps it sideways. */
    private fun assertNextTo(anchor: Rect, item: View) {
        val (left, top, right, bottom) = compose.runOnIdle {
            val at = IntArray(2).also(item.rootView::getLocationOnScreen)
            listOf(at[0], at[1], at[0] + item.rootView.width, at[1] + item.rootView.height).map(Int::toFloat)
        }

        // The toolbar's popup includes a shadow margin, so allow some slack around the anchor's edge.
        val slack = 64f
        val above = bottom in (anchor.top - slack)..(anchor.top + slack)
        val below = top in (anchor.bottom - slack)..(anchor.bottom + slack)
        assertTrue(above || below, "toolbar [$top, $bottom] isn't next to $anchor")
        assertTrue(right > anchor.left && left < anchor.right, "toolbar [$left, $right] doesn't overlap $anchor")
    }

    private fun openViewer(): SemanticsNodeInteraction {
        showReply().performClick()
        return awaitImage(VIEWER)
    }

    private fun showReply(asAssistant: Boolean = false, onBack: (() -> Unit)? = null): SemanticsNodeInteraction {
        compose.setContent {
            if (onBack != null) BackHandler(onBack = onBack)
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                var viewer by remember { mutableStateOf<ViewerImage?>(null) }
                CompositionLocalProvider(
                    LocalMediaLoader provides { png },
                    LocalOpenImage provides { viewer = ViewerImage(VIEWER, source = it.source) },
                ) {
                    if (asAssistant) AssistantReply(
                        ChatMessage.Assistant(key = "reply", text = "Above.\n\n![Chart](/fixture/chart.png)"),
                        onBranch = null, onRegenerate = null, last = true,
                    ) else ReplyMediaList(listOf(ReplyMedia("/fixture/chart.png", PREVIEW, isImage = true)))
                    viewer?.let { ImageViewer(it) { viewer = null } }
                }
            }
        }
        return awaitImage(if (asAssistant) "chart.png" else PREVIEW)
    }

    private companion object {
        const val PREVIEW = "Chart preview"
        const val VIEWER = "Chart viewer"
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "w360dp-h720dp-mdpi",
    shadows = [ShadowAttachmentsProvider::class],
    instrumentedPackages = ["androidx.core.content"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ImageCopyHarness {
    protected val compose = createAndroidComposeRule<ComponentActivity>()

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

    protected val app get() = RuntimeEnvironment.getApplication()
    protected val clipboard get() = app.getSystemService(ClipboardManager::class.java)

    /** Wider than the inline preview's 1280 px edge, so a copy of the preview wouldn't match. */
    protected val png by lazy { pngFixture(2000, 1200, Color.RED) }

    protected fun pngFixture(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    protected fun assertCopiedImage(expected: ByteArray = png) {
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        val uri = clipboard.primaryClip!!.getItemAt(0).uri
        assertContentEquals(expected, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    protected fun awaitImage(description: String): SemanticsNodeInteraction {
        compose.waitUntilExactlyOneExists(hasContentDescription(description), 5_000)
        return compose.onNodeWithContentDescription(description)
    }

    protected fun dispatchTap(root: View, x: Float, y: Float) {
        compose.runOnIdle {
            val down = SystemClock.uptimeMillis()
            root.sendMotion(MotionEvent.ACTION_DOWN, Offset(x, y), down, down)
            root.sendMotion(MotionEvent.ACTION_UP, Offset(x, y), down, down + 20)
        }
        compose.waitForIdle()
    }

    protected fun View.sendMotion(action: Int, at: Offset, down: Long, time: Long) {
        val event = MotionEvent.obtain(down, time, action, at.x, at.y, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    protected fun windowTop(): Int = compose.runOnIdle {
        IntArray(2).also(compose.activity.window.decorView.findViewById<View>(android.R.id.content)::getLocationOnScreen)[1]
    }

    /**
     * The clickable Copy image item of the platform's floating toolbar. It lives in its own popup window, outside
     * Compose semantics, so it's found among the window views; null when no such toolbar is showing.
     */
    protected fun nativeCopyAction(): View? {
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
