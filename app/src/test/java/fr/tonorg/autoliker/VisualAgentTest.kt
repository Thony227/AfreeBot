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
            listOf(VisualIconCandidate(VisualIconKind.HEART, FrameBounds(100, 100, 140, 140), 0.91f, false)),
            listOf(VisibleControl("button", FrameBounds(90, 90, 150, 150), true))
        )
        assertEquals(AgentIntent.LIKE, decision.intent)
        assertEquals(FrameBounds(90, 90, 150, 150), decision.target)
        assertEquals(FrameBounds(100, 100, 140, 140), decision.anchor)
    }

    @Test
    fun selectsTheSmallestLiveClickableRectangleContainingTheHeartAcrossScales() {
        val heart = FrameBounds(500, 900, 548, 948)
        val broadContainer = VisibleControl("container", FrameBounds(430, 820, 620, 1040), true)
        val actualButton = VisibleControl("button", FrameBounds(488, 888, 560, 960), true)
        val decision = VisualAgent.decide(
            SceneKind.SHORTS_FEED,
            listOf(VisualIconCandidate(VisualIconKind.HEART, heart, 0.93f, false)),
            listOf(broadContainer, actualButton)
        )
        assertEquals(AgentIntent.LIKE, decision.intent)
        assertEquals(actualButton.bounds, decision.target)
        assertEquals(heart, decision.anchor)
    }

    @Test
    fun doesNotAssociateAHeartWithANearbyButNonContainingControl() {
        val decision = VisualAgent.decide(
            SceneKind.SHORTS_FEED,
            listOf(VisualIconCandidate(VisualIconKind.HEART, FrameBounds(500, 900, 548, 948), 0.93f, false)),
            listOf(VisibleControl("nearby", FrameBounds(570, 900, 640, 970), true))
        )
        assertEquals(AgentIntent.ABSTAIN, decision.intent)
    }

    @Test
    fun refusesToLikeWhenVisualAndAccessibilityStatesConflict() {
        val decision = VisualAgent.decide(
            SceneKind.SHORTS_FEED,
            listOf(VisualIconCandidate(VisualIconKind.HEART, FrameBounds(100, 100, 140, 140), 0.91f, false)),
            listOf(VisibleControl("button", FrameBounds(90, 90, 150, 150), true, selected = true))
        )
        assertEquals(AgentIntent.ABSTAIN, decision.intent)
    }

    @Test
    fun refusesToActOnAnIconInAnUnknownScene() {
        val decision = VisualAgent.decide(
            SceneKind.UNKNOWN,
            listOf(VisualIconCandidate(VisualIconKind.HEART, FrameBounds(100, 100, 140, 140), 0.91f, false)),
            listOf(VisibleControl("button", FrameBounds(90, 90, 150, 150), true))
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
