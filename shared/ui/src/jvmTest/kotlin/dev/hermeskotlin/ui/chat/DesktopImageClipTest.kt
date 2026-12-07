package dev.hermeskotlin.ui.chat

import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopImageClipTest {
    @Test
    fun theClipIsThePictureAtItsFullSize() {
        // Wider than the viewer's 3072 px preview edge, so a copy of the preview would be smaller.
        val png = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(4000, 10, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()

        val clip = assertNotNull(imageClip(png))

        val image = clip.getTransferData(DataFlavor.imageFlavor) as Image
        assertEquals(4000, image.getWidth(null))
        assertEquals(10, image.getHeight(null))
    }

    @Test
    fun bytesThatArentAPictureMakeNoClip() {
        assertNull(imageClip("not a picture".encodeToByteArray()))
    }
}
