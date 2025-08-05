package com.example.videorecordingapps

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

object MediaUtils {

    data class VideoAnalysisResult(
        val resolution: String, val sizePerSecondMb: Double,
        val totalSizeMb: Double
    )

    fun analyzeVideo(context: Context, uri: Uri): VideoAnalysisResult {
        val retriever = MediaMetadataRetriever()
        var resolution = "Unknown"
        var bitrate = 0
        var totalSizeMb = 0.0

        try {
            retriever.setDataSource(context, uri)
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val bitrateStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)

            if (height != null && width != null) {
                resolution = "${width}x${height}"
            }
            if (bitrateStr != null) {
                bitrate = bitrateStr.toInt()
            }
            // Get total file size in bytes using ContentResolver
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val fileSizeInBytes = pfd.statSize
                // Convert bytes to megabytes
                totalSizeMb = fileSizeInBytes / (1024.0 * 1024.0)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            retriever.release()
        }

        // Calculate size: Bitrate (in bits/sec) / 8 (to get bytes) / 1024 / 1024 (to get MB)
        val sizePerSecondMb = if (bitrate > 0) {
            bitrate.toDouble() / 8 / 1024 / 1024
        } else {
            // Show 0 if error.
            0.0
        }

        return VideoAnalysisResult(resolution, sizePerSecondMb, totalSizeMb)
    }
}