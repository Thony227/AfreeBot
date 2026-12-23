package fr.tonorg.autoliker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.max

/** Géométrie réellement utilisée par un glissement (pour la journalisation). */
class SwipePlan(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val totalMs: Long)

/** Résultat de la recherche du bouton like. */
sealed class LikeTarget {
    /** Bouton trouvé : [rect] en pixels écran, [how] décrit la méthode ("id:...", "label:..."). */
    data class Found(val rect: Rect, val how: String) : LikeTarget()

    /** Bouton trouvé mais la vidéo est déjà likée : ne pas toucher. */
    object AlreadyLiked : LikeTarget()

    /** Aucun candidat suffisamment fiable : l'appelant doit s'abstenir de cliquer. */
    object NotFound : LikeTarget()
}

private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

/** Segment d'un glissement : un chemin parcouru en [durationMs]. */
private class Segment(val path: Path, val durationMs: Long)

/** Limites d'un nœud, en coordonnées écran. */
fun rect(node: AccessibilityNodeInfo): Rect {
    val r = Rect()
    node.getBoundsInScreen(r)
    return r
}

/**
 * Retourne les limites du contrôle réellement cliquable : le nœud lui-même ou l'un de ses
 * parents proches. Un simple libellé OCR/accessibilité n'est jamais utilisé comme point d'appui.
 */
private fun clickableBounds(node: AccessibilityNodeInfo): Rect? {
    var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
    try {
        repeat(5) {
            val candidate = current ?: return null
            if (candidate.isVisibleToUser && candidate.isClickable) {
                val bounds = rect(candidate)
                if (!bounds.isEmpty) return Rect(bounds)
            }
            val parent = candidate.parent
            recycleCompat(candidate)
            current = parent
        }
        return null
    } finally {
        recycleCompat(current)
    }
}

/**
 * Revalide un contrôle choisi par l'agent visuel en recherchant exactement les mêmes
 * limites dans l'arbre d'accessibilité courant. Le contrôle n'est jamais reconstruit
 * depuis des coordonnées fixes et aucun clic n'est envoyé si l'arbre a changé.
 */
fun AccessibilityService.findClickableRectMatching(bounds: FrameBounds): Rect? {
    val root = rootInActiveWindow ?: return null
    try {
        var match: Rect? = null
        walk(root, 0, IntArray(1)) { node ->
            if (match != null || !node.isVisibleToUser || !node.isClickable || !node.isEnabled) return@walk
            val current = rect(node)
            if (current.left == bounds.left && current.top == bounds.top &&
                current.right == bounds.right && current.bottom == bounds.bottom &&
                !current.isEmpty) {
                match = Rect(current)
            }
        }
        return match
    } finally {
        recycleCompat(root)
    }
}

/** Résultat d'une association géométrique recalculée depuis l'arbre Android courant. */
data class ClickableAnchorMatch(
    val tapBounds: Rect,
    val controlBounds: Rect,
    val strategy: String
)

/**
 * Associe une icône de la capture à un vrai contrôle Android cliquable.
 *
 * L'ancre provient de la capture du cycle courant. Les dimensions maximales sont calculées
 * en dp et relativement à l'icône : la résolution et la densité du téléphone ne sont pas fixes.
 * Le rectangle de contrôle est relu dans l'arbre courant ; le point d'appui reste le centre
 * de l'icône, jamais le centre potentiellement très large de son conteneur.
 */
