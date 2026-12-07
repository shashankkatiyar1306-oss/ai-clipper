package com.shashankapps.aiclipper

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.Manifest
import android.app.Application
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

private val Bg = Color(0xFF0E0F13)
private val CardBg = Color(0xFF181A21)
private val Accent = Color(0xFFFF6B35)
private val Muted = Color(0xFF9AA0AE)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    onPrimary = Color.Black,
                    background = Bg,
                    surface = CardBg,
                    secondaryContainer = Color(0xFF3A2418),
                    onSecondaryContainer = Color.White,
                )
            ) {
                App()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun App() {
    val context = LocalContext.current
    val vm = remember { ClipperViewModel.get(context.applicationContext as Application) }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val pm = context.getSystemService(PowerManager::class.java)
    val unrestricted = pm.isIgnoringBatteryOptimizations(context.packageName)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.pickVideo(uri)
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("AI Clipper", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("Long video in, ready-to-post vertical clips out. Runs on your phone.", color = Muted, fontSize = 14.sp)
            if (!unrestricted) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2215))) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "For long videos, let AI Clipper run without battery limits so Samsung doesn't pause it in the background.",
                            color = Color(0xFFFFD9A8), fontSize = 13.sp,
                        )
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                        .setData(Uri.parse("package:" + context.packageName))
                                )
                            }
                        }) { Text("Allow background running") }
                    }
                }
            }

            // 1. Video
            Section("1. Video") {
                Button(
                    onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    enabled = !vm.busy,
                ) { Text(if (vm.videoUri == null) "Choose video" else "Change video") }
                if (vm.videoUri != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(vm.videoName, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    vm.videoInfo?.let {
                        Text("${formatMs(it.durationMs)} · ${it.width}×${it.height}", color = Muted, fontSize = 13.sp)
                    }
                }
            }

            // 2. Settings
            Section("2. Settings") {
                Label("Speech model")
                ChipRow(ModelSpec.whisperModels, vm.whisperModel, { "${it.label} · ${it.approxMb} MB" }, !vm.busy) { vm.setWhisper(it) }
                ModelStatus(vm, vm.whisperModel)

                Label("Language")
                ChipRow(Lang.entries, vm.lang, { it.label }, !vm.busy) { vm.setLanguage(it) }

                Label("Clip length")
                ChipRow(LengthPreset.entries, vm.length, { it.label }, !vm.busy) { vm.setLengthPreset(it) }

                Label("Number of clips: ${vm.clipCount} (up to 50)")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 20, 30, 50).forEach { n ->
                        FilterChip(
                            selected = vm.clipCount == n,
                            onClick = { vm.setCount(n) },
                            label = { Text("$n") },
                            enabled = !vm.busy,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Accent, selectedLabelColor = Color.Black,
                            ),
                        )
                    }
                }
                Slider(
                    value = vm.clipCount.toFloat(),
                    onValueChange = { vm.setCount(it.toInt()) },
                    valueRange = 3f..50f,
                    steps = 46,
                    enabled = !vm.busy,
                )

                Label("Who picks the clips")
                ChipRow(PickerMode.entries, vm.picker, { it.label }, !vm.busy) { vm.setPickerMode(it) }
                when (vm.picker) {
                    PickerMode.BASIC -> Hint("Fast rules (hooks, pace, clean endings). No AI model needed.")
                    PickerMode.OFFLINE -> {
                        Hint("Qwen 2.5 runs on your phone and rates each candidate. Fully offline.")
                        ModelStatus(vm, ModelSpec.QWEN)
                    }
                    PickerMode.GEMINI -> {
                        Hint("Best picks. Only the transcript text is sent to Google, never the video.")
                        OutlinedTextField(
                            value = vm.geminiKey,
                            onValueChange = { vm.setKey(it) },
                            label = { Text("Gemini API key") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = vm.geminiModel,
                            onValueChange = { vm.setGeminiModelName(it) },
                            label = { Text("Model") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
                        }) { Text("Get a free key") }
                    }
                }

                Label("Captions")
                ChipRow(CaptionStyle.entries, vm.captions, { it.label }, !vm.busy) { vm.setCaptionStyle(it) }
            }

            Button(
                onClick = { vm.analyze() },
                enabled = !vm.busy && vm.videoUri != null,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("Find best clips", fontSize = 17.sp, fontWeight = FontWeight.Bold) }

            if (vm.busy) {
                Section("Working…") {
                    Text(vm.stage, color = Color.White)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { vm.stageProgress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text("${(vm.stageProgress * 100).toInt()}% · you can lock the phone or switch apps, progress shows in notifications", color = Muted, fontSize = 13.sp)
                    TextButton(onClick = { vm.cancel() }) { Text("Stop") }
                }
            }

            vm.error?.let { msg ->
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF3B1517))) {
                    Column(Modifier.padding(14.dp)) {
                        Text(msg, color = Color(0xFFFFB4AB))
                        TextButton(onClick = { vm.dismissError() }) { Text("OK") }
                    }
                }
            }
            vm.notice?.let { Text(it, color = Muted, fontSize = 13.sp) }

            if (vm.clips.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Your clips (${vm.clips.size})", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.selectAll() }, enabled = !vm.busy) { Text("All") }
                    TextButton(onClick = { vm.selectNone() }, enabled = !vm.busy) { Text("None") }
                }
                vm.clips.forEach { clip -> ClipCard(vm, clip) }
                Button(
                    onClick = { vm.renderSelected() },
                    enabled = !vm.busy && vm.selected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Render ${vm.selected.size} selected clip(s)", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CardBg),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipRow(items: List<T>, selected: T, label: (T) -> String, enabled: Boolean, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            FilterChip(
                selected = item == selected,
                onClick = { onSelect(item) },
                label = { Text(label(item)) },
                enabled = enabled,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Accent,
                    selectedLabelColor = Color.Black,
                ),
            )
        }
    }
}

