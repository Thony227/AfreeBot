package fr.tonorg.autoliker

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.HardwareBuffer
import android.os.Build
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Capture et OCR de l'écran courant. Les rectangles sont exprimés dans le repère
 * de la capture courante : ils ne sont jamais conservés comme coordonnées d'action.
 */
data class VisionLine(val value: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

data class VisionSnapshot(
    val width: Int,
    val height: Int,
    val lines: List<VisionLine>,
    val capturedAt: Long,
    val visualSignature: Long,
    val textSignature: Long,
    val iconCandidates: List<VisualIconCandidate>,
    val previewBitmap: Bitmap,
    val uiRegions: List<DetectedUiRegion> = emptyList(),
    /** Full current-frame JPEG for optional PC-side visual analysis; never persisted. */
    val screenshotJpeg: ByteArray = ByteArray(0)
) {
    fun containsAny(vararg terms: String): Boolean =
        lines.any { line -> terms.any { line.value.contains(it, ignoreCase = true) } }

    fun describe(): String = lines.joinToString(" | ") { it.value }.take(700)
}

object ScreenVision {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val visionExecutor by lazy { Executors.newSingleThreadExecutor() }

    /**
     * Capture via AccessibilityService.takeScreenshot (Android 11+), puis OCR et reconnaissance
     * géométrique des icônes. Le callback revient sur le thread principal.
     */
    fun observe(service: AccessibilityService, callback: (Result<VisionSnapshot>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(Result.failure(UnsupportedOperationException("Capture d'écran accessible à partir d'Android 11")))
            return
        }
        // L'overlay de contrôle contient des formes et du texte qui peuvent contaminer
        // l'OCR/la détection (ex. faux cœur près de la capsule). On le masque uniquement
        // pendant la prise de vue, puis on le réaffiche dès que le buffer est reçu.
        val botService = service as? BotService
        botService?.setVisionOverlayHidden(true)
        service.mainExecutor.execute {
            android.os.Handler(service.mainLooper).postDelayed({
                try {
                    service.takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        { command -> service.mainExecutor.execute(command) },
                        object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    botService?.setVisionOverlayHidden(false)
                    val bitmap = try {
                        val buffer: HardwareBuffer = result.hardwareBuffer
                        try {
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            buffer.close()
                        }
                    } catch (e: Exception) {
                        null
                    }
                    if (bitmap == null) {
                        callback(Result.failure(IllegalStateException("Capture écran indisponible")))
                        return
                    }
                    recognizer.process(InputImage.fromBitmap(bitmap, 0))
                        .addOnSuccessListener { text ->
                            // Le calcul des contours peut être coûteux sur un A21s : il ne doit
                            // pas bloquer le thread UI/accessibilité.
                            visionExecutor.execute {
                                val snapshotResult = try {
                                    Result.success(toSnapshot(bitmap, text, service))
                                } catch (error: Exception) {
                                    Result.failure(error)
                                } finally {
                                    bitmap.recycle()
                                }
                                service.mainExecutor.execute { callback(snapshotResult) }
                            }
                        }
                        .addOnFailureListener { error ->
                            bitmap.recycle()
                            callback(Result.failure(error))
                        }
                }

                override fun onFailure(errorCode: Int) {
                    botService?.setVisionOverlayHidden(false)
                    callback(Result.failure(IllegalStateException("Échec capture écran : $errorCode")))
                }
                        }
                    )
                } catch (error: Exception) {
                    botService?.setVisionOverlayHidden(false)
                    callback(Result.failure(error))
                }
            }, 120L)
        }
    }

    /**
     * Empreinte légère de l'image entière. Elle permet de vérifier un changement visuel même
     * lorsque l'OCR ne trouve aucun texte (vidéo sans sous-titres, image, etc.).
     */
    private fun visualSignature(bitmap: Bitmap): Long {
        var hash = -3750763034362895579L // FNV-1a 64 bits
        val columns = 24
        val rows = 24
        // Zone centrale du contenu vidéo : on écarte le bandeau des yeux, les commandes du
        // bord droit et les animations de l'overlay pour éviter les fausses confirmations.
        val left = (bitmap.width * 0.08f).toInt()
        val right = (bitmap.width * 0.82f).toInt()
        val top = (bitmap.height * 0.20f).toInt()
        val bottom = (bitmap.height * 0.82f).toInt()
        for (gy in 0 until rows) {
            val y = (top + (gy + 0.5f) * (bottom - top) / rows).toInt().coerceIn(0, bitmap.height - 1)
            for (gx in 0 until columns) {
                val x = (left + (gx + 0.5f) * (right - left) / columns).toInt().coerceIn(0, bitmap.width - 1)
                val pixel = bitmap.getPixel(x, y)
                val quantized = ((Color.red(pixel) shr 4) shl 8) or
                    ((Color.green(pixel) shr 4) shl 4) or (Color.blue(pixel) shr 4)
                hash = (hash xor quantized.toLong()) * 1099511628211L
            }
        }
        return hash
    }

    private fun toSnapshot(bitmap: Bitmap, text: Text, service: AccessibilityService): VisionSnapshot {
        val lines = text.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                VisionLine(
                    line.text.trim(),
                    box.left.coerceIn(0, bitmap.width),
                    box.top.coerceIn(0, bitmap.height),
                    box.right.coerceIn(0, bitmap.width),
                    box.bottom.coerceIn(0, bitmap.height)
                )
            }
        }
        // Analyse la capture complète avant de la recycler. Seuls les rectangles et scores survivent.
        val iconCandidates = VisualIconDetector.detect(bitmap)
        // Full OmniParser V2 ONNX detector runs off the accessibility/UI thread. It only returns regions;
        // semantics still require OCR, accessibility evidence and an icon captioner.
        val uiRegions = OmniParserV3Detector.get(service)?.let { detector ->
            runCatching { detector.detect(bitmap) }.getOrDefault(emptyList())
        } ?: emptyList()
        // The eyes thumbnail shows the entire current screen, including the right-side
        // Like controls and the top-right refresh command (not only the central video crop).
        val previewHeight = (96f * bitmap.height / bitmap.width).toInt().coerceAtLeast(96)
        val preview = Bitmap.createScaledBitmap(bitmap, 96, previewHeight, true)
        if (uiRegions.isNotEmpty()) {
            val scaleX = 96f / bitmap.width
            val scaleY = previewHeight.toFloat() / bitmap.height
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = Color.CYAN
            }
            val canvas = Canvas(preview)
            uiRegions.asSequence().sortedByDescending { it.confidence }.take(40).forEach { region ->
                canvas.drawRect(
                    region.bounds.left * scaleX,
                    region.bounds.top * scaleY,
                    region.bounds.right * scaleX,
                    region.bounds.bottom * scaleY,
                    boxPaint
                )
            }
        }
        // Signature du texte reconnu : plus fiable qu'une simple différence de pixels vidéo
        // pour confirmer qu'un changement de fil a réellement eu lieu après actualisation.
        val textSignature = lines
            // Les sous-titres et textes incrustés au centre de la vidéo peuvent changer à chaque
            // image. On privilégie les métadonnées proches du bas de l'interface Shorts.
            .filter { it.top >= bitmap.height * 0.62f }
            .map { it.value.lowercase().replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 3 && !it.matches(Regex("[0-9\\s:.,]+")) }
            .sorted()
            .joinToString("|")
            .hashCode()
            .toLong()
        val screenshotJpeg = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 72, output)
            output.toByteArray()
        }
        return VisionSnapshot(
            bitmap.width, bitmap.height, lines, System.currentTimeMillis(),
            visualSignature(bitmap), textSignature, iconCandidates, preview, uiRegions,
            screenshotJpeg
        )
    }
}