fun AccessibilityService.findClickableForAnchor(
    anchor: FrameBounds,
    observedControl: FrameBounds? = null
): ClickableAnchorMatch? {
    if (anchor.width <= 0 || anchor.height <= 0) return null
    val root = rootInActiveWindow ?: return null
    try {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val maxWidth = maxOf(anchor.width * 6, (density * 72f).toInt())
        val maxHeight = maxOf(anchor.height * 6, (density * 72f).toInt())
        val cx = anchor.left + anchor.width / 2
        val cy = anchor.top + anchor.height / 2
        val tolerance = maxOf((density * 24f).toInt(), maxOf(anchor.width, anchor.height) * 2)
        var best: Rect? = null
        var bestArea = Long.MAX_VALUE
        var bestStrategy = ""
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser || !node.isClickable || !node.isEnabled) return@walk
            val current = rect(node)
            if (current.isEmpty || !current.contains(cx, cy)) return@walk
            if (current.width() > maxWidth || current.height() > maxHeight) return@walk

            var strategy = "anchor-contained"
            if (observedControl != null) {
                val ox = (observedControl.left + observedControl.right) / 2
                val oy = (observedControl.top + observedControl.bottom) / 2
                val dx = current.centerX() - ox
                val dy = current.centerY() - oy
                val distance = kotlin.math.sqrt((dx.toDouble() * dx + dy.toDouble() * dy))
                val intersectionWidth = (minOf(current.right, observedControl.right) -
                    maxOf(current.left, observedControl.left)).coerceAtLeast(0)
                val intersectionHeight = (minOf(current.bottom, observedControl.bottom) -
                    maxOf(current.top, observedControl.top)).coerceAtLeast(0)
                val intersection = intersectionWidth.toLong() * intersectionHeight
                val observedArea = (observedControl.width.toLong() * observedControl.height).coerceAtLeast(1L)
                val currentArea = current.width().toLong() * current.height()
                val overlap = intersection.toFloat() / minOf(observedArea, currentArea).coerceAtLeast(1L)
                if (current.left == observedControl.left && current.top == observedControl.top &&
                    current.right == observedControl.right && current.bottom == observedControl.bottom) {
                    strategy = "exact"
                } else if (overlap >= 0.25f) {
                    strategy = "overlap"
                } else if (distance <= tolerance) {
                    strategy = "density-tolerance"
                } else {
                    return@walk
                }
            }

            val area = current.width().toLong() * current.height()
            if (area < bestArea) {
                bestArea = area
                best = Rect(current)
                bestStrategy = strategy
            }
        }
        val control = best ?: return null
        return ClickableAnchorMatch(
            tapBounds = Rect(anchor.left, anchor.top, anchor.right, anchor.bottom),
            controlBounds = control,
            strategy = bestStrategy
        )
    } finally {
        recycleCompat(root)
    }
}

/** Associe un indice visuel OCR au contrôle cliquable qui le contient sur l'écran courant. */
fun AccessibilityService.findClickableRectContaining(x: Int, y: Int): Rect? {
    val root = rootInActiveWindow ?: return null
    try {
        var best: Rect? = null
        var bestArea = Long.MAX_VALUE
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser || !node.isClickable) return@walk
            val bounds = rect(node)
            if (!bounds.contains(x, y)) return@walk
            val area = bounds.width().toLong() * bounds.height().toLong()
            if (area in 1 until bestArea) {
                bestArea = area
                best = Rect(bounds)
            }
        }
        return best
    } finally {
        recycleCompat(root)
    }
}

/** Libère un nœud sur les anciennes versions d'Android (no-op depuis l'API 33). */
@Suppress("DEPRECATION")
internal fun recycleCompat(node: AccessibilityNodeInfo?) {
    if (node == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
    try {
        node.recycle()
    } catch (e: Exception) {
        // Nœud déjà recyclé : sans importance.
    }
}

/**
 * Exécute [block] sur la racine de la fenêtre active (puis la libère). Renvoie `null` s'il n'y a
 * pas de fenêtre active accessible (par exemple quand l'application cible n'est pas au premier plan).
 */
internal fun <T> AccessibilityService.withRoot(block: (AccessibilityNodeInfo) -> T): T? {
    val root = rootInActiveWindow ?: return null
    try {
        return block(root)
    } finally {
        recycleCompat(root)
    }
}

/**
 * Copie les contrôles visibles de l'arbre courant pour l'agent visuel.
 * Les Rect sont des observations éphémères : aucun état ni emplacement n'est mémorisé.
 */
internal fun AccessibilityService.captureVisibleControls(): List<VisibleControl> =
    withRoot { root ->
        val controls = ArrayList<VisibleControl>()
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser || !node.isClickable || !node.isEnabled) return@walk
            val bounds = rect(node)
            if (bounds.isEmpty) return@walk
            val label = node.contentDescription?.toString()
                ?.takeIf { it.isNotBlank() }
                ?: node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.viewIdResourceName.orEmpty()
            controls.add(
                VisibleControl(
                    label = label,
                    bounds = FrameBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    clickable = true,
                    enabled = node.isEnabled,
                    selected = node.isSelected || (node.isCheckable && node.isChecked)
                )
            )
        }
        controls
    } ?: emptyList()


/**
 * Appui humain : position décalée aléatoirement, trajectoire courbe de quelques pixels et durée
 * d'appui [ms] non nulle. Passe par dispatchGesture(), jamais par performAction(ACTION_CLICK).
 *
 * @param done appelé sur le thread principal avec `true` si le geste est allé à son terme.
 * @return le point d'appui réellement utilisé (après décalage).
 */
