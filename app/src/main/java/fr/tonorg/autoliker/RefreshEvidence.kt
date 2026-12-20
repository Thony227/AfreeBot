package fr.tonorg.autoliker

/**
 * Evidence used after tapping the Shorts refresh control.
 *
 * A changing video frame is deliberately not sufficient: it changes during normal playback.
 * We only confirm a refresh when stable feed metadata (OCR) or the accessibility tree changes.
 */
internal data class RefreshEvidence(
    val textChanged: Boolean,
    val accessibilityChanged: Boolean,
    val pixelsChanged: Boolean
) {
    val confirmed: Boolean get() = textChanged || accessibilityChanged

    companion object {
        fun compare(
            beforeText: Long,
            afterText: Long,
            beforeAccessibility: Int,
            afterAccessibility: Int,
            beforePixels: Long,
            afterPixels: Long
        ): RefreshEvidence {
            val textChanged = beforeText != 0L && afterText != 0L && beforeText != afterText
            val accessibilityChanged = beforeAccessibility != 0 &&
                afterAccessibility != 0 &&
                beforeAccessibility != afterAccessibility
            val pixelsChanged = beforePixels != 0L && afterPixels != 0L && beforePixels != afterPixels
            return RefreshEvidence(textChanged, accessibilityChanged, pixelsChanged)
        }
    }
}
