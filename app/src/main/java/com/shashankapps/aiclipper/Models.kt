package com.shashankapps.aiclipper

data class Word(val startMs: Long, val endMs: Long, val text: String)

data class Sentence(val index: Int, val words: List<Word>) {
    val startMs: Long get() = words.first().startMs
    val endMs: Long get() = words.last().endMs
    val text: String get() = words.joinToString(" ") { it.text }.trim()
}

data class Clip(
    val id: Int,
    val firstSentence: Int,
    val lastSentence: Int,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val score: Float,
    val text: String,
) {
    val durationMs: Long get() = endMs - startMs
}

enum class LengthPreset(val label: String, val minS: Int, val maxS: Int) {
    SHORT("15–30 s", 15, 30),
    MEDIUM("30–60 s", 30, 60),
    LONG("60–90 s", 60, 90),
}

enum class PickerMode(val label: String) {
    BASIC("Basic"),
    OFFLINE("Offline AI"),
    GEMINI("Gemini"),
}

enum class CaptionStyle(val label: String) {
    BOLD("Bold pop"),
    CLEAN("Clean box"),
    OFF("None"),
}

enum class Lang(val label: String, val code: String) {
    AUTO("Auto", "auto"),
    EN("English", "en"),
    HI("Hindi", "hi"),
}

enum class ModelSpec(val label: String, val fileName: String, val url: String, val approxMb: Int) {
    WHISPER_BASE(
        "Fast", "ggml-base-q5_1.bin",
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin", 60,
    ),
    WHISPER_SMALL(
        "Balanced", "ggml-small-q5_1.bin",
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin", 190,
    ),
    WHISPER_TURBO(
        "Best", "ggml-large-v3-turbo-q5_0.bin",
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin", 575,
    ),
    QWEN(
        "Qwen 2.5 1.5B", "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
        "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/" +
            "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
        1600,
    );

    companion object {
        val whisperModels = listOf(WHISPER_BASE, WHISPER_SMALL, WHISPER_TURBO)
    }
}

fun formatMs(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