fun AccessibilityService.tap(x: Float, y: Float, ms: Long, done: (Boolean) -> Unit): PointF {
    val (sw, sh) = screenSize()
    val maxX = sw - 2f
    val maxY = sh - 2f
    val sx = (x + Human.jitter(Targets.TAP_JITTER_PX).toFloat()).coerceIn(2f, maxX)
    val sy = (y + Human.jitter(Targets.TAP_JITTER_PX).toFloat()).coerceIn(2f, maxY)
    val ex = (sx + Human.jitter(3.0).toFloat()).coerceIn(2f, maxX)
    val ey = (sy + Human.jitter(3.0).toFloat()).coerceIn(2f, maxY)
    // Point de contrôle écarté de la droite début-fin : la trajectoire n'est jamais rectiligne.
    val bend = Human.uniform(0.8, 2.5).toFloat() * (if (Human.chance(0.5)) 1f else -1f)
    val cx = ((sx + ex) / 2f + bend).coerceIn(2f, maxX)
    val cy = ((sy + ey) / 2f - bend).coerceIn(2f, maxY)
    val path = Path().apply {
        moveTo(sx, sy)
        quadTo(cx, cy, ex, ey)
    }
    dispatchSegments(listOf(Segment(path, max(1L, ms))), done)
    return PointF(sx, sy)
}

/**
 * Appui précis au centre d'un contrôle visuel : un seul contact, sans décalage aléatoire.
 * Réservé aux petites cibles comme le cœur AFree, afin de ne pas toucher un bouton voisin.
 */
fun AccessibilityService.tapPrecise(x: Float, y: Float, ms: Long, done: (Boolean) -> Unit): PointF {
    val (sw, sh) = screenSize()
    val px = x.coerceIn(2f, sw - 2f)
    val py = y.coerceIn(2f, sh - 2f)
    val path = Path().apply {
        moveTo(px, py)
        lineTo(px + 0.1f, py + 0.1f)
    }
    dispatchSegments(listOf(Segment(path, max(1L, ms))), done)
    return PointF(px, py)
}

/** Glissement vers le haut (vidéo suivante) : courbe, vitesse et amplitude variables. */
fun AccessibilityService.swipeUp(h: Int, w: Int, done: (Boolean) -> Unit, strong: Boolean = false): SwipePlan =
    swipe(h, w, true, done, strong = strong)

/** Glissement vers le bas (vidéo précédente), même modèle que [swipeUp]. */
fun AccessibilityService.swipeDown(h: Int, w: Int, done: (Boolean) -> Unit): SwipePlan =
    swipe(h, w, false, done)

/** Tirer pour actualiser : long glissement vers le bas depuis le haut de l'écran. */
fun AccessibilityService.pullRefresh(h: Int, w: Int, done: (Boolean) -> Unit): SwipePlan =
    swipe(h, w, false, done, refresh = true)

private fun AccessibilityService.swipe(
    h: Int,
    w: Int,
    up: Boolean,
    done: (Boolean) -> Unit,
    refresh: Boolean = false,
    strong: Boolean = false,
): SwipePlan {
    val x0 = (w * Human.gauss(0.5, 0.07, 0.25, 0.75)).toFloat()
    // Glissement vers le haut (vidéo suivante) : distance et vivacité dépendent de la force réglée
    // (1 à 5). À 4 : environ 65 % de la hauteur en ~160 ms, soit plus que la moitié d'une page de Shorts,
    // ce qui suffit à changer de vidéo même si le lecteur ignore l'élan.
    val strength = if (strong) 5 else BotConfig.swipeStrength
    val upLength = 0.45 + 0.05 * strength + Human.jitter(0.03)
    val isNext = up && !refresh
    val y0Frac = when {
        refresh -> Human.gauss(0.20, 0.03, 0.12, 0.28)
        isNext -> (upLength + 0.13 + Human.jitter(0.02)).coerceIn(0.66, 0.82)
        else -> Human.gauss(0.30, 0.04, 0.18, 0.40)
    }
    val y0 = (h * y0Frac).toFloat()
    val lengthFrac = if (isNext) upLength else Human.gauss(0.50, 0.05, 0.40, 0.62)
    val length = (h * lengthFrac).toFloat()
    val minY = h * 0.05f
    val maxY = h * 0.95f
    val y1 = (if (up) y0 - length else y0 + length).coerceIn(minY, maxY)
    val x1 = (x0 + Human.jitter(w * 0.06)).toFloat().coerceIn(2f, w - 2f)

    // UN SEUL trait (comme l'appui, qui fonctionne) le long d'une Bézier cubique en S léger.
    // Les gestes à segments enchaînés (willContinue) sont ignorés ou coupés par certains téléphones
    // (constaté sur un Realme 6 Pro) : le doigt serait relevé entre deux segments.
    val dy = y1 - y0
    val c1x = (x0 + Human.jitter(w * 0.07)).toFloat().coerceIn(2f, w - 2f)
    val c1y = (y0 + dy * Human.uniform(0.25, 0.40)).toFloat().coerceIn(minY, maxY)
    val c2x = (x1 + Human.jitter(w * 0.07)).toFloat().coerceIn(2f, w - 2f)
    val c2y = (y0 + dy * Human.uniform(0.60, 0.80)).toFloat().coerceIn(minY, maxY)
    val totalMs = if (isNext) max(90.0, 305.0 - 36.0 * strength + Human.jitter(30.0)).toLong() else Human.swipeMs()
    val path = Path().apply {
        moveTo(x0, y0)
        cubicTo(c1x, c1y, c2x, c2y, x1, y1)
    }
    dispatchSegments(listOf(Segment(path, max(8L, totalMs))), done)
    return SwipePlan(x0, y0, x1, y1, totalMs)
}

