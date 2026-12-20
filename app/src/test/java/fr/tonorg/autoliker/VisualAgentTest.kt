package fr.tonorg.autoliker

import org.junit.Assert.assertEquals
import org.junit.Test

class VisualAgentTest {
    @Test
    fun recognizesShortsWhenLiveTextHasVideoMetadata() {
        assertEquals(
            SceneKind.SHORTS_FEED,
            classifyScene(listOf("Shorts", "Untitled video", "1.9K", "Chaînes"))
        )
    }

    @Test
    fun doesNotAssumeShortsFromTheWordAlone() {
        assertEquals(SceneKind.UNKNOWN, classifyScene(listOf("Shorts")))
    }

    @Test
    fun recognizesAnExplicitEndOfFeedMessage() {
        assertEquals(SceneKind.END_OF_FEED, classifyScene(listOf("No more videos")))
    }

    @Test
    fun classifiesAPlayerWithViewMetadata() {
        assertEquals(
            SceneKind.VIDEO_PLAYER,
            classifyScene(listOf("Untitled video", "2.1K views", "Subscribe"))
        )
    }
}
