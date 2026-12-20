package fr.tonorg.autoliker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Paint
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.SessionOptions
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** Generic interactable-region detection returned by GPA-GUI-Detector. */
data class DetectedUiRegion(
    val bounds: Rect,
    val confidence: Float,
    val classId: Int
)

/**
 * Runs the full-precision GPA-GUI-Detector ONNX model on the current screenshot.
 *
 * Important: this checkpoint has only one semantic class ("icon"). It locates UI regions;
 * it does not tell whether an icon means Like, Refresh, Profile, or another action.
 */
internal class GpaGuiDetector private constructor(
    private val context: Context
) : AutoCloseable {
    companion object {
        private const val MODEL_ASSET = "models/gpa-gui-detector.onnx"
        private const val MODEL_FILE = "gpa-gui-detector.onnx"
        private const val INPUT_SIZE = 1280
        private const val MIN_CONFIDENCE = 0.05f

        @Volatile private var instance: GpaGuiDetector? = null
        @Volatile private var unavailable = false

        fun get(context: Context): GpaGuiDetector? {
            instance?.let { return it }
            if (unavailable) return null
            return synchronized(this) {
                instance ?: if (unavailable) null else runCatching {
                    GpaGuiDetector(context.applicationContext)
                }.onFailure {
                    unavailable = true
                }.getOrNull()?.also { instance = it }
            }
        }
    }

    private val environment = OrtEnvironment.getEnvironment()
    private val sessionOptions: SessionOptions
    private val session: OrtSession
    private val inputName: String
    private val closed = AtomicBoolean(false)

    init {
        val modelFile = File(context.filesDir, MODEL_FILE)
        if (!modelFile.exists() || modelFile.length() < 1_000_000L) {
            context.assets.open(MODEL_ASSET).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        require(modelFile.length() > 50_000_000L) { "GPA ONNX model is incomplete" }

        sessionOptions = SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            setOptimizationLevel(SessionOptions.OptLevel.ALL_OPT)
        }
        session = environment.createSession(modelFile.absolutePath, sessionOptions)
        inputName = session.inputNames.firstOrNull()
            ?: error("GPA model has no input tensor")
    }

    /** Detects generic icon regions in this frame. No coordinates survive this call. */
    fun detect(source: Bitmap): List<DetectedUiRegion> {
        check(!closed.get()) { "Detector is closed" }
        if (source.isRecycled || source.width < 2 || source.height < 2) return emptyList()

        val scale = minOf(
            INPUT_SIZE.toFloat() / source.width,
            INPUT_SIZE.toFloat() / source.height
        )
        val resizedWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
        val resizedHeight = (source.height * scale).roundToInt().coerceAtLeast(1)
        val padLeft = (INPUT_SIZE - resizedWidth) / 2
        val padTop = (INPUT_SIZE - resizedHeight) / 2

        val inputBitmap = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(inputBitmap)
            canvas.drawColor(Color.rgb(114, 114, 114))
            canvas.drawBitmap(
                source,
                null,
                RectF(
                    padLeft.toFloat(),
                    padTop.toFloat(),
                    (padLeft + resizedWidth).toFloat(),
                    (padTop + resizedHeight).toFloat()
                ),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )

            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            inputBitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            val inputBuffer = ByteBuffer
                .allocateDirect(1 * 3 * INPUT_SIZE * INPUT_SIZE * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

            val planeSize = INPUT_SIZE * INPUT_SIZE
            for (index in pixels.indices) {
                val pixel = pixels[index]
                inputBuffer.put(index, Color.red(pixel) / 255f)
                inputBuffer.put(planeSize + index, Color.green(pixel) / 255f)
                inputBuffer.put(2 * planeSize + index, Color.blue(pixel) / 255f)
            }
            inputBuffer.position(0)

            OnnxTensor.createTensor(
                environment,
                inputBuffer,
                longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
            ).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val output = result[0] as? OnnxTensor ?: return emptyList()
                    val values = output.floatBuffer
                    val detections = ArrayList<DetectedUiRegion>()
                    // Export metadata confirms output shape [1, 1000, 6]:
                    // x1, y1, x2, y2, confidence, class_id.
                    while (values.remaining() >= 6) {
                        val x1 = values.get()
                        val y1 = values.get()
                        val x2 = values.get()
                        val y2 = values.get()
                        val confidence = values.get()
                        val classId = values.get().toInt()
                        if (confidence < MIN_CONFIDENCE || classId != 0) continue

                        val left = ((x1 - padLeft) / scale).toInt().coerceIn(0, source.width)
                        val top = ((y1 - padTop) / scale).toInt().coerceIn(0, source.height)
                        val right = ((x2 - padLeft) / scale).toInt().coerceIn(0, source.width)
                        val bottom = ((y2 - padTop) / scale).toInt().coerceIn(0, source.height)
                        if (right > left && bottom > top) {
                            detections.add(
                                DetectedUiRegion(Rect(left, top, right, bottom), confidence, classId)
                            )
                        }
                    }
                    return detections.sortedByDescending { it.confidence }
                }
            }
        } finally {
            inputBitmap.recycle()
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            session.close()
            sessionOptions.close()
        }
    }
}