/**
 * Envoie un geste composé de segments consécutifs d'un même trait (le doigt reste posé entre
 * deux segments grâce à willContinue). Un seul segment = un simple trait (appui).
 */
private fun AccessibilityService.dispatchSegments(segments: List<Segment>, done: (Boolean) -> Unit) {
    var stroke: GestureDescription.StrokeDescription? = null

    fun step(i: Int) {
        val seg = segments[i]
        val last = i == segments.size - 1
        val prev = stroke
        val s = if (prev == null) {
            GestureDescription.StrokeDescription(seg.path, 0L, seg.durationMs, !last)
        } else {
            prev.continueStroke(seg.path, 0L, seg.durationMs, !last)
        }
        stroke = s
        val gesture = GestureDescription.Builder().addStroke(s).build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (last) done(true) else step(i + 1)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                done(false)
            }
        }
        if (!dispatchGesture(gesture, callback, mainHandler)) done(false)
    }

    step(0)
}

/**
 * Repère le contrôle d'actualisation dans la zone supérieure droite de l'écran actuel.
 * Aucun point d'appui mémorisé : le rectangle vient de l'arbre d'accessibilité courant.
 */
fun AccessibilityService.findRefreshControlRect(): Rect? {
    val root = rootInActiveWindow ?: return null
    try {
        val (sw, sh) = screenSize()
        val labelled = ArrayList<Rect>()
        val semanticIcons = ArrayList<Rect>()
        val minSide = (resources.displayMetrics.density * 24f).toInt().coerceAtLeast(24)
        val maxSide = (resources.displayMetrics.density * 76f).toInt().coerceAtLeast(76)
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser) return@walk
            val r = rect(node)
            if (r.isEmpty || r.centerX() < sw * 0.68f || r.centerY() > sh * 0.28f) return@walk
            val label = textOf(node)
            if (listOf("actualiser", "rafraîchir", "refresh", "reload").any { label.contains(it) }) {
                clickableBounds(node)?.let { labelled.add(it) }
                return@walk
            }
            val className = node.className?.toString().orEmpty()
            // Un ImageView peut être enfant d'un bouton cliquable : on récupère son vrai parent
            // interactif, puis on valide la géométrie de ce contrôle plutôt que celle de l'image.
            if (!className.contains("ImageButton", true) &&
                !className.contains("IconButton", true) &&
                !className.contains("ImageView", true)) return@walk
            val control = clickableBounds(node) ?: return@walk
            val ratio = control.width().toFloat() / control.height().coerceAtLeast(1)
            if (control.width() !in minSide..maxSide ||
                control.height() !in minSide..maxSide || ratio !in 0.72f..1.38f) return@walk
            // Un bouton image unique dans la zone haute droite est un indice sémantique.
            semanticIcons.add(control)
        }
        if (labelled.size == 1) return labelled.first()
        if (labelled.size > 1) return null
        // Ne clique que si l'arbre expose un seul bouton-image plausible dans cette zone.
        val unique = semanticIcons.distinctBy { "${it.left},${it.top},${it.right},${it.bottom}" }
        return unique.singleOrNull()
    } finally {
        recycleCompat(root)
    }
}

/**
 * Recherche un contrôle visible à partir de son texte ou de sa description d'accessibilité.
 * Le rectangle retourné est celui fourni par Android pour l'écran courant : aucune coordonnée
 * mesurée sur un autre téléphone n'est réutilisée.
 */
