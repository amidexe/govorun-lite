package com.govorun.lite.ui

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.govorun.lite.shared.SharedRecognitionBenchmark
import com.govorun.lite.transcriber.OfflineTranscriber
import com.govorun.lite.ui.benchmark.BenchmarkImageExport
import com.govorun.lite.ui.benchmark.BenchmarkScreen
import com.govorun.lite.ui.benchmark.BenchmarkUiState
import com.govorun.lite.ui.design.GovorunTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToLong
import com.govorun.lite.BuildConfig
import com.govorun.lite.transcriber.RecognitionSessionCoordinator
import com.govorun.lite.diagnostics.LifecycleDiagnosticReason
import com.govorun.lite.stylization.LocalDiagnosticJournal
import com.govorun.lite.ui.benchmark.RecognitionDiagnosticReport

class BenchmarkActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var state by mutableStateOf(BenchmarkUiState())
    private var shareText = ""
    private var summaryText = ""
    private var checkJob: Job? = null
    private var reportState = "idle"
    private var reportStage = "fixtures"
    private lateinit var systemReport: String

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        systemReport = systemReport()
        refreshReport()
        setContent {
            GovorunTheme {
                BenchmarkScreen(
                    state = state,
                    onBack = ::finish,
                    onRun = ::runBenchmark,
                    onShare = ::shareResultImage,
                    onSave = ::saveResultImage,
                    onCopy = ::copyReport,
                    onCancel = { checkJob?.cancel() },
                )
            }
        }
    }

    private fun runBenchmark() {
        if (state.running) return
        val coordinator = RecognitionSessionCoordinator.process
        val lease = coordinator.acquireDiagnostic()
        if (lease == null) {
            state = state.copy(error = "Сначала завершите диктовку")
            return
        }
        shareText = ""; summaryText = ""; reportState = "running"; reportStage = "fixtures"
        state = BenchmarkUiState(running = true)
        refreshReport()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        checkJob = scope.launch {
            try {
                val result = withContext(Dispatchers.Default) { executeBenchmark() }
                reportState = "done"; showResult(result)
                LocalDiagnosticJournal.record(this@BenchmarkActivity, LifecycleDiagnosticReason.CHECK_COMPLETED)
            } catch (_: CancellationException) {
                reportState = "cancelled"; state = state.copy(running = false, error = "Проверка отменена")
            } catch (error: Throwable) {
                if (error !is Exception && error !is LinkageError) throw error
                reportState = "failed"
                val reason = when (reportStage) {
                    "fixtures" -> LifecycleDiagnosticReason.CHECK_SAMPLES_FAILED
                    "model" -> LifecycleDiagnosticReason.CHECK_MODEL_FAILED
                    else -> LifecycleDiagnosticReason.CHECK_RECOGNITION_FAILED
                }
                LocalDiagnosticJournal.record(this@BenchmarkActivity, reason)
                state = state.copy(running = false, error = "Проверка не завершена. Подробности — в отчёте.")
            } finally {
                coordinator.release(lease)
                refreshReport()
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }.also { job -> job.invokeOnCompletion { coordinator.release(lease) } }
    }

    private suspend fun progress(stage: String) {
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.Main) { reportStage = stage; state = state.copy(stage = stage); refreshReport() }
    }

    private suspend fun executeBenchmark(): RawResult {
        progress("fixtures")
        val spec = SharedRecognitionBenchmark.protocol
        val short = loadPcm(spec.short)
        val long = loadPcm(spec.long)
        progress("model")
        val starting = SystemClock.elapsedRealtimeNanos()
        return OfflineTranscriber.createDiagnostic(this).use { recognizer ->
            val loadMs = elapsedMs(starting)
            suspend fun measure(parts: List<FloatArray>): Double {
                val started = SystemClock.elapsedRealtimeNanos()
                var recognizedSpeech = false
                for (part in parts) {
                    currentCoroutineContext().ensureActive()
                    if (recognizer.decode(part, withWords = false).text.isNotBlank()) recognizedSpeech = true
                }
                currentCoroutineContext().ensureActive()
                check(recognizedSpeech)
                return elapsedMs(started)
            }

            progress("cold")
            val coldMs = loadMs + measure(short)
            progress("warm")
            measure(long)
            val shortRuns = DoubleArray(spec.passes) { measure(short) }
            progress("long")
            val longRuns = DoubleArray(spec.passes) { measure(long) }
            RawResult(spec.method, coldMs, loadMs, SharedRecognitionBenchmark.summarize(shortRuns, longRuns))
        }
    }

    private fun elapsedMs(started: Long): Double =
        (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0

    private fun systemReport(): String {
        val memory = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val cpu = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.SUPPORTED_ABIS.firstOrNull() ?: "не определён"
        return "Говорун ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_ID}\n" +
            "${deviceName()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "CPU: $cpu · доступно потоков: ${Runtime.getRuntime().availableProcessors()}\n" +
            "Память: ${memory.totalMem / 1_048_576} MiB\nДрайвер CPU: система Android; GPU в этом тесте не проверяется"
    }

    private fun refreshReport() {
        state = state.copy(report = RecognitionDiagnosticReport.render(systemReport, reportState, reportStage, shareText, summaryText))
    }

    private fun copyReport() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Диагностика Говоруна", state.report))
        Toast.makeText(this, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
    }

    private fun showResult(result: RawResult) {
        val provider = "CPU · Процессор"
        val speed = result.score.factor
        val speedText = if (speed >= 10.0) "×${speed.roundToLong()}" else "×%.1f".format(Locale.ROOT, speed)
        val rating = when {
            speed >= 20f -> "Превосходный результат"
            speed >= 13f -> "Отличный результат"
            speed >= 8f -> "Хороший результат"
            else -> null
        }
        val device = deviceName()
        val system = "Android ${Build.VERSION.RELEASE}"
        val version = AppBuildIdentity.settingsValue(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        state = BenchmarkUiState(
            speed = speedText,
            rating = rating,
            provider = provider,
            coldTime = formatDuration(result.coldMs.roundToLong()),
            warmTime = formatDuration(result.score.shortMs.roundToLong()),
            longTime = formatDuration(result.score.longMs.roundToLong()),
            device = device,
            system = system,
            appVersion = version,
        )
        summaryText = RecognitionDiagnosticReport.summary(
            version, device, "CPU", speedText.replace('×', 'x'), result.method,
        )
        shareText = buildString {
            appendLine("Говорун $version")
            appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, $provider")
            appendLine("Методика: ${result.method}")
            appendLine("Скорость: x%.1f".format(Locale.ROOT, speed))
            appendLine("11 сек: ${preciseMs(result.coldMs)} / ${preciseMs(result.score.shortMs)} мс, 71 сек: ${preciseMs(result.score.longMs)} мс")
            appendLine("Загрузка модели: ${preciseMs(result.loadMs)} мс (входит в первый запуск)")
            append("Фактический ускоритель: $provider")
        }
    }

    private fun preciseMs(value: Double): String = "%.3f".format(Locale.ROOT, value)

    private fun loadPcm(fixture: SharedRecognitionBenchmark.Fixture): List<FloatArray> =
        assets.open(fixture.name).use { fixture.prepare(it.readBytes()) }

    private suspend fun shareResultImage(bitmap: Bitmap) {
        val intent = withContext(Dispatchers.IO) {
            BenchmarkImageExport(this@BenchmarkActivity).shareIntent(bitmap, shareText)
        }
        startActivity(Intent.createChooser(intent, null))
    }

    private suspend fun saveResultImage(bitmap: Bitmap) {
        withContext(Dispatchers.IO) {
            BenchmarkImageExport(this@BenchmarkActivity).saveToGallery(bitmap)
        }
        Toast.makeText(this, "Изображение сохранено в галерею", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun deviceName(): String {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }
        return if (Build.MODEL.startsWith(manufacturer, ignoreCase = true)) {
            Build.MODEL
        } else {
            "$manufacturer ${Build.MODEL}"
        }
    }
}

internal fun formatDuration(milliseconds: Long): String {
    if (milliseconds < 1_000) return "$milliseconds мс"
    val seconds = milliseconds / 1_000.0
    val formatted = String.format(Locale.forLanguageTag("ru"), "%.2f", seconds)
        .trimEnd('0')
        .trimEnd(',', '.')
    return "$formatted с"
}

private data class RawResult(
    val method: String,
    val coldMs: Double,
    val loadMs: Double,
    val score: SharedRecognitionBenchmark.Result,
)
