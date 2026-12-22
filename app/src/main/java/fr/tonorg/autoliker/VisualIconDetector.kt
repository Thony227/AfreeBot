package fr.tonorg.autoliker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/** Forme reconnue dans la capture courante. Les coordonnées sont celles de cette capture. */
enum class VisualIconKind { HEART, REFRESH }

data class VisualIconCandidate(
    val kind: VisualIconKind,
    val bounds: FrameBounds,
    val confidence: Float,
    /** Pour le cœur : true = rempli, false = contour, null = état indéterminé. */
    val filled: Boolean? = null
)

/**
 * Reconnaissance géométrique légère, sans modèle téléchargé ni bibliothèque CV native.
 *
 * Le détecteur compare les contours Sobel de la capture à deux gabarits vectoriels (cœur et
 * flèche circulaire). Il ne décide jamais seul d'un appui : BotService doit associer le centre
 * du candidat à un nœud réellement cliquable dans l'arbre d'accessibilité.
 */
internal object VisualIconDetector {
    private const val TEMPLATE_SIZE = 32
    private val sizes = intArrayOf(22, 26, 30, 34, 38, 42, 46, 50)

    fun detect(bitmap: Bitmap): List<VisualIconCandidate> {
        if (bitmap.width < 120 || bitmap.height < 240) return emptyList()
        val edges = edgeMap(bitmap)
        val results = ArrayList<VisualIconCandidate>(2)
        detectBest(bitmap, edges, VisualIconKind.HEART, heartTemplate(), results)
        detectBest(bitmap, edges, VisualIconKind.REFRESH, refreshTemplate(), results)
        return results
    }

    private fun detectBest(
        bitmap: Bitmap,
        edges: BooleanArray,
        kind: VisualIconKind,
        template: List<Pair<Int, Int>>,
        output: MutableList<VisualIconCandidate>
    ) {
        // Régions de recherche relatives à l'écran : elles limitent le calcul, jamais le point d'appui.
        val roi = when (kind) {
            VisualIconKind.HEART -> Rect(
                (bitmap.width * 0.78f).toInt(), (bitmap.height * 0.38f).toInt(),
                (bitmap.width * 0.995f).toInt(), (bitmap.height * 0.70f).toInt()
            )
            VisualIconKind.REFRESH -> Rect(
                (bitmap.width * 0.78f).toInt(), (bitmap.height * 0.01f).toInt(),
                (bitmap.width * 0.995f).toInt(), (bitmap.height * 0.18f).toInt()
            )
        }
        var bestScore = 0f
        var best: Rect? = null
        val stride = max(2, (bitmap.width / 240).coerceAtMost(4))
        for (size in sizes) {
            val stepX = max(2, stride)
            val stepY = max(2, stride)
            var y = roi.top
            while (y + size < roi.bottom) {
                var x = roi.left
                while (x + size < roi.right) {
                    var matched = 0
                    for ((tx, ty) in template) {
                        val px = x + tx * size / TEMPLATE_SIZE
                        val py = y + ty * size / TEMPLATE_SIZE
                        if (hasEdgeNear(edges, bitmap.width, bitmap.height, px, py, 2)) matched++
                    }
                    val recall = matched.toFloat() / template.size
                    if (recall >= 0.70f) {
                        // Écarte les patches vidéo très texturés : un vrai pictogramme doit
                        // correspondre au gabarit sans être noyé dans des contours parasites.
                        var localEdges = 0
                        for (py in y until y + size) for (px in x until x + size) {
                            if (edges[py * bitmap.width + px]) localEdges++
                        }
                        val expectedEdges = template.size * size / TEMPLATE_SIZE * 1.25f
                        val precision = min(1f, expectedEdges / max(1f, localEdges.toFloat()))
                        val score = recall * precision
                        if (score > bestScore) {
                            bestScore = score
                            best = Rect(x, y, x + size, y + size)
                        }
                    }
                    x += stepX
                }
                y += stepY
            }
        }
        // Seuil conservateur : un simple cercle ou une zone texturée ne suffit pas.
        if (best != null && bestScore >= 0.74f) {
            val filled = if (kind == VisualIconKind.HEART) isHeartFilled(bitmap, best) else null
            output.add(VisualIconCandidate(kind, FrameBounds(best.left, best.top, best.right, best.bottom), bestScore, filled))
        }
    }

    /**
     * Sur AFree, ce n'est pas le dessin blanc du cœur qui devient orange :
     * c'est le disque circulaire derrière le cœur. Le gabarit détecte le cœur,
     * puis on échantillonne l'anneau du bouton autour de ce gabarit, dans la capture actuelle.
     * Orange = déjà aimé ; fond sombre = contour/non aimé. Si les pixels sont incohérents,
     * l'état reste indéterminé et aucun appui n'est envoyé.
     */
    private fun isHeartFilled(bitmap: Bitmap, bounds: Rect): Boolean? {
        if (bounds.width() < 12 || bounds.height() < 12) return null
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val rx = bounds.width() * 1.05f
        val ry = bounds.height() * 1.05f
        // Huit points répartis sur le disque de fond, à l'extérieur du glyphe du cœur.
        val offsets = listOf(
            0f to -0.78f, 0.55f to -0.55f, 0.78f to 0f, 0.55f to 0.55f,
            0f to 0.78f, -0.55f to 0.55f, -0.78f to 0f, -0.55f to -0.55f
        )
        val hsv = FloatArray(3)
        val hues = FloatArray(offsets.size)
        val saturations = FloatArray(offsets.size)
        val values = FloatArray(offsets.size)
        for (index in offsets.indices) {
            val (ox, oy) = offsets[index]
            val x = (cx + rx * ox).toInt().coerceIn(0, bitmap.width - 1)
            val y = (cy + ry * oy).toInt().coerceIn(0, bitmap.height - 1)
            Color.colorToHSV(bitmap.getPixel(x, y), hsv)
            hues[index] = hsv[0]
            saturations[index] = hsv[1]
            values[index] = hsv[2]
        }
        return classifyHeartColorSamples(hues, saturations, values)
    }