fun AccessibilityService.findVisibleLabelRect(labels: List<String>): Rect? {
    val root = rootInActiveWindow ?: return null
    try {
        val (sw, sh) = screenSize()
        var best: Rect? = null
        var bestScore = Double.MAX_VALUE
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser) return@walk
            val label = textOf(node)
            if (label.isEmpty() || labels.none { label.contains(it.lowercase()) }) return@walk
            val r = rect(node)
            if (r.isEmpty || r.width() > sw * 0.45 || r.height() > sh * 0.25) return@walk
            // Préfère le contrôle le plus petit : souvent le vrai bouton plutôt que son conteneur.
            val score = r.width().toDouble() * r.height().toDouble()
            if (score < bestScore) {
                bestScore = score
                best = Rect(r)
            }
        }
        return best
    } finally {
        recycleCompat(root)
    }
}

/**
 * Trouve un onglet par son libellé et son contrôle cliquable actuel.
 * Les coordonnées viennent exclusivement de la hiérarchie visible à cet instant.
 */
fun AccessibilityService.findClickableLabelRect(labels: List<String>): Rect? {
    val root = rootInActiveWindow ?: return null
    try {
        val candidates = ArrayList<Rect>()
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser) return@walk
            val label = textOf(node)
            if (label.isEmpty() || labels.none { label.contains(it.lowercase()) }) return@walk
            val bounds = clickableBounds(node) ?: return@walk
            if (bounds.width() < 24 || bounds.height() < 20) return@walk
            candidates.add(bounds)
        }
        val unique = candidates.distinctBy { "${it.left},${it.top},${it.right},${it.bottom}" }
        return unique.minByOrNull { it.width().toLong() * it.height() }
    } finally {
        recycleCompat(root)
    }
}

/**
 * Détecte les vignettes vidéo parmi les grands contrôles cliquables visibles.
 * Aucune position de grille ou coordonnée d'écran n'est mémorisée.
 */
fun AccessibilityService.findVideoCardRects(): List<Rect> {
    val root = rootInActiveWindow ?: return emptyList()
    try {
        val (sw, sh) = screenSize()
        val candidates = ArrayList<Rect>()
        walk(root, 0, IntArray(1)) { node ->
            if (!node.isVisibleToUser || !node.isClickable) return@walk
            val bounds = rect(node)
            if (bounds.isEmpty || bounds.centerY() !in (sh * 0.12f).toInt()..(sh * 0.88f).toInt()) return@walk
            if (bounds.width() < sw * 0.25f || bounds.height() < sh * 0.12f) return@walk
            val ratio = bounds.width().toFloat() / bounds.height().coerceAtLeast(1)
            if (ratio !in 0.45f..2.4f) return@walk
            candidates.add(Rect(bounds))
        }
        // Les wrappers parents sont souvent plus grands que la vignette : on conserve les
        // rectangles minimaux qui ne sont pas contenus dans un autre candidat plus petit.
        val unique = candidates.distinctBy { "${it.left},${it.top},${it.right},${it.bottom}" }
        return unique.filter { candidate ->
            unique.none { other ->
                other != candidate && candidate.contains(other) &&
                    other.width().toLong() * other.height() < candidate.width().toLong() * candidate.height()
            }
        }.sortedWith(compareBy<Rect> { it.top }.thenBy { it.left })
    } finally {
        recycleCompat(root)
    }
}

/**
 * Cherche le bouton like : d'abord par viewId, puis par libellés filtrés par une taille de nœud
 * plausible. Renvoie son rectangle, ou `null` s'il est introuvable ou si la vidéo est déjà likée
 * (voir [findLikeTarget] pour distinguer les deux cas).
 */
fun AccessibilityService.findLikeRect(): Rect? = (findLikeTarget() as? LikeTarget.Found)?.rect

