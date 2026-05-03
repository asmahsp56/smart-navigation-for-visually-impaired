package com.smartnav.detection

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import java.io.Closeable
import kotlin.math.max
import kotlin.math.min

/**
 * YOLOv8n TFLite object detector — auto-detects output tensor format.
 *
 * Supports both common YOLOv8 export shapes:
 *   - [1, 84, 8400]  (transposed — what some converters produce)
 *   - [1, 8400, 84]  (default Ultralytics export)
 *
 * Each prediction = 4 box coords (cx, cy, w, h) + 80 COCO class scores.
 */
class ObjectDetector(
    context: Context,
    modelFile: String = "yolov8n_float32.tflite",
    labelFile: String = "coco_labels.txt"
) : Closeable {

    companion object {
        private const val TAG = "ObjectDetector"
        const val INPUT_SIZE = 640
        private const val NUM_CLASSES = 80
        private const val IOU_THRESHOLD = 0.45f
        private const val MIN_BOX_PIXELS = 20f

        // Lower default to give detections a chance — was 0.50
        private const val DEFAULT_CONFIDENCE = 0.25f
    }

    @Volatile var confidenceThreshold: Float = DEFAULT_CONFIDENCE

    private val interpreter: Interpreter
    private val labels: List<String>
    private var gpuDelegate: GpuDelegate? = null

    // These get filled in by inspecting the model's output tensor at init time
    private val outputShape: IntArray
    private val isTransposed: Boolean   // true => [1, 84, 8400], false => [1, 8400, 84]
    private val numPredictions: Int

    private val imageProcessor = ImageProcessor.Builder()
        .add(ResizeOp(INPUT_SIZE, INPUT_SIZE, ResizeOp.ResizeMethod.BILINEAR))
        .add(NormalizeOp(0f, 255f))
        .build()

    init {
        // Start with CPU-only — GPU delegate causes crashes with some YOLOv8 ops on certain devices.
        // We'll re-enable it only if the model loads cleanly.
        val options = Interpreter.Options().apply {
            setNumThreads(4)
            try {
                val compat = CompatibilityList()
                if (compat.isDelegateSupportedOnThisDevice) {
                    gpuDelegate = GpuDelegate(compat.bestOptionsForThisDevice)
                    addDelegate(gpuDelegate)
                    Log.d(TAG, "Using GPU delegate")
                } else {
                    Log.d(TAG, "GPU delegate not supported, using CPU with 4 threads")
                }
            } catch (e: Exception) {
                Log.w(TAG, "GPU delegate failed, falling back to CPU: ${e.message}")
            }
        }

        val modelBuffer = FileUtil.loadMappedFile(context, modelFile)
        interpreter = Interpreter(modelBuffer, options)
        labels = FileUtil.loadLabels(context, labelFile)

        // ---- Inspect input/output tensor shapes (CRITICAL for correct decoding) ----
        val inputTensor = interpreter.getInputTensor(0)
        val outputTensor = interpreter.getOutputTensor(0)
        outputShape = outputTensor.shape()

        Log.d(TAG, "===== MODEL DETAILS =====")
        Log.d(TAG, "Input  shape: ${inputTensor.shape().toList()}  type: ${inputTensor.dataType()}")
        Log.d(TAG, "Output shape: ${outputShape.toList()}  type: ${outputTensor.dataType()}")
        Log.d(TAG, "Labels loaded: ${labels.size}")

        // YOLOv8 output is 3D: [1, ?, ?]
        // If shape[1] == 84 → transposed format: [1, 84, 8400]
        // If shape[2] == 84 → default format:    [1, 8400, 84]
        when {
            outputShape.size == 3 && outputShape[1] == (4 + NUM_CLASSES) -> {
                isTransposed = true
                numPredictions = outputShape[2]
            }
            outputShape.size == 3 && outputShape[2] == (4 + NUM_CLASSES) -> {
                isTransposed = false
                numPredictions = outputShape[1]
            }
            else -> {
                throw IllegalStateException(
                    "Unexpected output shape ${outputShape.toList()}. " +
                            "Expected [1, 84, N] or [1, N, 84] for YOLOv8 with 80 COCO classes."
                )
            }
        }
        Log.d(TAG, "Format: ${if (isTransposed) "TRANSPOSED [1,84,N]" else "STANDARD [1,N,84]"}")
        Log.d(TAG, "Anchor predictions: $numPredictions")
        Log.d(TAG, "=========================")
    }

    @Synchronized
    fun detect(bitmap: Bitmap, viewWidth: Int, viewHeight: Int): List<DetectionResult> {
        val tensorImage = TensorImage(org.tensorflow.lite.DataType.FLOAT32)
        tensorImage.load(bitmap)
        val processed = imageProcessor.process(tensorImage)

        // Allocate output buffer matching the actual model shape
        val output = if (isTransposed) {
            Array(1) { Array(4 + NUM_CLASSES) { FloatArray(numPredictions) } }
        } else {
            Array(1) { Array(numPredictions) { FloatArray(4 + NUM_CLASSES) } }
        }

        try {
            interpreter.run(processed.buffer, output)
        } catch (e: Exception) {
            Log.e(TAG, "Inference failed: ${e.message}", e)
            return emptyList()
        }

        val candidates = mutableListOf<DetectionResult>()

        // Track max confidence seen this frame for debugging
        var maxConfSeen = 0f

        if (isTransposed) {
            // Output shape [1, 84, N]:  out[0][channel][prediction]
            val out = output[0] as Array<FloatArray>
            for (i in 0 until numPredictions) {
                var bestClass = -1
                var bestScore = 0f
                for (c in 0 until NUM_CLASSES) {
                    val score = out[4 + c][i]
                    if (score > bestScore) { bestScore = score; bestClass = c }
                }
                if (bestScore > maxConfSeen) maxConfSeen = bestScore
                if (bestScore < confidenceThreshold || bestClass < 0) continue
                if (bestClass >= labels.size) continue

                val cx = out[0][i]; val cy = out[1][i]
                val w  = out[2][i]; val h  = out[3][i]
                addCandidate(candidates, labels[bestClass], bestScore, cx, cy, w, h, viewWidth, viewHeight)
            }
        } else {
            // Output shape [1, N, 84]:  out[0][prediction][channel]
            val out = output[0] as Array<FloatArray>
            for (i in 0 until numPredictions) {
                val row = out[i]
                var bestClass = -1
                var bestScore = 0f
                for (c in 0 until NUM_CLASSES) {
                    val score = row[4 + c]
                    if (score > bestScore) { bestScore = score; bestClass = c }
                }
                if (bestScore > maxConfSeen) maxConfSeen = bestScore
                if (bestScore < confidenceThreshold || bestClass < 0) continue
                if (bestClass >= labels.size) continue

                val cx = row[0]; val cy = row[1]; val w = row[2]; val h = row[3]
                addCandidate(candidates, labels[bestClass], bestScore, cx, cy, w, h, viewWidth, viewHeight)
            }
        }

        // Periodic debug log so we can see what's happening
        debugTickCounter++
        if (debugTickCounter % 30 == 0) {
            Log.d(TAG, "Frame $debugTickCounter: maxConf=${"%.3f".format(maxConfSeen)}, " +
                    "kept=${candidates.size}, threshold=$confidenceThreshold")
        }

        return nonMaxSuppression(candidates)
    }

    private var debugTickCounter = 0

    private fun addCandidate(
        out: MutableList<DetectionResult>,
        label: String, score: Float,
        cx: Float, cy: Float, w: Float, h: Float,
        viewW: Int, viewH: Int
    ) {
        // YOLOv8 outputs are normalized [0..1] on Ultralytics exports, but some converters
        // output in pixel space [0..640]. We auto-detect by looking at the magnitude.
        val (ncx, ncy, nw, nh) = if (cx > 1.5f || cy > 1.5f) {
            // Pixel space (0..640) → normalize
            arrayOf(cx / INPUT_SIZE, cy / INPUT_SIZE, w / INPUT_SIZE, h / INPUT_SIZE)
        } else {
            // Already normalized
            arrayOf(cx, cy, w, h)
        }

        val x1 = (ncx - nw / 2f)
        val y1 = (ncy - nh / 2f)
        val x2 = (ncx + nw / 2f)
        val y2 = (ncy + nh / 2f)

        val left   = max(0f, x1 * viewW)
        val top    = max(0f, y1 * viewH)
        val right  = min(viewW.toFloat(),  x2 * viewW)
        val bottom = min(viewH.toFloat(), y2 * viewH)

        val rect = RectF(left, top, right, bottom)
        if (rect.width() < MIN_BOX_PIXELS || rect.height() < MIN_BOX_PIXELS) return

        val risk = computeRisk(rect, viewW, viewH)
        out.add(DetectionResult(label, score, rect, risk))
    }

    private fun computeRisk(box: RectF, viewW: Int, viewH: Int): DetectionResult.RiskLevel {
        val frameArea = viewW.toFloat() * viewH.toFloat()
        val boxArea = box.width() * box.height()
        val ratio = boxArea / frameArea
        return when {
            ratio > 0.25f -> DetectionResult.RiskLevel.CLOSE
            ratio > 0.08f -> DetectionResult.RiskLevel.MEDIUM
            else          -> DetectionResult.RiskLevel.FAR
        }
    }

    private fun nonMaxSuppression(boxes: List<DetectionResult>): List<DetectionResult> {
        if (boxes.isEmpty()) return emptyList()
        val sorted = boxes.sortedByDescending { it.confidence }.toMutableList()
        val kept = mutableListOf<DetectionResult>()
        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            kept.add(best)
            val it = sorted.iterator()
            while (it.hasNext()) {
                val other = it.next()
                if (other.label == best.label && iou(best.box, other.box) > IOU_THRESHOLD) {
                    it.remove()
                }
            }
        }
        return kept
    }

    private fun iou(a: RectF, b: RectF): Float {
        val xx1 = max(a.left, b.left); val yy1 = max(a.top, b.top)
        val xx2 = min(a.right, b.right); val yy2 = min(a.bottom, b.bottom)
        val w = max(0f, xx2 - xx1); val h = max(0f, yy2 - yy1)
        val inter = w * h
        val union = a.width() * a.height() + b.width() * b.height() - inter
        return if (union <= 0f) 0f else inter / union
    }

    override fun close() {
        interpreter.close()
        gpuDelegate?.close()
        gpuDelegate = null
    }
}