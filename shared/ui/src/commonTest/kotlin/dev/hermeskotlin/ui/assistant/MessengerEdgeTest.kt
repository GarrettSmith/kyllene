package dev.hermeskotlin.ui.assistant

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MessengerEdgeTest {

    @Test
    fun revealGrowsTheStrokeInwardWithoutMovingItsDisplayEdge() {
        assertEquals(0f, edgeRevealWidth(28f, 0f))
        assertEquals(14f, edgeRevealWidth(28f, 0.5f))
        assertEquals(28f, edgeRevealWidth(28f, 1f))
        assertEquals(56f, edgeRevealWidth(28f, 2f))
        assertEquals(168f, edgeRevealWidth(28f, 6f))
        assertEquals(168f, edgeRevealWidth(28f, 12f))
        assertEquals(168f, edgeRevealWidth(28f, 20f))
        assertEquals(0f, edgeRevealWidth(28f, -1f))
    }


    @Test
    fun listeningWinsThenWorkThenTheAnswer() {
        assertEquals(EdgeMood.Listening, edgeMood(recording = true, transcribing = false, running = true, answered = true))
        assertEquals(EdgeMood.Working, edgeMood(recording = false, transcribing = true, running = false, answered = false))
        assertEquals(EdgeMood.Working, edgeMood(recording = false, transcribing = false, running = true, answered = true))
        assertEquals(EdgeMood.Answered, edgeMood(recording = false, transcribing = false, running = false, answered = true))
        assertEquals(EdgeMood.Idle, edgeMood(recording = false, transcribing = false, running = false, answered = false))
    }

    @Test
    fun theHeadIsBrightestAndTheTrailFadesBehindIt() {
        val heads = listOf(0.5f)
        assertEquals(1f, trailIntensity(0.5f, heads, tail = 0.2f))
        assertTrue(trailIntensity(0.45f, heads, 0.2f) > trailIntensity(0.35f, heads, 0.2f))
        // Ahead of the runner and past its tail, the edge is unlit.
        assertEquals(0f, trailIntensity(0.55f, heads, 0.2f))
        assertEquals(0f, trailIntensity(0.25f, heads, 0.2f))
    }

    @Test
    fun theHeadFallsOffContinuouslyOnBothSidesIncludingTheSweepSeam() {
        for (head in listOf(0f, 0.5f)) {
            val heads = listOf(head)
            assertEquals(1f, trailIntensity(head, heads, 0.32f))
            val samples = (-16..16).map { step ->
                trailIntensity((head + step / 720f + 1f) % 1f, heads, 0.32f)
            }
            assertTrue(samples.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.1f },
                "No near-full-brightness jump at the head or sweep seam: $samples")
            val sweepStops = (-2..4).map { step ->
                trailIntensity((head + step / 72f + 1f) % 1f, heads, 0.32f)
            }
            assertTrue(sweepStops.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.6f },
                "The renderer's 72-stop grid must resolve the leading shoulder: $sweepStops")
            assertEquals(0f, trailIntensity((head + 0.05f) % 1f, heads, 0.32f))
        }
    }

    @Test
    fun theTrailWrapsPastTheStart() {
        assertTrue(trailIntensity(0.95f, listOf(0.05f), tail = 0.2f) > 0f)
    }
}