/** Comme [findLikeRect], mais distingue "déjà liké" de "introuvable". */
fun AccessibilityService.findLikeTarget(): LikeTarget {
    val root = rootInActiveWindow ?: return LikeTarget.NotFound
    try {
        // Aucun viewId AFree n'a encore été vérifié sur une vraie hiérarchie UI.
        // Ne jamais interpréter les IDs génériques (like_button/btn_like/iv_like) comme une preuve.
        // On exige donc un libellé sémantique explicite ou la validation visuelle frame-local.
        // 2) Libellés : ils servent à identifier le contrôle, jamais à fournir eux-mêmes le point
        // d'appui. Le contrôle cliquable parent doit être présent dans la hiérarchie actuelle.
        val (sw, sh) = screenSize()
        var best: LikeTarget? = null
        var bestArea = Long.MAX_VALUE
        walk(root, 0, IntArray(1)) { n ->
            if (!n.isVisibleToUser) return@walk
            val text = textOf(n)
            if (text.isEmpty() || !isExplicitLikeLabel(text)) return@walk
            val r = clickableBounds(n) ?: return@walk
            if (r.width() !in Targets.MIN_NODE_PX..Targets.MAX_NODE_PX ||
                r.height() !in Targets.MIN_NODE_PX..Targets.MAX_NODE_PX) return@walk
            if (r.centerX() < sw * 0.55f || r.centerY() !in (sh * 0.10f).toInt()..(sh * 0.92f).toInt()) return@walk
            val area = r.width().toLong() * r.height().toLong()
            if (area < bestArea) {
                bestArea = area
                best = if (looksLiked(n, text)) LikeTarget.AlreadyLiked
                else LikeTarget.Found(Rect(r), "label:$text")
            }
        }
        return best ?: LikeTarget.NotFound
    } finally {
        recycleCompat(root)
    }
}

/**
 * Empreinte du contenu textuel affiché (textes et descriptions) : sert à détecter qu'un glissement
 * n'a rien changé à l'écran. Renvoie 0 si aucune fenêtre n'est accessible.
 */
fun AccessibilityService.screenSignature(): Int {
    val root = rootInActiveWindow ?: return 0
    try {
        var hash = 17
        walk(root, 0, IntArray(1)) { n ->
            val t = n.text?.toString()
            val d = n.contentDescription?.toString()
            if (!t.isNullOrEmpty()) hash = 31 * hash + t.hashCode()
            if (!d.isNullOrEmpty()) hash = 31 * hash + d.hashCode()
        }
        return hash
    } finally {
        recycleCompat(root)
    }
}

/** Texte et description du nœud, en minuscules, séparés par un espace. */
private fun textOf(n: AccessibilityNodeInfo): String {
    val t = n.text?.toString() ?: ""
    val d = n.contentDescription?.toString() ?: ""
    return "$t $d".trim().lowercase()
}

/** Refuse les correspondances partielles comme "dislike" ou un texte de commentaire. */
private fun isExplicitLikeLabel(raw: String): Boolean {
    val normalized = raw.lowercase()
        .replace('’', '\'')
        .replace(Regex("\\s+"), " ")
        .trim()
    val prefixes = listOf("j'aime", "aimer", "like", "cœur", "coeur")
    return prefixes.any { prefix ->
        normalized == prefix || normalized.startsWith("$prefix ") ||
            normalized.startsWith("$prefix ·") || normalized.startsWith("$prefix,")
    }
}

/** Vrai si le nœud indique que la vidéo est déjà likée. */
private fun looksLiked(n: AccessibilityNodeInfo, text: String): Boolean {
    if (n.isSelected || (n.isCheckable && n.isChecked)) return true
    return Targets.LIKED_HINTS.any { text.contains(it) }
}

/** Parcours en profondeur de l'arbre, borné en profondeur et en nombre de nœuds. */
private fun walk(
    node: AccessibilityNodeInfo,
    depth: Int,
    counter: IntArray,
    visit: (AccessibilityNodeInfo) -> Unit,
) {
    if (counter[0]++ >= Targets.MAX_NODES) return
    visit(node)
    if (depth >= Targets.MAX_DEPTH) return
    for (i in 0 until node.childCount) {
        val child = node.getChild(i) ?: continue
        try {
            walk(child, depth + 1, counter, visit)
        } finally {
            recycleCompat(child)
        }
    }
}


/**
 * Taille réelle de l'écran (barre de navigation comprise) dans le repère des gestes.
 * `resources.displayMetrics` exclut la barre de navigation : les positions mesurées sur une capture
 * d'écran complète tomberaient alors environ 6 % trop haut.
 */
fun AccessibilityService.screenSize(): Pair<Int, Int> {
    val wm = getSystemService(WindowManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val b = wm.maximumWindowMetrics.bounds
        return Pair(b.width(), b.height())
    }
    val dm = DisplayMetrics()
    @Suppress("DEPRECATION")
    wm.defaultDisplay.getRealMetrics(dm)
    return Pair(dm.widthPixels, dm.heightPixels)
}

/**
 * Retour visuel : une fenêtre d'accessibilité transparente et non tactile qui dessine un anneau à
 * chaque appui et un bandeau de statut en haut de l'écran. Elle ne capte aucun toucher.
 */
class TouchOverlay(private val service: AccessibilityService) {

