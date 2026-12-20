package fr.tonorg.autoliker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshEvidenceTest {
    @Test
    fun changingVideoPixelsAloneDoesNotConfirmRefresh() {
        val result = RefreshEvidence.compare(
            beforeText = 10L, afterText = 10L,
            beforeAccessibility = 20, afterAccessibility = 20,
            beforePixels = 30L, afterPixels = 31L
        )
        assertTrue(result.pixelsChanged)
        assertFalse(result.confirmed)
    }

    @Test
    fun changedFeedMetadataConfirmsRefresh() {
        val result = RefreshEvidence.compare(
            beforeText = 10L, afterText = 11L,
            beforeAccessibility = 20, afterAccessibility = 20,
            beforePixels = 30L, afterPixels = 31L
        )
        assertTrue(result.textChanged)
        assertTrue(result.confirmed)
    }

    @Test
    fun changedAccessibilityTreeConfirmsRefresh() {
        val result = RefreshEvidence.compare(
            beforeText = 10L, afterText = 10L,
            beforeAccessibility = 20, afterAccessibility = 21,
            beforePixels = 30L, afterPixels = 31L
        )
        assertTrue(result.accessibilityChanged)
        assertTrue(result.confirmed)
    }

    @Test
    fun unavailableEvidenceDoesNotConfirmRefresh() {
        val result = RefreshEvidence.compare(
            beforeText = 0L, afterText = 0L,
            beforeAccessibility = 0, afterAccessibility = 0,
            beforePixels = 0L, afterPixels = 42L
        )
        assertFalse(result.confirmed)
    }
}
