package com.shashankapps.aiclipper

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp

/** Decodes a video's audio track to 16 kHz mono float PCM in native memory, ready for Whisper. */
object AudioDecoder {
    private const val TARGET_RATE = 16000

    class Result(val buffer: ByteBuffer, val samples: Int)

    suspend fun decode(context: Context, uri: Uri, onProgress: (Float) -> Unit): Result {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var trackIndex = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { trackIndex = i; break }
        }
        if (trackIndex < 0) {
            extractor.release()
            throw IllegalStateException("This video has no audio track.")
        }
        val format = extractor.getTrackFormat(trackIndex)
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

        val capacity = ((durationUs / 1_000_000.0 + 10) * TARGET_RATE).toInt().coerceAtLeast(TARGET_RATE * 60)
        val out = ByteBuffer.allocateDirect(capacity * 4).order(ByteOrder.nativeOrder())
        val fb = out.asFloatBuffer()

        var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var floatPcm = false

        // Streaming low-pass + linear resampler state
        var step = srcRate.toDouble() / TARGET_RATE
        var alpha = lowPassAlpha(srcRate)
        var lp = 0f
        var prev = 0f
        var srcIndex = 0L
        var outT = 0.0

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var lastReport = 0L

        try {
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        step = srcRate.toDouble() / TARGET_RATE
                        alpha = lowPassAlpha(srcRate)
                    }
                    outIdx >= 0 -> {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val ordered = buf.slice().order(ByteOrder.nativeOrder())
                        if (floatPcm) {
                            val src = ordered.asFloatBuffer()
                            val frames = src.remaining() / channels
                            for (fr in 0 until frames) {
                                var sum = 0f
                                for (c in 0 until channels) sum += src.get()
                                val s = sum / channels
                                lp += alpha * (s - lp)
                                // push sample into resampler
                                while (outT <= srcIndex && fb.hasRemaining()) {
                                    val frac = (outT - (srcIndex - 1)).toFloat()
                                    fb.put(prev + (lp - prev) * frac)
                                    outT += step
                                }
                                prev = lp; srcIndex++
                            }
                        } else {
                            val src = ordered.asShortBuffer()
                            val frames = src.remaining() / channels
                            for (fr in 0 until frames) {
                                var sum = 0f
                                for (c in 0 until channels) sum += src.get() / 32768f
                                val s = sum / channels
                                lp += alpha * (s - lp)
                                while (outT <= srcIndex && fb.hasRemaining()) {
                                    val frac = (outT - (srcIndex - 1)).toFloat()
                                    fb.put(prev + (lp - prev) * frac)
                                    outT += step
                                }
                                prev = lp; srcIndex++
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        if (durationUs > 0 && info.presentationTimeUs - lastReport > 2_000_000) {
                            lastReport = info.presentationTimeUs
                            onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                        if (!fb.hasRemaining()) outputDone = true
                    }
                }
            }
        } finally {
            codec.stop(); codec.release(); extractor.release()
        }
        onProgress(1f)
        return Result(out, fb.position())
    }

    private fun lowPassAlpha(srcRate: Int): Float {
        val cutoff = 7000.0
        return (1.0 - exp(-2.0 * PI * cutoff / srcRate)).toFloat()
    }
}
