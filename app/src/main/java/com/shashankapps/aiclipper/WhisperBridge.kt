package com.shashankapps.aiclipper

import java.nio.ByteBuffer

fun interface ProgressListener {
    fun onProgress(percent: Int)
}

object WhisperBridge {
    init {
        System.loadLibrary("whisper_jni")
    }

    external fun nativeInit(modelPath: String): Long
    external fun nativeFree(ctx: Long)
    external fun nativeAbort(abort: Boolean)
    external fun nativeTranscribe(
        ctx: Long,
        audio: ByteBuffer,
        nSamples: Int,
        lang: String,
        threads: Int,
        listener: ProgressListener?,
    ): ByteArray?

    private val noise = Regex("""^\s*[\[(].*[\])]\s*$""")

    /** Runs Whisper on 16 kHz mono float PCM and returns word-level timings. */
    fun transcribe(
        modelPath: String,
        audio: ByteBuffer,
        nSamples: Int,
        lang: String,
        onProgress: (Int) -> Unit,
    ): List<Word> {
        val ctx = nativeInit(modelPath)
        if (ctx == 0L) throw IllegalStateException("Could not load the speech model. Try downloading it again.")
        try {
            val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
            val bytes = nativeTranscribe(ctx, audio, nSamples, lang, threads) { onProgress(it) }
                ?: throw IllegalStateException("Transcription stopped.")
            val words = ArrayList<Word>()
            String(bytes, Charsets.UTF_8).lineSequence().forEach { line ->
                val parts = line.split('\t', limit = 3)
                if (parts.size < 3) return@forEach
                val text = parts[2].trim()
                if (text.isEmpty() || noise.matches(text)) return@forEach
                val t0 = parts[0].toLongOrNull() ?: return@forEach
                val t1 = parts[1].toLongOrNull() ?: return@forEach
                words += Word(t0, maxOf(t1, t0 + 50), text)
            }
            return words
        } finally {
            nativeFree(ctx)
        }
    }
}
