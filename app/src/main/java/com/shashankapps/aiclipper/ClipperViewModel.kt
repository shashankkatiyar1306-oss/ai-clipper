package com.shashankapps.aiclipper

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class RenderState {
    data class Working(val progress: Float, val label: String) : RenderState()
    data class Done(val uri: Uri) : RenderState()
    data class Failed(val message: String) : RenderState()
}

/**
 * App-wide engine. Lives as long as the process (kept alive by ClipperService while working),
 * so analysis, rendering and downloads continue with the screen off or the app closed.
 */
class ClipperViewModel private constructor(private val app: Application) {
    companion object {
        @Volatile private var instance: ClipperViewModel? = null
        fun get(app: Application): ClipperViewModel =
            instance ?: synchronized(this) { instance ?: ClipperViewModel(app).also { instance = it } }
    }

    private val ctx: Context get() = app
    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** True while anything needs the background service. */
    val working: Boolean get() = busy || downloads.isNotEmpty()
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // Video
    var videoUri by mutableStateOf<Uri?>(null); private set
    var videoName by mutableStateOf(""); private set
    var videoInfo by mutableStateOf<Reframer.VideoInfo?>(null); private set

    // Settings (persisted)
    var whisperModel by mutableStateOf(enumPref("whisper", ModelSpec.WHISPER_SMALL)); private set
    var lang by mutableStateOf(enumPref("lang", Lang.AUTO)); private set
    var length by mutableStateOf(enumPref("length", LengthPreset.MEDIUM)); private set
    var clipCount by mutableStateOf(prefs.getInt("count", 5)); private set
    var picker by mutableStateOf(enumPref("picker", PickerMode.OFFLINE)); private set
    var captions by mutableStateOf(enumPref("captions", CaptionStyle.BOLD)); private set
    var geminiKey by mutableStateOf(prefs.getString("geminiKey", "") ?: ""); private set
    var geminiModel by mutableStateOf(prefs.getString("geminiModel", "gemini-flash-latest") ?: "gemini-flash-latest"); private set

    // Models
    val downloads = mutableStateMapOf<ModelSpec, Float>()
    var modelsVersion by mutableStateOf(0); private set
    private val downloadJobs = HashMap<ModelSpec, Job>()

    // Pipeline
    var busy by mutableStateOf(false); private set
    var stage by mutableStateOf(""); private set
    var stageProgress by mutableStateOf(0f); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    val clips = mutableStateListOf<Clip>()
    val selected = mutableStateListOf<Int>()
    val renders = mutableStateMapOf<Int, RenderState>()

    private var words: List<Word> = emptyList()
    private var sentences: List<Sentence> = emptyList()
    private var transcriptKey: String? = null
    private var job: Job? = null

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        prefs.getString(key, null)?.let { v -> enumValues<T>().firstOrNull { it.name == v } } ?: default

    private fun save(key: String, value: Any) {
        prefs.edit().apply {
            when (value) {
                is Enum<*> -> putString(key, value.name)
                is Int -> putInt(key, value)
                is String -> putString(key, value)
            }
        }.apply()
    }

    fun setWhisper(v: ModelSpec) { whisperModel = v; save("whisper", v) }
    fun setLanguage(v: Lang) { lang = v; save("lang", v) }
    fun setLengthPreset(v: LengthPreset) { length = v; save("length", v) }
    fun setCount(v: Int) { clipCount = v; save("count", v) }
    fun setPickerMode(v: PickerMode) { picker = v; save("picker", v) }
    fun setCaptionStyle(v: CaptionStyle) { captions = v; save("captions", v) }
    fun setKey(v: String) { geminiKey = v; save("geminiKey", v) }
    fun setGeminiModelName(v: String) { geminiModel = v; save("geminiModel", v) }
    fun dismissError() { error = null }

    fun isReady(spec: ModelSpec): Boolean {
        modelsVersion // read so Compose recomposes after downloads
        return Downloader.isReady(ctx, spec)
    }

    fun download(spec: ModelSpec) {
        if (downloadJobs[spec]?.isActive == true) return
        downloads[spec] = 0f
        ClipperService.start(ctx)
        downloadJobs[spec] = viewModelScope.launch {
            try {
                Downloader.download(ctx, spec) { p -> downloads[spec] = p }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Download failed: ${e.message}. Tap download again to resume."
            } finally {
                downloads.remove(spec)
                modelsVersion++
            }
        }
    }

    fun cancelDownload(spec: ModelSpec) { downloadJobs[spec]?.cancel() }

    fun deleteModel(spec: ModelSpec) { Downloader.delete(ctx, spec); modelsVersion++ }

    fun pickVideo(uri: Uri) {
        videoUri = uri
        videoName = queryName(uri)
        videoInfo = runCatching { Reframer.info(ctx, uri) }.getOrNull()
        clips.clear(); selected.clear(); renders.clear()
        words = emptyList(); sentences = emptyList(); transcriptKey = null
        error = null; notice = null
    }

    private fun queryName(uri: Uri): String =
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "Selected video"

    fun cancel() {
        WhisperBridge.nativeAbort(true)
        job?.cancel()
    }

