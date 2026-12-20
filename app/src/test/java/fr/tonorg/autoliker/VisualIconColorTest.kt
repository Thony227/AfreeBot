package fr.tonorg.autoliker

import org.junit.Assert.assertEquals
import org.junit.Test

class VisualIconColorTest {
    @Test
    fun orangeHeartMeansAlreadyLiked() {
        val result = VisualIconDetector.classifyHeartColorSamples(
            floatArrayOf(25f, 30f, 35f, 28f, 40f, 22f),
            floatArrayOf(0.8f, 0.7f, 0.9f, 0.6f, 0.75f, 0.8f),
            floatArrayOf(0.8f, 0.9f, 0.7f, 0.85f, 0.9f, 0.75f)
        )
        assertEquals(true, result)
    }

    @Test
    fun transparentHeartMeansNotYetLikedWhenNoOrangeIsPresent() {
        val result = VisualIconDetector.classifyHeartColorSamples(
            floatArrayOf(0f, 80f, 120f, 190f, 250f, 300f),
            floatArrayOf(0.1f, 0.2f, 0.3f, 0.1f, 0.2f, 0.1f),
            floatArrayOf(0.8f, 0.7f, 0.6f, 0.9f, 0.8f, 0.7f)
        )
        assertEquals(false, result)
    }

    @Test
    fun mixedOrangeSamplesRemainAmbiguous() {
        val result = VisualIconDetector.classifyHeartColorSamples(
            floatArrayOf(25f, 30f, 0f, 80f, 120f, 190f),
            floatArrayOf(0.8f, 0.7f, 0.1f, 0.2f, 0.3f, 0.1f),
            floatArrayOf(0.8f, 0.9f, 0.8f, 0.7f, 0.6f, 0.9f)
        )
        assertEquals(null, result)
    }
}
