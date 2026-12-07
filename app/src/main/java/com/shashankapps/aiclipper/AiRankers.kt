package com.shashankapps.aiclipper

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Offline re-ranking with a small on-device LLM (Qwen 2.5 1.5B via MediaPipe). */
object OfflineRanker {

    suspend fun rerank(
        context: Context,
        modelPath: String,
        candidates: List<Clip>,
        onProgress: (Int, Int) -> Unit,
    ): List<Clip> = withContext(Dispatchers.Default) {
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(2048)
            .build()
        val llm = LlmInference.createFromOptions(context, options)
        try {
            candidates.mapIndexed { idx, c ->
                currentCoroutineContext().ensureActive()
                onProgress(idx, candidates.size)
                val reply = try {
                    llm.generateResponse(prompt(c))
                } catch (e: Exception) {
                    ""
                }
                val llmScore = Regex("""SCORE\s*[:=]\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
                    .find(reply)?.groupValues?.get(1)?.toFloatOrNull()?.coerceIn(0f, 10f)
                val title = Regex("""TITLE\s*[:=]\s*(.+)""", RegexOption.IGNORE_CASE)
                    .find(reply)?.groupValues?.get(1)?.trim()?.trim('"', '*')?.take(70)
                if (llmScore == null) c
                else c.copy(
                    score = 0.65f * llmScore + 0.35f * c.score,
                    title = if (!title.isNullOrBlank()) title else c.title,
                )
            }.also { onProgress(candidates.size, candidates.size) }
        } finally {
            llm.close()
        }
    }

    private fun prompt(c: Clip): String {
        val text = c.text.take(1400)
        val secs = c.durationMs / 1000
        return "<|im_start|>system\nYou are an expert editor of Instagram Reels and YouTube Shorts.<|im_end|>\n" +
            "<|im_start|>user\nTranscript excerpt (about $secs seconds):\n\"\"\"$text\"\"\"\n\n" +
            "Rate how well this works as a standalone short video: a strong opening hook, one clear idea, " +
            "makes sense without extra context, and a satisfying ending.\n" +
            "Answer in exactly two lines and nothing else:\nSCORE: <number from 1 to 10>\n" +
            "TITLE: <catchy title, max 8 words, in the language of the excerpt>\n<|im_end|>\n" +
            "<|im_start|>assistant\n"
    }
}

/** Online picking with Gemini: reads the whole transcript once and returns clip ranges. */
object GeminiRanker {

    suspend fun pick(
        apiKey: String,
        model: String,
        sentences: List<Sentence>,
        preset: LengthPreset,
        count: Int,
    ): List<Clip> = withContext(Dispatchers.IO) {
        val transcript = buildString {
            for (s in sentences) append("S").append(s.index).append(" [").append(formatMs(s.startMs)).append("] ")
                .append(s.text).append('\n')
        }
        val prompt = """
            You are an expert short-form video editor. Below is a transcript split into numbered sentences (S0, S1, ...) with start times.
            Pick the $count best moments to cut into standalone vertical short videos (Reels / Shorts), each between ${preset.minS} and ${preset.maxS} seconds long.
            A great clip opens with a strong hook in its first sentence, covers one clear idea, makes sense without the rest of the video, and ends on a complete thought. Clips must not overlap.
            Return ONLY a JSON array, best first, where each item is:
            {"start": <first sentence number>, "end": <last sentence number>, "title": "<catchy title, max 8 words, same language as the transcript>", "score": <1-10>}

            TRANSCRIPT:
            $transcript
        """.trimIndent()

        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject()
                .put("responseMimeType", "application/json")
                .put("temperature", 0.4))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 300_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey.trim())
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                val msg = runCatching { JSONObject(err).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("Gemini error $code: ${msg ?: err.take(200)}")
            }
            val resp = JSONObject(conn.inputStream.bufferedReader().readText())
            val text = resp.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
                .let { parts -> (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") } }
            val json = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val arr = JSONArray(json)
            val clips = ArrayList<Clip>()
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val range = ClipPicker.fitRange(sentences, o.optInt("start"), o.optInt("end"), preset) ?: continue
                clips += ClipPicker.makeClip(
                    k, sentences, range.first, range.second,
                    o.optString("title").takeIf { it.isNotBlank() },
                    o.optDouble("score", 7.0).toFloat().coerceIn(0f, 10f),
                )
            }
            ClipPicker.selectTop(clips, count)
        } finally {
            conn.disconnect()
        }
    }
}
