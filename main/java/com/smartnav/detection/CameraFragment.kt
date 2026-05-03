package com.smartnav.detection

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.smartnav.databinding.FragmentCameraBinding
import com.smartnav.tts.VoiceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Detection screen.
 *
 * Pipeline:
 *   CameraX PreviewView ──► user sees live feed
 *   CameraX ImageAnalysis ─► every frame ─► ObjectDetector (background thread)
 *                                        └─► BoundingBoxOverlay.setResults() (UI thread)
 *                                        └─► VoiceManager.announceScene() — entire scene at once
 */
class CameraFragment : Fragment() {

    companion object {
        private const val TAG = "CameraFragment"
        private val REQUIRED_PERMS = arrayOf(Manifest.permission.CAMERA)
    }

    private var _binding: FragmentCameraBinding? = null
    private val binding get() = _binding!!

    private lateinit var cameraExecutor: ExecutorService
    private var detector: ObjectDetector? = null
    private var voiceManager: VoiceManager? = null

    @Volatile private var isProcessing = false

    private val cameraPermissionLauncher =
        registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) startCamera()
            else voiceManager?.speak("Camera permission denied. Please enable it in settings.", flush = true)
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCameraBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        cameraExecutor = Executors.newSingleThreadExecutor()
        voiceManager = VoiceManager(requireContext())

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                detector = ObjectDetector(requireContext())
                withContext(Dispatchers.Main) {
                    voiceManager?.speak("Obstacle detection started.")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to init detector", e)
                withContext(Dispatchers.Main) {
                    voiceManager?.speak("Failed to load detection model.")
                }
            }
        }

        if (allPermissionsGranted()) startCamera()
        else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun allPermissionsGranted() = REQUIRED_PERMS.all {
        ContextCompat.checkSelfPermission(requireContext(), it) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(requireContext())
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()

            val preview = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .build()
                .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

            val analyzer = ImageAnalysis.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(cameraExecutor, ::analyzeFrame) }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    viewLifecycleOwner, cameraSelector, preview, analyzer
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera binding failed", e)
            }
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        if (isProcessing) {
            imageProxy.close()
            return
        }
        val det = detector
        if (det == null) {
            imageProxy.close()
            return
        }

        isProcessing = true
        try {
            val viewW = binding.overlay.width
            val viewH = binding.overlay.height
            if (viewW == 0 || viewH == 0) return

            val bitmap = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees
            val rotated = if (rotation != 0) bitmap.rotate(rotation.toFloat()) else bitmap

            val results = det.detect(rotated, viewW, viewH)

            binding.overlay.post {
                if (_binding == null) return@post
                binding.overlay.setResults(results)

                // ✨ KEY CHANGE: Pass entire detection list to VoiceManager.
                // It decides what (if anything) to say, with grouping & throttling.
                if (results.isNotEmpty()) {
                    voiceManager?.announceScene(results, viewW)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Frame analysis error", e)
        } finally {
            imageProxy.close()
            isProcessing = false
        }
    }

    /**
     * ImageProxy → Bitmap helper (YUV_420_888 → NV21 → JPEG → Bitmap).
     */
    private fun ImageProxy.toBitmap(): Bitmap {
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = android.graphics.YuvImage(
            nv21,
            android.graphics.ImageFormat.NV21,
            width, height, null
        )
        val out = java.io.ByteArrayOutputStream()
        yuvImage.compressToJpeg(android.graphics.Rect(0, 0, width, height), 90, out)
        val jpeg = out.toByteArray()
        return android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    }

    private fun Bitmap.rotate(degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cameraExecutor.shutdown()
        detector?.close()
        detector = null
        voiceManager?.shutdown()
        voiceManager = null
        _binding = null
    }
}