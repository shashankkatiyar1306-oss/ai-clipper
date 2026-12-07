package com.shashankapps.aiclipper

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions

/** Finds where the speaker sits horizontally so the 9:16 crop keeps them in frame. */
object Reframer {

    data class VideoInfo(val width: Int, val height: Int, val durationMs: Long)

    fun info(context: Context, uri: Uri): VideoInfo {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            var w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1920
            var h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1080
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            return VideoInfo(w, h, dur)
        } finally {
            mmr.release()
        }
    }

    /** Returns the median face centre as a 0..1 fraction of the frame width (0.5 if no face found). */
    fun faceCenterX(context: Context, uri: Uri, startMs: Long, endMs: Long, info: VideoInfo): Float {
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.08f)
                .build()
        )
        val mmr = MediaMetadataRetriever()
        val centers = ArrayList<Float>()
        try {
            mmr.setDataSource(context, uri)
            val samples = 7
            for (k in 0 until samples) {
                val t = startMs + (endMs - startMs) * (k + 0.5) / samples
                val bmp = mmr.getScaledFrameAtTime(
                    (t * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640,
                ) ?: continue
                // Only trust frames whose orientation matches the displayed video.
                val sameShape = (bmp.width >= bmp.height) == (info.width >= info.height)
                if (sameShape) {
                    val faces = runCatching { Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0))) }
                        .getOrNull().orEmpty()
                    val biggest = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                    if (biggest != null) centers += biggest.boundingBox.exactCenterX() / bmp.width
                }
                bmp.recycle()
            }
        } catch (_: Exception) {
        } finally {
            mmr.release()
            detector.close()
        }
        if (centers.isEmpty()) return 0.5f
        centers.sort()
        return centers[centers.size / 2].coerceIn(0f, 1f)
    }
}