@Composable
private fun ModelStatus(vm: ClipperViewModel, spec: ModelSpec) {
    val progress = vm.downloads[spec]
    when {
        progress != null -> Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Downloading ${spec.label}… ${(progress * 100).toInt()}%", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { vm.cancelDownload(spec) }) { Text("Pause") }
            }
        }
        vm.isReady(spec) -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✓ ${spec.label} model ready", color = Color(0xFF7BE495), fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { vm.deleteModel(spec) }, enabled = !vm.busy) { Text("Delete", color = Muted) }
        }
        else -> OutlinedButton(onClick = { vm.download(spec) }, modifier = Modifier.padding(top = 6.dp)) {
            Text("Download ${spec.label} (${spec.approxMb} MB, one time)")
        }
    }
}

@Composable
private fun ClipCard(vm: ClipperViewModel, clip: Clip) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(containerColor = CardBg),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = clip.id in vm.selected, onCheckedChange = { vm.toggle(clip.id) }, enabled = !vm.busy)
                Column(Modifier.weight(1f)) {
                    Text(clip.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${formatMs(clip.startMs)}–${formatMs(clip.endMs)} · ${clip.durationMs / 1000}s · score ${"%.1f".format(clip.score)}",
                        color = Accent, fontSize = 12.sp,
                    )
                }
            }
            Text(clip.text, color = Muted, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            when (val r = vm.renders[clip.id]) {
                is RenderState.Working -> {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { r.progress }, modifier = Modifier.fillMaxWidth())
                    Text(r.label, color = Muted, fontSize = 12.sp)
                }
                is RenderState.Done -> Row {
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW).setDataAndType(r.uri, "video/mp4")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    }) { Text("▶ Play") }
                    TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
                            .putExtra(Intent.EXTRA_STREAM, r.uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(send, "Share clip"))
                    }) { Text("Share") }
                }
                is RenderState.Failed -> Text("Failed: ${r.message}", color = Color(0xFFFFB4AB), fontSize = 12.sp)
                null -> {}
            }
        }
    }
}
