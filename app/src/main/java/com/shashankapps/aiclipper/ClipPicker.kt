package com.shashankapps.aiclipper

import kotlin.math.max
import kotlin.math.min

/**
 * Turns a word-level transcript into ranked clip candidates.
 * The heuristic layer always works offline; the AI layers (offline LLM or Gemini) re-rank and title.
 */
object ClipPicker {

    private val hookWordsEn = listOf(
        "why", "how", "what if", "secret", "mistake", "never", "always", "nobody", "most people",
        "the truth", "biggest", "worst", "best", "stop", "you need", "you should", "here's", "imagine",
        "the reason", "problem", "simple", "easy", "lesson", "learned", "number one", "first", "real",
    )
    private val hookWordsHi = listOf("क्यों", "कैसे", "सबसे", "गलती", "राज", "कभी", "सच", "ज़रूरी", "जरूरी", "समस्या")
    private val weakOpeners = setOf("and", "but", "so", "because", "also", "or", "then", "which", "that", "और", "लेकिन", "तो")
    private val fillers = setOf("um", "uh", "umm", "uhh", "hmm", "like", "basically", "actually", "you know")

    fun buildSentences(words: List<Word>): List<Sentence> {
        val out = ArrayList<Sentence>()
        var cur = ArrayList<Word>()
        for ((i, w) in words.withIndex()) {
            cur += w
            val next = words.getOrNull(i + 1)
            val last = w.text.trimEnd().lastOrNull()
            val endsSentence = last != null && last in ".?!।"
            val gap = if (next != null) next.startMs - w.endMs else 0L
            if (next == null || endsSentence || gap > 900 || cur.size >= 45) {
                out += Sentence(out.size, cur)
                cur = ArrayList()
            }
        }
        return out
    }

    fun candidates(sentences: List<Sentence>, preset: LengthPreset): List<Clip> {
        val minMs = preset.minS * 1000L
        val maxMs = preset.maxS * 1000L
        val result = ArrayList<Clip>()
        var id = 0
        for (i in sentences.indices) {
            var j = i
            while (j < sentences.size) {
                val dur = sentences[j].endMs - sentences[i].startMs
                if (dur > maxMs) break
                if (dur >= minMs) result += makeClip(id++, sentences, i, j, null, null)
                j++
            }
        }
        if (result.isEmpty() && sentences.isNotEmpty()) {
            // No usable sentence boundaries: fall back to fixed windows.
            var i = 0
            while (i < sentences.size) {
                var j = i
                while (j + 1 < sentences.size && sentences[j + 1].endMs - sentences[i].startMs <= maxMs) j++
                result += makeClip(id++, sentences, i, j, null, null)
                i = j + 1
            }
        }
        return result
    }

    fun makeClip(id: Int, s: List<Sentence>, i: Int, j: Int, title: String?, score: Float?): Clip {
        val text = (i..j).joinToString(" ") { s[it].text }
        val start = max(0L, s[i].startMs - 150)
        val end = s[j].endMs + 400
        return Clip(
            id = id,
            firstSentence = i,
            lastSentence = j,
            startMs = start,
            endMs = end,
            title = title ?: defaultTitle(s[i].text),
            score = score ?: heuristicScore(s, i, j),
            text = text,
        )
    }

    private fun defaultTitle(first: String): String {
        val t = first.trim().trimEnd('.', ',', '!', '।')
        return if (t.length <= 60) t else t.take(57).trimEnd() + "…"
    }

    fun heuristicScore(s: List<Sentence>, i: Int, j: Int): Float {
        var score = 5f
        val first = s[i].text.lowercase()
        val firstWords = first.split(Regex("\\s+")).filter { it.isNotBlank() }
        val all = (i..j).flatMap { s[it].words }
        val durS = max(1f, (s[j].endMs - s[i].startMs) / 1000f)

        // Opening hook
        if (first.contains('?')) score += 1.5f
        val opening = firstWords.take(14).joinToString(" ")
        val hooks = hookWordsEn.count { opening.contains(it) } + hookWordsHi.count { opening.contains(it) }
        score += min(1.5f, hooks * 0.75f)
        if (firstWords.firstOrNull()?.trim(',', '.')?.let { it in weakOpeners } == true) score -= 1.2f
        if (firstWords.firstOrNull() == "you" || firstWords.firstOrNull() == "your") score += 0.5f

        // Clean ending
        val lastChar = s[j].text.trimEnd().lastOrNull()
        score += if (lastChar != null && lastChar in ".?!।") 0.8f else -1f

        // Speaking pace (dead air kills retention)
        val wps = all.size / durS
        score += when {
            wps < 1.3f -> -1.5f
            wps < 1.9f -> -0.4f
            wps <= 3.6f -> 0.8f
            else -> 0.3f
        }
        var silence = 0L
        for (k in 1 until all.size) {
            val g = all[k].startMs - all[k - 1].endMs
            if (g > 1500) silence += g
        }
        if (silence > durS * 1000 * 0.15) score -= 1f

        // Concrete details and story structure
        val text = all.joinToString(" ") { it.text.lowercase() }
        if (Regex("\\d").containsMatchIn(text)) score += 0.5f
        if (listOf("because", "which means", "the result", "so that", "for example", "story").any { text.contains(it) }) score += 0.4f

        // Filler penalty
        val fillerCount = all.count { it.text.lowercase().trim(',', '.') in fillers }
        score -= min(1.5f, fillerCount.toFloat() / max(1, all.size) * 15f)

        return score.coerceIn(0f, 10f)
    }

    /** Picks the best non-overlapping clips. */
    fun selectTop(clips: List<Clip>, count: Int): List<Clip> {
        val picked = ArrayList<Clip>()
        for (c in clips.sortedByDescending { it.score }) {
            val clash = picked.any { p ->
                val inter = min(p.endMs, c.endMs) - max(p.startMs, c.startMs)
                inter > 0 && inter > 0.2 * min(p.durationMs, c.durationMs)
            }
            if (!clash) picked += c
            if (picked.size >= count) break
        }
        return picked.sortedBy { it.startMs }.mapIndexed { idx, c -> c.copy(id = idx) }
    }

    /** Snaps an AI-suggested sentence range to the length preset. */
    fun fitRange(s: List<Sentence>, i0: Int, j0: Int, preset: LengthPreset): Pair<Int, Int>? {
        if (s.isEmpty()) return null
        var i = i0.coerceIn(0, s.lastIndex)
        var j = j0.coerceIn(i, s.lastIndex)
        val minMs = preset.minS * 1000L
        val maxMs = (preset.maxS * 1.15 * 1000).toLong()
        while (s[j].endMs - s[i].startMs < minMs && j < s.lastIndex) j++
        while (s[j].endMs - s[i].startMs < minMs && i > 0) i--
        while (s[j].endMs - s[i].startMs > maxMs && j > i) j--
        return i to j
    }
}