    private class Ripple(val x: Float, val y: Float, val start: Long)

    /**
     * Petite Dynamic Island tactile : les commandes ne couvrent que la capsule en haut.
     * Zone gauche = vitesse, centre = pause/reprise, droite = arrêt.
     */
    private inner class IslandView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = Color.rgb(255, 170, 35)
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 190, 70)
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textSize = 10f * density
        }
        private val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textSize = 11f * density
            textAlign = Paint.Align.CENTER
        }
        private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 205, 125)
            textSize = 9f * density
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            val r = 25f * density
            val capsule = RectF(2f * density, 2f * density, width - 2f * density, height - 2f * density)
            bg.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(Color.rgb(24, 8, 8), Color.rgb(7, 7, 12), Color.rgb(38, 12, 4)),
                null, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(capsule, r, r, bg)
            bg.shader = null
            canvas.drawRoundRect(capsule, r, r, edge)

            val x1 = width * 0.43f
            val x2 = width * 0.70f
            val x3 = width * 0.86f
            titlePaint.textSize = 9.5f * density
            canvas.drawText("九尾  •  GOD MODE", 13f * density, 21f * density, titlePaint)
            canvas.drawText(speedLabel(), x1, 23f * density, mainPaint)
            canvas.drawText("VITESSE", x1, 37f * density, smallPaint)
            canvas.drawLine(width * 0.56f, 12f * density, width * 0.56f, height - 12f * density, edge)
            canvas.drawText(if (BotConfig.paused) "▶" else "Ⅱ", x2, 27f * density, mainPaint)
            canvas.drawText(if (BotConfig.paused) "PLAY" else "PAUSE", x2, 40f * density, smallPaint)
            canvas.drawText("■", x3, 27f * density, mainPaint)
            canvas.drawText("STOP", x3, 40f * density, smallPaint)
        }

        private fun speedLabel(): String = when (BotConfig.speed) {
            0 -> "LENT"
            1 -> "NORMAL"
            2 -> "RAPIDE"
            else -> "TRÈS RAPIDE"
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                val x = event.x / width.coerceAtLeast(1)
                val bot = service as? BotService
                when {
                    x < 0.56f -> bot?.cycleSpeedFromIsland()
                    x < 0.82f -> bot?.togglePause()
                    else -> bot?.stopFromIsland()
                }
                performClick()
                invalidate()
                return true
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    private inner class OverlayView(context: Context) : View(context) {
        val ripples = ArrayList<Ripple>()
        var banner: String = ""
        var bannerUntil = 0L
        var eyeTitle: String = "YEUX EN VEILLE"
        var eyeDetail: String = "En attente d'une observation"
        var eyePreview: android.graphics.Bitmap? = null
        private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            color = Color.parseColor("#FF6A00")
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFB300") }
        private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E61A0A02") }
        private val pillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#FFB300")
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 40f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val eyeTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFB300")
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val eyeDetailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 25f
        }

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            ripples.removeAll { now - it.start > RIPPLE_MS }
            for (r in ripples) {
                val t = (now - r.start).toFloat() / RIPPLE_MS
                ring.alpha = (255 * (1f - t)).toInt().coerceIn(0, 255)
                canvas.drawCircle(r.x, r.y, 24f + 90f * t, ring)
                dot.alpha = (255 * (1f - t)).toInt().coerceIn(0, 255)
                canvas.drawCircle(r.x, r.y, 14f * (1f - 0.5f * t), dot)
            }
            // Panneau permanent des yeux : dimensions et textes adaptés à la densité et à l'écran.
            val density = resources.displayMetrics.density
            val margin = 12f * density
            val panelWidth = (width - 2f * margin).coerceAtMost(420f * density)
            val panelHeight = 76f * density
            val panel = RectF(margin, height * 0.115f, margin + panelWidth, height * 0.115f + panelHeight)
            canvas.drawRoundRect(panel, 16f * density, 16f * density, pill)
            canvas.drawRoundRect(panel, 16f * density, 16f * density, pillStroke)
            eyeTitlePaint.textSize = 13f * density
            eyeDetailPaint.textSize = 11f * density
            val textLeft = panel.left + 12f * density
            val preview = eyePreview
            val previewWidth = if (preview != null) 44f * density else 0f
            val maxTextWidth = panel.width() - 24f * density - previewWidth - if (preview != null) 10f * density else 0f
            var title = eyeTitle
            while (title.isNotEmpty() && eyeTitlePaint.measureText(title) > maxTextWidth) {
                title = title.dropLast(1)
            }
            var detail = eyeDetail
            while (detail.isNotEmpty() && eyeDetailPaint.measureText(detail) > maxTextWidth) {
                detail = detail.dropLast(2)
            }
            if (detail.length < eyeDetail.length && detail.length > 2) detail = detail.dropLast(1) + "…"
            canvas.drawText(title, textLeft, panel.top + 27f * density, eyeTitlePaint)
            canvas.drawText(detail, textLeft, panel.top + 53f * density, eyeDetailPaint)
            if (preview != null && !preview.isRecycled) {
                val previewRect = RectF(
                    panel.right - 12f * density - previewWidth,
                    panel.top + 9f * density,
                    panel.right - 12f * density,
                    panel.bottom - 9f * density
                )
                val previewClip = Path().apply {
                    addRoundRect(previewRect, 7f * density, 7f * density, Path.Direction.CW)
                }
                canvas.save()
                canvas.clipPath(previewClip)
                canvas.drawBitmap(preview, null, previewRect, previewPaint)
                canvas.restore()
            }
            if (banner.isNotEmpty() && now < bannerUntil) {
                val w = text.measureText(banner) + 80f
                val left = (width - w) / 2f
                val top = height * 0.07f
                val box = RectF(left, top, left + w, top + 84f)
                canvas.drawRoundRect(box, 42f, 42f, pill)
                canvas.drawRoundRect(box, 42f, 42f, pillStroke)
                canvas.drawText(banner, width / 2f, top + 56f, text)
            }
            if (ripples.isNotEmpty() || now < bannerUntil) postInvalidateOnAnimation()
        }
    }

    private var view: OverlayView? = null
    private var islandView: IslandView? = null

    fun show() {
        if (view != null) return
        try {
            val v = OverlayView(service)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            )
            lp.gravity = Gravity.TOP or Gravity.START
            service.getSystemService(WindowManager::class.java).addView(v, lp)
            view = v
            try {
                val island = IslandView(service)
                val density = service.resources.displayMetrics.density
                val islandLp = WindowManager.LayoutParams(
                    (280f * density).toInt(),
                    (58f * density).toInt(),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                islandLp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                islandLp.y = (24f * density).toInt()
                service.getSystemService(WindowManager::class.java).addView(island, islandLp)
                islandView = island
            } catch (e: Exception) {
                Logger.log("island", null, null, 0, "commandes flottantes indisponibles : ${e.javaClass.simpleName}")
            }
        } catch (e: Exception) {
            Logger.log("overlay", null, null, 0, "indisponible : ${e.javaClass.simpleName}")
        }
    }

    fun hide() {
        val island = islandView
        islandView = null
        if (island != null) {
            try { service.getSystemService(WindowManager::class.java).removeView(island) }
            catch (_: Exception) { }
        }
        val v = view ?: return
        view = null
        v.eyePreview?.takeIf { !it.isRecycled }?.recycle()
        v.eyePreview = null
        try {
            service.getSystemService(WindowManager::class.java).removeView(v)
        } catch (e: Exception) {
            // Fenêtre déjà retirée.
        }
    }

    fun refreshControls() {
        islandView?.postInvalidate()
    }

    /** Retire temporairement les fenêtres de l'overlay du rendu capturé. */
    fun setCaptureHidden(hidden: Boolean) {
        val visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        view?.visibility = visibility
        islandView?.visibility = visibility
    }

    /** Dessine un anneau à l'endroit de l'appui. */
    fun tap(x: Float, y: Float) {
        val v = view ?: return
        v.ripples.add(Ripple(x, y, SystemClock.uptimeMillis()))
        v.postInvalidateOnAnimation()
    }

    /** Met à jour le panneau des yeux avec ce que la dernière capture a réellement observé. */
    fun vision(title: String, detail: String, preview: android.graphics.Bitmap? = null) {
        val v = view ?: run {
            preview?.recycle()
            return
        }
        v.eyeTitle = title.take(32)
        v.eyeDetail = detail.replace('\n', ' ').take(90)
        if (preview != null && preview !== v.eyePreview) {
            v.eyePreview?.takeIf { !it.isRecycled }?.recycle()
            v.eyePreview = preview
        }
        v.postInvalidateOnAnimation()
    }

    /** Affiche un bandeau de statut pendant [ms] millisecondes. */
    fun message(text: String, ms: Long = 2_500L) {
        val v = view ?: return
        v.banner = text
        v.bannerUntil = SystemClock.uptimeMillis() + ms
        v.postInvalidateOnAnimation()
    }

    private companion object {
        const val RIPPLE_MS = 650L
    }
}
