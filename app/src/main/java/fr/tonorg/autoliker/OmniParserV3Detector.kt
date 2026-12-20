package fr.tonorg.autoliker

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.SessionOptions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.roundToInt

/** Interactable region found on one live screenshot frame by OmniParser V2 YOLOv9-E. */
data class DetectedUiRegion(
    val bounds: Rect,
    val confidence: Float,
    val classId: Int = 0
)

/**
 * Full-precision ONNX execution of OmniParser V2's MIT-licensed icon_detect_v3 YOLOv9-E model.
 * The model detects interactable regions only; Florence-2 captioning is required to identify
 * what an icon means. All bounds are frame-local and must not be persisted as tap coordinates.
 */
internal class OmniParserV3Detector private constructor(
    private val context: Context
) : AutoCloseable {
    companion object {
        private const val MODEL_ASSET = "models/omniparser-icon-detect-v3.onnx"
        private const val MODEL_FILE = "omniparser-icon-detect-v3.onnx"
        private const val INPUT_SIZE = 1280
        private const val CONF_THRESHOLD = 0.05f
        private const val IOU_THRESHOLD = 0.45f
        private const val MAX_PRE_NMS = 5000
        private const val MAX_DETECTIONS = 1000
        private val STRIDES = intArrayOf(8, 16, 32)
        private val OUTPUT_NAMES = setOf(
            "class_s8", "ltrb_s8",
            "class_s16", "ltrb_s16",
            "class_s32", "ltrb_s32"
        )

        @Volatile private var instance: OmniParserV3Detector? = null
        @Volatile private var unavailable = false

        fun get(context: Context): OmniParserV3Detector? {
            instance?.let { return it }
            if (unavailable) return null
            return synchronized(this) {
                instance ?: if (unavailable) null else runCatching {
                    OmniParserV3Detector(context.applicationContext)
                }.onFailure {
                    unavailable = true
                }.getOrNull()?.also { instance = it }
            }
        }
    }

    private data class Candidate(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val score: Float
    )

    private val environment = OrtEnvironment.getEnvironment()
    private val sessionOptions: SessionOptions
    private val session: OrtSession
    private val inputName: String
    private val closed = AtomicBoolean(false)

    init {
        val modelFile = File(context.filesDir, MODEL_FILE)
        if (!modelFile.exists() || modelFile.length() < 20_000_000L) {
            context.assets.open(MODEL_ASSET).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        require(modelFile.length() > 20_000_000L) { "OmniParser V2 ONNX model is incomplete" }

        sessionOptions = SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            setOptimizationLevel(SessionOptions.OptLevel.ALL_OPT)
        }
        session = environment.createSession(modelFile.absolutePath, sessionOptions)
        inputName = session.inputNames.firstOrNull()
            ?: error("OmniParser V2 detector has no input tensor")
        require(session.outputNames.containsAll(OUTPUT_NAMES)) {
            "OmniParser V2 detector output names do not match the exported model"
        }
    }

    /** Detects interactable regions in the current frame. No coordinates survive this call. */
    fun detect(source: Bitmap): List<DetectedUiRegion> {
        check(!closed.get()) { "Detector is closed" }
        if (source.isRecycled || source.width < 2 || source.height < 2) return emptyList()

        val scale = minOf(
            INPUT_SIZE.toFloat() / source.width,
            INPUT_SIZE.toFloat() / source.height
        )
        val resizedWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
        val resizedHeight = (source.height * scale).roundToInt().coerceAtLeast(1)

        // Match the official OmniParser v2 preprocessing: letterbox anchored at (0, 0).
        val inputBitmap = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(inputBitmap)
            canvas.drawColor(Color.rgb(114, 114, 114))
            canvas.drawBitmap(
                source,
                null,
                RectF(0f, 0f, resizedWidth.toFloat(), resizedHeight.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )

            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            inputBitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            val inputBuffer = ByteBuffer
                .allocateDirect(3 * INPUT_SIZE * INPUT_SIZE * 4)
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
                session.run(mapOf(inputName to tensor), OUTPUT_NAMES).use { result ->
                    val candidates = ArrayList<Candidate>()
                    for (level in STRIDES.indices) {
                        val stride = STRIDES[level]
                        val grid = INPUT_SIZE / stride
                        val planeSizeForLevel = grid * grid
                        val className = "class_s$stride"
                        val ltrbName = "ltrb_s$stride"
                        val classOutput = result.get(className).get() as OnnxTensor
                        val ltrbOutput = result.get(ltrbName).get() as OnnxTensor
                        val classValues = classOutput.floatBuffer
                        val ltrbValues = ltrbOutput.floatBuffer

                        for (index in 0 until planeSizeForLevel) {
                            val logit = classValues.get(index)
                            val score = (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat()
                            if (score < CONF_THRESHOLD) continue

                            val gridX = index % grid
                            val gridY = index / grid
                            val centerX = gridX + 0.5f
                            val centerY = gridY + 0.5f
                            val left = ltrbValues.get(index)
                            val top = ltrbValues.get(planeSizeForLevel + index)
                            val right = ltrbValues.get(2 * planeSizeForLevel + index)
                            val bottom = ltrbValues.get(3 * planeSizeForLevel + index)

                            val x1 = ((centerX - left) * stride) / scale
                            val y1 = ((centerY - top) * stride) / scale
                            val x2 = ((centerX + right) * stride) / scale
                            val y2 = ((centerY + bottom) * stride) / scale
                            val bounded = Candidate(
                                x1.coerceIn(0f, source.width.toFloat()),
                                y1.coerceIn(0f, source.height.toFloat()),
                                x2.coerceIn(0f, source.width.toFloat()),
                                y2.coerceIn(0f, source.height.toFloat()),
                                score
                            )
                            if (bounded.right > bounded.left && bounded.bottom > bounded.top) {
                                candidates.add(bounded)
                            }
                        }
                    }

                    candidates.sortByDescending { it.score }
                    val preNms = if (candidates.size > MAX_PRE_NMS) {
                        candidates.subList(0, MAX_PRE_NMS)
                    } else candidates
                    val selected = ArrayList<Candidate>()
                    for (candidate in preNms) {
                        if (selected.none { intersectionOverUnion(it, candidate) > IOU_THRESHOLD }) {
                            selected.add(candidate)
                            if (selected.size >= MAX_DETECTIONS) break
                        }
                    }
                    return selected.map { candidate ->
                        DetectedUiRegion(
                            Rect(
                                candidate.left.roundToInt().coerceIn(0, source.width),
                                candidate.top.roundToInt().coerceIn(0, source.height),
                                candidate.right.roundToInt().coerceIn(0, source.width),
                                candidate.bottom.roundToInt().coerceIn(0, source.height)
                            ),
                            candidate.score
                        )
                    }.filter { !it.bounds.isEmpty }
                }
            }
        } finally {
            inputBitmap.recycle()
        }
    }

    private fun intersectionOverUnion(a: Candidate, b: Candidate): Float {
        val intersectionWidth = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
        val intersectionHeight = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        val intersection = intersectionWidth * intersectionHeight
        if (intersection <= 0f) return 0f
        val areaA = (a.right - a.left) * (a.bottom - a.top)
        val areaB = (b.right - b.left) * (b.bottom - b.top)
        val union = areaA + areaB - intersection
        return if (union <= 0f) 0f else intersection / union
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            session.close()
            sessionOptions.close()
        }
    }
}