    fun analyze() {
        val uri = videoUri ?: return
        if (busy) return
        if (!isReady(whisperModel)) { error = "Download the ${whisperModel.label} speech model first."; return }
        if (picker == PickerMode.OFFLINE && !isReady(ModelSpec.QWEN)) {
            error = "Download the offline AI model first, or switch the picker to Basic or Gemini."; return
        }
        if (picker == PickerMode.GEMINI && geminiKey.isBlank()) { error = "Paste your Gemini API key first."; return }

        busy = true; error = null; notice = null
        clips.clear(); selected.clear(); renders.clear()
        ClipperService.start(ctx)
        job = viewModelScope.launch {
            try {
                val key = "$uri|${whisperModel.name}|${lang.code}"
                if (key != transcriptKey || words.isEmpty()) {
                    setStage("Extracting audio", 0f)
                    val audio = withContext(Dispatchers.Default) {
                        AudioDecoder.decode(ctx, uri) { p -> stageProgress = p }
                    }
                    setStage("Transcribing speech (this is the slow part)", 0f)
                    val modelPath = Downloader.fileFor(ctx, whisperModel).absolutePath
                    WhisperBridge.nativeAbort(false)
                    words = withContext(Dispatchers.Default) {
                        WhisperBridge.transcribe(modelPath, audio.buffer, audio.samples, lang.code) { p ->
                            stageProgress = p / 100f
                        }
                    }
                    if (words.isEmpty()) throw IllegalStateException("No speech was found in this video.")
                    sentences = ClipPicker.buildSentences(words)
                    transcriptKey = key
                }

                setStage("Finding the best moments", 0f)
                val result: List<Clip> = when (picker) {
                    PickerMode.BASIC -> ClipPicker.selectTop(ClipPicker.candidates(sentences, length), clipCount)
                    PickerMode.OFFLINE -> {
                        val shortlist = ClipPicker.selectTop(ClipPicker.candidates(sentences, length), minOf(clipCount * 2 + 5, 100))
                        val ranked = OfflineRanker.rerank(
                            ctx, Downloader.fileFor(ctx, ModelSpec.QWEN).absolutePath, shortlist,
                        ) { done, total ->
                            stage = "Offline AI is rating clip ${minOf(done + 1, total)} of $total"
                            stageProgress = done.toFloat() / total
                        }
                        ClipPicker.selectTop(ranked, clipCount)
                    }
                    PickerMode.GEMINI -> try {
                        GeminiRanker.pick(geminiKey, geminiModel, sentences, length, clipCount)
                            .ifEmpty { throw IllegalStateException("Gemini returned no clips") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        notice = "Gemini didn't work (${e.message}). Used the basic picker instead."
                        ClipPicker.selectTop(ClipPicker.candidates(sentences, length), clipCount)
                    }
                }
                if (result.isEmpty()) throw IllegalStateException("Couldn't find any clips of that length. Try a shorter clip length.")
                clips.addAll(result)
                selected.addAll(result.map { it.id })
                ClipperService.notifyDone(ctx, "Found ${result.size} clips", "Open AI Clipper to review and render them.")
            } catch (e: CancellationException) {
                notice = "Stopped."
            } catch (e: Throwable) {
                error = e.message ?: e.toString()
                ClipperService.notifyDone(ctx, "AI Clipper stopped", error ?: "Something went wrong")
            } finally {
                busy = false; stage = ""
            }
        }
    }

    fun toggle(id: Int) { if (id in selected) selected.remove(id) else selected.add(id) }
    fun selectAll() { selected.clear(); selected.addAll(clips.map { it.id }) }
    fun selectNone() { selected.clear() }

    fun renderSelected() {
        val uri = videoUri ?: return
        val info = videoInfo ?: runCatching { Reframer.info(ctx, uri) }.getOrNull() ?: return
        if (busy) return
        val todo = clips.filter { it.id in selected && renders[it.id] !is RenderState.Done }
        if (todo.isEmpty()) return
        busy = true; error = null
        ClipperService.start(ctx)
        job = viewModelScope.launch {
            try {
                for ((n, clip) in todo.withIndex()) {
                    setStage("Rendering clip ${n + 1} of ${todo.size}", 0f)
                    renders[clip.id] = RenderState.Working(0f, "Finding the speaker")
                    try {
                        val faceX = withContext(Dispatchers.Default) {
                            Reframer.faceCenterX(ctx, uri, clip.startMs, clip.endMs, info)
                        }
                        val file = ClipRenderer.render(ctx, uri, clip, words, captions, info, faceX) { p ->
                            renders[clip.id] = RenderState.Working(p, "Rendering")
                            stageProgress = p
                        }
                        val name = "clip_${clip.id + 1}_" + clip.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "")
                            .trim().replace(' ', '_').take(40) + ".mp4"
                        val saved = withContext(Dispatchers.IO) { ClipRenderer.saveToGallery(ctx, file, name) }
                        renders[clip.id] = RenderState.Done(saved)
                    } catch (e: CancellationException) {
                        renders.remove(clip.id)
                        throw e
                    } catch (e: Throwable) {
                        renders[clip.id] = RenderState.Failed(e.message ?: "Render failed")
                    }
                }
                notice = "Saved to Movies › AI Clipper in your gallery."
                val ok = todo.count { renders[it.id] is RenderState.Done }
                ClipperService.notifyDone(ctx, "$ok clips ready", "Saved to Movies › AI Clipper.")
            } catch (e: CancellationException) {
                notice = "Stopped."
            } finally {
                busy = false; stage = ""
            }
        }
    }

    private fun setStage(s: String, p: Float) { stage = s; stageProgress = p }
}