    /** Pure classifier, kept separate so orange/transparent behavior is covered by JVM tests. */
    internal fun classifyHeartColorSamples(
        hues: FloatArray,
        saturations: FloatArray,
        values: FloatArray
    ): Boolean? {
        require(hues.size == saturations.size && hues.size == values.size)
        if (hues.isEmpty()) return null
        var orangePixels = 0
        for (index in hues.indices) {
            // Large plage orange pour tolérer les variations de luminosité et de compression.
            if (hues[index] in 12f..55f && saturations[index] >= 0.42f && values[index] >= 0.38f) {
                orangePixels++
            }
        }
        // Une majorité d'échantillons orange confirme l'état aimé.
        if (orangePixels * 2 >= hues.size) return true
        // Aucun échantillon orange : cohérent avec le pictogramme transparent/non aimé.
        // Un ou deux pixels orange sont ambigus (contenu vidéo visible à travers le cœur).
        if (orangePixels == 0) return false
        return null
    }

    private fun edgeMap(bitmap: Bitmap): BooleanArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val gray = IntArray(pixels.size) { i ->
            val c = pixels[i]
            (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        val edges = BooleanArray(pixels.size)
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                val gx = -gray[i - width - 1] + gray[i - width + 1] -
                    2 * gray[i - 1] + 2 * gray[i + 1] -
                    gray[i + width - 1] + gray[i + width + 1]
                val gy = -gray[i - width - 1] - 2 * gray[i - width] - gray[i - width + 1] +
                    gray[i + width - 1] + 2 * gray[i + width] + gray[i + width + 1]
                edges[i] = kotlin.math.abs(gx) + kotlin.math.abs(gy) >= 360
            }
        }
        return edges
    }

    private fun hasEdgeNear(edges: BooleanArray, width: Int, height: Int, x: Int, y: Int, radius: Int): Boolean {
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val px = x + dx
            val py = y + dy
            if (px in 0 until width && py in 0 until height && edges[py * width + px]) return true
        }
        return false
    }

    private fun heartTemplate(): List<Pair<Int, Int>> {
        val bitmap = Bitmap.createBitmap(TEMPLATE_SIZE, TEMPLATE_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path().apply {
            moveTo(16f, 27f)
            cubicTo(13f, 24f, 4f, 17f, 4f, 11f)
            cubicTo(4f, 4f, 13f, 2f, 16f, 9f)
            cubicTo(19f, 2f, 28f, 4f, 28f, 11f)
            cubicTo(28f, 17f, 19f, 24f, 16f, 27f)
        }
        canvas.drawPath(path, paint)
        return points(bitmap)
    }

    private fun refreshTemplate(): List<Pair<Int, Int>> {
        val bitmap = Bitmap.createBitmap(TEMPLATE_SIZE, TEMPLATE_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path().apply {
            // Arc presque circulaire, ouvert en haut à droite, terminé par une pointe de flèche.
            moveTo(24f, 10f)
            cubicTo(21f, 5f, 15f, 3f, 10f, 6f)
            cubicTo(4f, 9f, 3f, 17f, 7f, 22f)
            cubicTo(11f, 27f, 19f, 28f, 24f, 23f)
            moveTo(24f, 10f)
            lineTo(24f, 4f)
            moveTo(24f, 10f)
            lineTo(18f, 10f)
        }
        canvas.drawPath(path, paint)
        return points(bitmap)
    }

    private fun points(bitmap: Bitmap): List<Pair<Int, Int>> {
        val pixels = IntArray(TEMPLATE_SIZE * TEMPLATE_SIZE)
        bitmap.getPixels(pixels, 0, TEMPLATE_SIZE, 0, 0, TEMPLATE_SIZE, TEMPLATE_SIZE)
        val points = ArrayList<Pair<Int, Int>>()
        for (y in 1 until TEMPLATE_SIZE - 1) for (x in 1 until TEMPLATE_SIZE - 1) {
            val current = Color.alpha(pixels[y * TEMPLATE_SIZE + x]) > 100
            if (!current) continue
            // Ne conserve que le contour du gabarit : comparer toute l'épaisseur du trait
            // aux contours Sobel de l'écran pénaliserait artificiellement les vrais pictogrammes.
            val boundary = !(
                Color.alpha(pixels[y * TEMPLATE_SIZE + x - 1]) > 100 &&
                Color.alpha(pixels[y * TEMPLATE_SIZE + x + 1]) > 100 &&
                Color.alpha(pixels[(y - 1) * TEMPLATE_SIZE + x]) > 100 &&
                Color.alpha(pixels[(y + 1) * TEMPLATE_SIZE + x]) > 100
            )
            if (boundary) points.add(x to y)
        }
        bitmap.recycle()
        return points
    }
}
