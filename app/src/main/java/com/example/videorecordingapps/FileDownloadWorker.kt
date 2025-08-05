package com.example.videorecordingapps

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.ln
import kotlin.math.pow

class FileDownloadWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @RequiresApi(Build.VERSION_CODES.Q)
    override suspend fun doWork(): Result {
        val fileUriString = inputData.getString(KEY_FILE_URI)
            ?: return Result.failure()
        val fileName = "VID_${System.currentTimeMillis()}.mp4"
        val notificationId = id.hashCode()

        // Show a starting notification
        val foregroundInfo = createForegroundInfo(notificationId, fileName, 0, "Starting...")
        setForeground(foregroundInfo)

        return try {
            // creating a context with an attribution tag
            val originalContext: Context = context
            val attributionTag = "Download Feature Analysis"
            val attributedContext: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                originalContext.createAttributionContext(attributionTag)
            } else {
                originalContext
            }
            val resolver = attributedContext.contentResolver
            val uri = fileUriString.toUri()
            var finalSpeed = "0 KB/s"

            withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { inputStream ->
                    val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    }

                    val newVideoDetails = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.Video.Media.IS_PENDING, 1)
                        }
                    }

                    val newVideoUri = resolver.insert(collection, newVideoDetails)
                        ?: throw Exception("Failed to create new MediaStore entry.")

                    resolver.openOutputStream(newVideoUri)?.use { outputStream ->
                        finalSpeed = copyStreamAndMeasureSpeed(
                            inputStream,
                            outputStream
                        ) { progress, speed ->
                            val speedString = formatSpeed(speed)
                            // Update notification with progress and speed
                            val updatedForegroundInfo = createForegroundInfo(
                                notificationId,
                                fileName,
                                progress,
                                speedString
                            )
                            setForegroundAsync(updatedForegroundInfo)
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        newVideoDetails.clear()
                        newVideoDetails.put(MediaStore.Video.Media.IS_PENDING, 0)
                        resolver.update(newVideoUri, newVideoDetails, null, null)
                    }
                }
            }
            // ADD THIS DELAY FOR TESTING PURPOSES
            Log.d("FileDownloadWorker", "Simulating a long download...")
            delay(15000) // Keep the worker alive for 15 seconds
            Log.d("FileDownloadWorker", "Simulation finished.")
            // Show final notification
            showFinalNotification(notificationId, fileName, success = true, finalSpeed)
            Result.success()
        } catch (e: Exception) {
            e.printStackTrace()
            showFinalNotification(notificationId, fileName, success = false, "0 KB/s")
            Result.failure()
        }
    }

    private suspend fun copyStreamAndMeasureSpeed(
        input: InputStream,
        output: OutputStream,
        onProgress: suspend (Int, Long) -> Unit
    ): String { // Returns the final average speed
        var bytesCopied: Long = 0
        val totalBytes = input.available().toLong() // Total size of the file
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var bytes = input.read(buffer)
        var lastUpdate: Long = 0
        var lastBytesCopied: Long = 0
        val startTime = System.currentTimeMillis()

        while (bytes >= 0) {
            output.write(buffer, 0, bytes)
            bytesCopied += bytes
            bytes = input.read(buffer)

            val currentTime = System.currentTimeMillis()
            // Update progress every 500ms
            if (currentTime - lastUpdate > 500) {
                val progress =
                    if (totalBytes > 0) ((bytesCopied * 100) / totalBytes).toInt() else -1
                val elapsedTimeInSeconds = (currentTime - lastUpdate) / 1000.0
                val bytesSinceLastUpdate = bytesCopied - lastBytesCopied

                // Speed in bytes per second
                val speed =
                    if (elapsedTimeInSeconds > 0) (bytesSinceLastUpdate / elapsedTimeInSeconds).toLong() else 0

                onProgress(progress, speed)

                lastUpdate = currentTime
                lastBytesCopied = bytesCopied
            }
        }

        val totalTimeSeconds = (System.currentTimeMillis() - startTime) / 1000.0
        val averageSpeed =
            if (totalTimeSeconds > 0) (bytesCopied / totalTimeSeconds).toLong() else 0
        return formatSpeed(averageSpeed)
    }

    private fun formatSpeed(bytesPerSecond: Long): String {
        if (bytesPerSecond < 1024) return "$bytesPerSecond B/s"
        val unit = "KMGTPE"[((ln(bytesPerSecond.toDouble()) / ln(1024.0)).toInt() - 1)]
        val speed =
            bytesPerSecond / 1024.0.pow((ln(bytesPerSecond.toDouble()) / ln(1024.0)).toInt())
        return String.format("%.1f %sB/s", speed, unit)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createForegroundInfo(
        notificationId: Int,
        fileName: String,
        progress: Int,
        speedString: String
    ): ForegroundInfo {
        createNotificationChannel()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.download_notification_title))
            // Show file name and current speed
            .setContentText("$fileName - $speedString")
            .setSmallIcon(R.drawable.ic_launcher_foreground) // Replace with your own icon
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (progress >= 0) {
                    setProgress(100, progress, false)
                } else {
                    // Use indeterminate progress if total size is unknown
                    setProgress(100, 0, true)
                }
            }
            .build()

        return ForegroundInfo(
            notificationId, notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun showFinalNotification(
        notificationId: Int,
        fileName: String,
        success: Boolean,
        finalSpeed: String
    ) {
        val title =
            if (success) context.getString(R.string.download_complete) else context.getString(R.string.download_failed)
        val content = if (success) "$fileName - Avg. speed: $finalSpeed" else fileName
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_launcher_foreground) // Replace with your own icon
            .setAutoCancel(true)
            .build()
        notificationManager.notify(notificationId, notification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.download_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val KEY_FILE_URI = "key_file_uri"
        private const val CHANNEL_ID = "download_channel"
    }
}