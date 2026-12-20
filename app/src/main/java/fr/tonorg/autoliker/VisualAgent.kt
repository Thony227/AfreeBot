package fr.tonorg.autoliker

/**
 * Semantic, frame-local view of the UI. Bounds are copied from the current accessibility
 * tree and must be discarded after this observation; they are never persisted as tap positions.
 */
data class VisibleControl(
    val label: String,
    val bounds: FrameBounds,
    val clickable: Boolean,
    val enabled: Boolean = true,
    val selected: Boolean = false
)

enum class SceneKind { SHORTS_FEED, VIDEO_PLAYER, END_OF_FEED, UNKNOWN }
enum class AgentIntent { LIKE, SKIP_ALREADY_LIKED, NEXT_VIDEO, REFRESH_FEED, WAIT, ABSTAIN }

data class AgentDecision(
    val scene: SceneKind,
    val intent: AgentIntent,
    val confidence: Float,
    val reason: String,
    /** A current-frame accessibility control, never a remembered screen coordinate. */
    val target: FrameBounds? = null,
    /** Visual icon bounds in the screenshot frame; used as the tap anchor after live validation. */
    val anchor: FrameBounds? = null
)

/**
 * First-stage visual agent: fuses OCR, current-frame icon perception and live accessibility
 * semantics. It is deliberately conservative. It does not pretend that a geometric match is
 * semantic understanding, and abstains whenever evidence conflicts or is incomplete.
 *
 * A learned UI detector can later implement the same observation contract without changing
 * the decision policy or action executor.
 */
internal object VisualAgent {
    fun decide(snapshot: VisionSnapshot, controls: List<VisibleControl>): AgentDecision {
        val scene = classifyScene(snapshot.lines.map { it.value })
        return decide(scene, snapshot.iconCandidates, controls)
    }

    internal fun decide(
        scene: SceneKind,
        iconCandidates: List<VisualIconCandidate>,
        controls: List<VisibleControl>
    ): AgentDecision {
        if (scene == SceneKind.END_OF_FEED) {
            return AgentDecision(SceneKind.END_OF_FEED, AgentIntent.REFRESH_FEED, 0.92f,
                "Message de fin de fil reconnu par le texte de l'image.")
        }

        val heart = iconCandidates
            .filter { it.kind == VisualIconKind.HEART }
            .maxByOrNull { it.confidence }

        if (heart != null) {
            val matchedControl = controls
                .asSequence()
                .filter { it.clickable && it.enabled }
                .filter { it.bounds.containsCenterOf(heart.bounds) }
                .filter { it.bounds.width <= maxOf(heart.bounds.width * 6, 120) && it.bounds.height <= maxOf(heart.bounds.height * 6, 120) }
                .minByOrNull { it.bounds.width.toLong() * it.bounds.height.toLong() }

            if (matchedControl != null && scene != SceneKind.UNKNOWN) {
                if (matchedControl.selected && heart.filled == false) {
                    return AgentDecision(scene, AgentIntent.ABSTAIN, 0.0f,
                        "Contradiction entre l'état sélectionné du contrôle et le cœur en contour.")
                }
                return when {
                    heart.filled == true || matchedControl.selected ->
                        AgentDecision(scene, AgentIntent.SKIP_ALREADY_LIKED, heart.confidence,
                            "Cœur rempli ou contrôle sélectionné : contenu déjà aimé.", matchedControl.bounds, heart.bounds)
                    heart.filled == false ->
                        AgentDecision(scene, AgentIntent.LIKE, heart.confidence.coerceAtMost(0.95f),
                            "Cœur en contour associé à un contrôle cliquable de l'écran courant.", matchedControl.bounds, heart.bounds)
                    else -> AgentDecision(scene, AgentIntent.ABSTAIN, 0.35f,
                        "Cœur détecté, mais son état aimé/non aimé est ambigu.")
                }
            }
        }

        val accessibleLike = controls.firstOrNull {
            it.clickable && it.enabled && it.label.lowercase().let { label ->
                label == "like" || label == "j'aime" || label == "aimer"
            }
        }
        if (accessibleLike != null && scene != SceneKind.UNKNOWN) {
            return AgentDecision(scene, AgentIntent.LIKE, 0.78f,
                "Commande Like sémantique présente dans l'arbre d'accessibilité courant.",
                accessibleLike.bounds)
        }

        return AgentDecision(scene, AgentIntent.ABSTAIN, 0.0f,
            "Preuves visuelles insuffisantes : aucune action n'est sûre.")
    }

}


/** Pure text-based scene classifier, kept separate so its assumptions can be unit-tested. */
internal fun classifyScene(rawLines: List<String>): SceneKind {
    val words = rawLines.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    val joined = words.joinToString(" ")
    val endMessage = listOf(
        "plus de vidéos", "aucune vidéo", "no more videos", "you're all caught up",
        "end of feed", "reviens plus tard"
    ).any { joined.contains(it) }
    if (endMessage) return SceneKind.END_OF_FEED

    val hasShorts = words.any { it == "shorts" || it.contains("shorts") }
    val hasVideoMetadata = words.any { it.length >= 3 } && (
        words.any { it.matches(Regex(".*\\d+(?:[.,]\\d+)?\\s*[kKmM]?\\s*.*")) } ||
        words.any {
            it.contains("abonné") || it.contains("subscriber") ||
                it.contains("vues") || it.contains("views")
        }
    )
    return when {
        hasShorts && hasVideoMetadata -> SceneKind.SHORTS_FEED
        hasVideoMetadata -> SceneKind.VIDEO_PLAYER
        else -> SceneKind.UNKNOWN
    }
}
