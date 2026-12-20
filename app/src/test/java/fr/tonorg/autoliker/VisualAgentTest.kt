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
    fun onlyLikesAnOutlinedHeartMappedToCurrentClickableControl() {
        val decision = VisualAgent.decide(
            SceneKind.SHORTS_FEED,
            listOf(VisualIconCandidate(VisualIconKind.HEART, android.graphics.Rect(100, 100, 140, 140), 0.91f, false)),
            listOf(VisibleControl("button", android.graphics.Rect(90, 90, 150, 150), true))
        )
        assertEquals(AgentIntent.LIKE, decision.intent)
        assertEquals(android.graphics.Rect(90, 90, 150, 150), decision.target)
    }

    @Test
    fun refusesToLikeWhenVisualAndAccessibilityStatesConflict() {
        val decision = VisualAgent.decide(
            SceneKind.SHORTS_FEED,
            listOf(VisualIconCandidate(VisualIconKind.HEART, android.graphics.Rect(100, 100, 140, 140), 0.91f, false)),
            listOf(VisibleControl("button", android.graphics.Rect(90, 90, 150, 150), true, selected = true))
        )
        assertEquals(AgentIntent.ABSTAIN, decision.intent)
    }

    @Test
    fun refusesToActOnAnIconInAnUnknownScene() {
        val decision = VisualAgent.decide(
            SceneKind.UNKNOWN,
            listOf(VisualIconCandidate(VisualIconKind.HEART, android.graphics.Rect(100, 100, 140, 140), 0.91f, false)),
            listOf(VisibleControl("button", android.graphics.Rect(90, 90, 150, 150), true))
        )
        assertEquals(AgentIntent.ABSTAIN, decision.intent)
    }

    @Test
    fun classifiesAPlayerWithViewMetadata() {
        assertEquals(
            SceneKind.VIDEO_PLAYER,
            classifyScene(listOf("Untitled video", "2.1K views", "Subscribe"))
        )
    }
}
