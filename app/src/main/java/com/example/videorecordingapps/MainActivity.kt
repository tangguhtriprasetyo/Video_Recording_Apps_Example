package com.example.videorecordingapps

import android.Manifest
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.MediaController
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.videorecordingapps.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService

    private var videoCapture: VideoCapture<Recorder>? = null
    private var currentRecording: Recording? = null
    private var capturedVideoUri: Uri? = null

    // ActivityResultLauncher for picking video from the gallery
    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            Log.d(TAG, "Video selected from gallery: $uri")
            capturedVideoUri = uri
            showVideoPreview(uri, isFromCapture = false)
        } else {
            Log.d(TAG, "No media selected")
        }
    }

    // ActivityResultLauncher for requesting permissions
    private val activityResultLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            var allPermissionsGranted = true
            permissions.entries.forEach {
                if (!it.value) {
                    allPermissionsGranted = false
                }
            }
            if (allPermissionsGranted) {
                startCamera()
            } else {
                Toast.makeText(this, getString(R.string.permissions_not_granted), Toast.LENGTH_SHORT).show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        // Request permissions
        requestPermissions()

        // Set up button listeners
        binding.captureButton.setOnClickListener { captureVideo() }
        binding.galleryButton.setOnClickListener {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
        binding.downloadButton.setOnClickListener {
            capturedVideoUri?.let { startDownload(it) }
        }
        binding.closePreviewButton.setOnClickListener {
            resetToCaptureState()
        }
    }

    private fun requestPermissions() {
        val permissionsToRequest = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        activityResultLauncher.launch(permissionsToRequest.toTypedArray())
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
            }

            // Robust quality selector for 480p with a fallback strategy
            val qualitySelector = QualitySelector.fromOrderedList(
                listOf(Quality.SD),
                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
            )

            val recorder = Recorder.Builder()
                .setQualitySelector(qualitySelector)
                .build()

            videoCapture = VideoCapture.withOutput(recorder)

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, cameraSelector, preview, videoCapture
                )
            } catch (exc: Exception) {
                Log.e(TAG, "Use case binding failed", exc)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun captureVideo() {
        val videoCapture = this.videoCapture ?: return

        binding.captureButton.isEnabled = false

        val curRecording = currentRecording
        if (curRecording != null) {
            // Stop the current recording session.
            curRecording.stop()
            currentRecording = null
            return
        }

        val name = "CameraX-video-" +
                SimpleDateFormat(FILENAME_FORMAT, Locale.US)
                    .format(System.currentTimeMillis()) + ".mp4"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/CameraX-Video")
            }
        }

        val mediaStoreOutputOptions = MediaStoreOutputOptions
            .Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(contentValues)
            .build()

        currentRecording = videoCapture.output
            .prepareRecording(this, mediaStoreOutputOptions)
            .apply {
                if (PermissionChecker.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO
                    ) == PermissionChecker.PERMISSION_GRANTED
                ) {
                    withAudioEnabled()
                }
            }
            .start(ContextCompat.getMainExecutor(this)) { recordEvent ->
                when (recordEvent) {
                    is VideoRecordEvent.Start -> {
                        binding.captureButton.apply {
                            text = getString(R.string.stop_capture)
                            isEnabled = true
                        }
                    }
                    is VideoRecordEvent.Finalize -> {
                        if (!recordEvent.hasError()) {
                            val msg = "Video capture succeeded: ${recordEvent.outputResults.outputUri}"
                            Toast.makeText(baseContext, msg, Toast.LENGTH_SHORT).show()
                            Log.d(TAG, msg)
                            capturedVideoUri = recordEvent.outputResults.outputUri
                            showVideoPreview(capturedVideoUri!!, isFromCapture = true)
                        } else {
                            currentRecording?.close()
                            currentRecording = null
                            Log.e(TAG, "Video capture ends with error: ${recordEvent.error}")
                            resetToCaptureState()
                        }
                    }
                }
            }
    }

    private fun showVideoPreview(uri: Uri, isFromCapture: Boolean) {
        binding.cameraPreview.visibility = View.GONE
        binding.captureButton.visibility = View.GONE
        binding.galleryButton.visibility = View.GONE

        binding.videoPreview.visibility = View.VISIBLE
        binding.closePreviewButton.visibility = View.VISIBLE

        if (isFromCapture) {
            binding.downloadButton.visibility = View.VISIBLE
            // Analyze the video and show results
            val analysisResult = MediaUtils.analyzeVideo(this, uri)
            val analysisText = "Total Size: ${String.format("%.2f", analysisResult.totalSizeMb)} MB\n" +
                    "Resolution: ${analysisResult.resolution}\n" +
                    "Est. Rate per Second: ${String.format("%.2f", analysisResult.sizePerSecondMb)} MB/sec"
            binding.analysisText.text = analysisText
            binding.analysisText.visibility = View.VISIBLE
        }

        val mediaController = MediaController(this)
        mediaController.setAnchorView(binding.videoPreview)
        binding.videoPreview.setMediaController(mediaController)
        binding.videoPreview.setVideoURI(uri)
        binding.videoPreview.requestFocus()
        binding.videoPreview.setOnPreparedListener { mp ->
            mp.isLooping = true
            binding.videoPreview.start()
        }
    }

    private fun resetToCaptureState() {
        binding.videoPreview.stopPlayback()
        binding.videoPreview.visibility = View.GONE
        binding.analysisText.visibility = View.GONE
        binding.downloadButton.visibility = View.GONE
        binding.closePreviewButton.visibility = View.GONE

        binding.cameraPreview.visibility = View.VISIBLE
        binding.captureButton.apply {
            text = getString(R.string.start_capture)
            isEnabled = true
            visibility = View.VISIBLE
        }
        binding.galleryButton.visibility = View.VISIBLE
        capturedVideoUri = null
    }

    private fun startDownload(uri: Uri) {
        val downloadRequest = OneTimeWorkRequestBuilder<FileDownloadWorker>()
            .setInputData(workDataOf(FileDownloadWorker.KEY_FILE_URI to uri.toString()))
            .build()

        WorkManager.getInstance(this).enqueue(downloadRequest)
        Toast.makeText(this, "Download started... Check notifications for progress.", Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    companion object {
        private const val TAG = "CameraXVideo"
        private const val FILENAME_FORMAT = "yyyy-MM-dd-HH-mm-ss-SSS"
    }
}