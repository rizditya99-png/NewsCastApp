package com.newscast.ai

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Html
import android.util.Base64
import android.util.Log
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                getSharedPreferences("newscast_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("last_crash_log", "${throwable.javaClass.simpleName}: ${throwable.message}")
                    .apply()
            } catch (_: Throwable) {
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainCombinedApp()
                }
            }
        }
    }
}

@Composable
fun MainCombinedApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("newscast_prefs", Context.MODE_PRIVATE) }
    var lastCrash by remember { mutableStateOf(prefs.getString("last_crash_log", "") ?: "") }

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("1. NewsCast AI", "2. Overlay 4 Layer")

    Column(modifier = Modifier.fillMaxSize()) {
        if (lastCrash.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth().padding(8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Info Error Sebelumnya: $lastCrash",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        lastCrash = ""
                        prefs.edit().remove("last_crash_log").apply()
                    }) {
                        Text("Tutup")
                    }
                }
            }
        }

        TabRow(selectedTabIndex = selectedTab) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = { Text(title, fontWeight = FontWeight.Bold) }
                )
            }
        }
        when (selectedTab) {
            0 -> NewsCastScreen()
            1 -> OverlayMixerScreen()
        }
    }
}

// =========================================================================
// FUNGSI PERANGKUM BERITA AI (GAYA BUILD 7: URL + GOOGLE SEARCH + ABSTRAKTIF)
// =========================================================================
data class NewsSummaryResult(
    val headline: String,
    val script: String,
    val engineInfo: String
)

suspend fun fetchAndSummarizeNewsFree(url: String, apiKey: String): NewsSummaryResult = withContext(Dispatchers.IO) {
    val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // 1. Ambil HTML halaman untuk backup teks jika diperlukan
    var rawHtml = ""
    try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .build()
        client.newCall(request).execute().use { resp ->
            if (resp.isSuccessful) {
                rawHtml = resp.body?.string() ?: ""
            }
            Unit
        }
    } catch (e: Exception) {
        Log.e("NewsCastAI", "Fetch HTML error: ${e.message}")
    }

    val titleRegex = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    val rawTitle = titleRegex.find(rawHtml)?.groupValues?.get(1) ?: ""
    val cleanFullTitle = Html.fromHtml(rawTitle, Html.FROM_HTML_MODE_LEGACY).toString()
        .substringBefore(" - ")
        .substringBefore(" | ")
        .trim()
    val shortHeadline = cleanFullTitle.split(Regex("\\s+")).take(4).joinToString(" ").ifBlank { "BERITA TERKINI" }

    val articleBlockRegex = Regex("<article[^>]*>(.*?)</article>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    val targetHtml = articleBlockRegex.find(rawHtml)?.groupValues?.get(1) ?: rawHtml

    val cleanedHtml = targetHtml
        .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        .replace(Regex("<header[^>]*>.*?</header>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        .replace(Regex("<nav[^>]*>.*?</nav>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        .replace(Regex("<footer[^>]*>.*?</footer>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        .replace(Regex("<aside[^>]*>.*?</aside>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")

    val pRegex = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    val paragraphs = pRegex.findAll(cleanedHtml).map { match ->
        Html.fromHtml(match.groupValues[1], Html.FROM_HTML_MODE_LEGACY).toString()
            .replace("\uFFFC", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }.filter { p ->
        val spaceCount = p.count { it == ' ' }
        val isByline = p.contains("Dipublikasikan", ignoreCase = true) ||
            p.contains("WIB") || p.contains("WITA") || p.contains("WIT") ||
            p.contains("Penulis:", ignoreCase = true) ||
            p.contains("Editor:", ignoreCase = true) ||
            p.contains(" • ") || p.contains(" | ")

        p.length >= 60 &&
            spaceCount >= 8 &&
            !isByline &&
            !p.contains("Baca juga", ignoreCase = true) &&
            !p.contains("Daftar keanggotaan", ignoreCase = true) &&
            !p.contains("Simak video", ignoreCase = true) &&
            !p.contains("Copyright", ignoreCase = true)
    }.toList()

    val extractedBody = paragraphs.take(15).joinToString("\n")

    // 2. Panggil Gemini AI persis seperti gaya Build 7 (Merangkum ulang menjadi narasi penyiar berita)
    var lastAiError = ""
    if (apiKey.isNotBlank()) {
        val systemInstructionText = """
            Anda adalah penulis naskah berita singkat (TikTok/Reels/Shorts) profesional.
            Tugas Anda: Baca dan ambil inti utama dari tautan berita yang diberikan, lalu TULIS ULANG (rangkum) menjadi naskah narasi voice-over dalam Bahasa Indonesia yang padat, jelas, dan menarik untuk DURASI TEPAT 15 DETIK (WAJIB 28 hingga 35 kata saja).
            ATURAN KETAT:
            1. Baris pertama wajib diawali "JUDUL: " diikuti judul singkat maksimal 4 kata.
            2. Baris kedua langsung isi rangkuman naskah narasi (28-35 kata, gaya bahasa penyiar berita yang mengalir, JANGAN copy-paste judul atau nama penulis).
            3. DILARANG menulis instruksi kamera, efek suara, tanda kurung seperti [Musik], atau tanda bintang (**).
        """.trimIndent()

        val userPromptWithContext = buildString {
            append("Buatkan rangkuman naskah berita narasi 15 detik (28-35 kata) dari link ini: $url")
            if (cleanFullTitle.isNotBlank()) append("\n\nJudul halaman: $cleanFullTitle")
            if (extractedBody.isNotBlank()) append("\n\nIsi artikel:\n${extractedBody.take(4000)}")
        }

        // Tahap A: Coba dengan Google Search grounding seperti Build 7 (bisa baca link langsung meski diblokir)
        val searchModels = listOf("gemini-2.5-flash", "gemini-2.0-flash")
        for (modelName in searchModels) {
            try {
                val payload = JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", systemInstructionText)
                    )))
                    put("contents", JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(
                            JSONObject().put("text", userPromptWithContext)
                        ))
                    ))
                    put("tools", JSONArray().put(
                        JSONObject().put("google_search", JSONObject())
                    ))
                }

                val parsed = executeGeminiRequest(client, modelName, apiKey, payload)
                if (parsed != null && parsed.second.split(Regex("\\s+")).size >= 15) {
                    return@withContext NewsSummaryResult(
                        headline = parsed.first,
                        script = parsed.second,
                        engineInfo = "Dirangkum Gemini AI + Search ($modelName)"
                    )
                }
            } catch (e: Exception) {
                lastAiError = "$modelName(search): ${e.message}"
                Log.e("NewsCastAI", lastAiError)
            }
        }

        // Tahap B: Coba standar tanpa tools (jika akun API Key tidak mengizinkan google_search)
        val standardModels = listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash")
        for (modelName in standardModels) {
            try {
                val payload = JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", systemInstructionText)
                    )))
                    put("contents", JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(
                            JSONObject().put("text", userPromptWithContext)
                        ))
                    ))
                }

                val parsed = executeGeminiRequest(client, modelName, apiKey, payload)
                if (parsed != null && parsed.second.split(Regex("\\s+")).size >= 15) {
                    return@withContext NewsSummaryResult(
                        headline = parsed.first,
                        script = parsed.second,
                        engineInfo = "Dirangkum Gemini AI ($modelName)"
                    )
                }
            } catch (e: Exception) {
                lastAiError = "$modelName: ${e.message}"
                Log.e("NewsCastAI", lastAiError)
            }
        }
    }

    // 3. Fallback Gratis Tanpa API Key: Ambil inti berita dari slug URL + paragraf isi utama (bukan byline)
    val urlKeywords = url.substringAfterLast("/")
        .substringBefore("?")
        .replace(Regex("[-_]+"), " ")
        .replace(Regex("\\b\\d+\\b"), "")
        .trim()

    val cleanSentences = extractedBody
        .replace(Regex("^[^.!?]{0,120}\\b(?:WIB|WITA|WIT)\\b\\s*[-–—•|]?\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\([^)]*\\)"), "")
        .split(Regex("(?<=[.!?])\\s+"))
        .map { it.trim() }
        .filter { s ->
            s.length >= 35 &&
                !s.equals(cleanFullTitle, ignoreCase = true) &&
                !s.contains("Dipublikasikan", ignoreCase = true)
        }

    val summaryBuilder = StringBuilder()
    var wordTotal = 0
    for (sentence in cleanSentences) {
        val wCount = sentence.split(Regex("\\s+")).size
        if (wordTotal == 0) {
            summaryBuilder.append(sentence)
            wordTotal += wCount
        } else if (wordTotal + wCount <= 38) {
            summaryBuilder.append(" ").append(sentence)
            wordTotal += wCount
        }
        if (wordTotal >= 26) break
    }

    val finalFallback = summaryBuilder.toString().trim().ifBlank {
        val topic = cleanFullTitle.ifBlank { urlKeywords }.ifBlank { "peristiwa terbaru hari ini" }
        "Kabar terkini mengenai $topic menjadi sorotan publik hari ini. Simak perkembangan selengkapnya dalam rangkuman berita singkat berikut."
    }

    val reasonInfo = when {
        apiKey.isBlank() -> "Mode Tanpa API Key (Isi Gemini API Key untuk rangkuman AI penuh)"
        lastAiError.isNotBlank() -> "Fallback Lokal (API Key bermasalah: ${lastAiError.take(55)})"
        else -> "Ringkasan Otomatis"
    }

    return@withContext NewsSummaryResult(
        headline = shortHeadline,
        script = finalFallback,
        engineInfo = reasonInfo
    )
}

private fun executeGeminiRequest(
    client: OkHttpClient,
    modelName: String,
    apiKey: String,
    payload: JSONObject
): Pair<String, String>? {
    val req = Request.Builder()
        .url("https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent?key=$apiKey")
        .post(payload.toString().toRequestBody("application/json".toMediaType()))
        .build()

    var parsedResult: Pair<String, String>? = null
    client.newCall(req).execute().use { resp ->
        val bodyStr = resp.body?.string() ?: ""
        if (!resp.isSuccessful) {
            val errMsg = try {
                JSONObject(bodyStr).optJSONObject("error")?.optString("message")
            } catch (_: Exception) {
                null
            } ?: "HTTP ${resp.code}"
            throw RuntimeException(errMsg)
        }
        val parts = JSONObject(bodyStr)
            .optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")

        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text", "") ?: ""
                if (t.isNotBlank()) sb.append(t).append("\n")
            }
        }
        val rawText = sb.toString().trim()
        if (rawText.isNotBlank()) {
            parsedResult = parseHeadlineAndScript(rawText)
        }
        Unit
    }
    return parsedResult
}

private fun parseHeadlineAndScript(rawText: String): Pair<String, String> {
    val lines = rawText.split("\n").map { it.trim() }.filter { it.isNotBlank() }
    var extractedHeadline = "BERITA TERKINI"
    val scriptLines = mutableListOf<String>()

    for (line in lines) {
        if (line.uppercase().startsWith("JUDUL:")) {
            extractedHeadline = line.removePrefix("JUDUL:").removePrefix("judul:")
                .replace(Regex("[*#\"]"), "")
                .trim()
        } else {
            scriptLines.add(line.replace(Regex("[*#]"), ""))
        }
    }
    var finalScript = scriptLines.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    val wordsArr = finalScript.split(Regex("\\s+"))
    if (wordsArr.size > 38) {
        finalScript = wordsArr.take(36).joinToString(" ") + "."
    }
    return Pair(extractedHeadline.ifBlank { "BERITA TERKINI" }, finalScript)
}

@Composable
fun NewsCastScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("newscast_prefs", Context.MODE_PRIVATE) }

    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var newsUrl by remember { mutableStateOf("") }
    var headline by remember { mutableStateOf("BREAKING NEWS") }
    var scriptText by remember { mutableStateOf("") }
    var selectedVoice by remember {
        mutableStateOf(prefs.getString("fixed_voice_mode", "Penyiar Pria (Bariton)") ?: "Penyiar Pria (Bariton)")
    }
    var use4K by remember { mutableStateOf(false) }
    var selectedImageUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var isProcessing by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Siap membuat video berita otomatis.") }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedImageUris = selectedImageUris + uris
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                prefs.edit().putString("gemini_api_key", it.trim()).apply()
            },
            label = { Text("Gemini API Key (Opsional - Bisa Kosong)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        OutlinedTextField(
            value = newsUrl,
            onValueChange = { newsUrl = it },
            label = { Text("Link Alamat Web Berita") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Button(
            onClick = {
                if (newsUrl.isBlank()) {
                    Toast.makeText(context, "Masukkan link berita terlebih dahulu!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isProcessing = true
                    renderProgress = 0.25f
                    statusText = "[25%] Mengambil & merangkum isi berita dari link..."
                    try {
                        val res = fetchAndSummarizeNewsFree(newsUrl.trim(), apiKey.trim())
                        headline = res.headline
                        scriptText = res.script
                        renderProgress = 1f
                        statusText = "[100%] ${res.engineInfo}"
                    } catch (e: Exception) {
                        statusText = "Gagal ambil berita: ${e.message ?: "Periksa koneksi internet"}"
                    } finally {
                        isProcessing = false
                    }
                }
            },
            enabled = !isProcessing,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("1. Buat Naskah Otomatis dari Link")
        }

        OutlinedTextField(
            value = headline,
            onValueChange = { headline = it },
            label = { Text("Judul Singkat (Banner Atas)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        val wordCount = remember(scriptText) {
            scriptText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
        }
        OutlinedTextField(
            value = scriptText,
            onValueChange = { scriptText = it },
            label = { Text("Naskah Voice Over ($wordCount kata • Durasi otomatis ikut panjang teks)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 4
        )

        Text("Karakter Suara Pembaca Berita Tetap (Tersimpan Otomatis):", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf("Penyiar Pria (Bariton)", "Penyiar Wanita (Tegas)").forEach { voice ->
                FilterChip(
                    selected = selectedVoice == voice,
                    onClick = {
                        selectedVoice = voice
                        prefs.edit().putString("fixed_voice_mode", voice).apply()
                    },
                    label = { Text(voice) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("AI Charon", "AI Kore", "AI Puck").forEach { voice ->
                FilterChip(
                    selected = selectedVoice == voice,
                    onClick = {
                        selectedVoice = voice
                        prefs.edit().putString("fixed_voice_mode", voice).apply()
                    },
                    label = { Text(voice) }
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilterChip(
                selected = !use4K,
                onClick = { use4K = false },
                label = { Text("1080p Full HD (Super Cepat)") },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = use4K,
                onClick = { use4K = true },
                label = { Text("4K Ultra HD (2160×3840)") },
                modifier = Modifier.weight(1f)
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("2. Pilih/Tambah Gambar (${selectedImageUris.size} dipilih)")
            }
            if (selectedImageUris.isNotEmpty()) {
                OutlinedButton(
                    onClick = { selectedImageUris = emptyList() }
                ) {
                    Text("Reset")
                }
            }
        }

        val resLabel = if (use4K) "4K" else "1080p"
        Button(
            onClick = {
                if (scriptText.isBlank() || selectedImageUris.isEmpty()) {
                    Toast.makeText(context, "Isi naskah & pilih minimal 1 gambar!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isProcessing = true
                    renderProgress = 0.02f
                    val startMs = System.currentTimeMillis()
                    try {
                        statusText = "[5%] Merekam suara $selectedVoice..."
                        val audioFile = synthesizeVoiceAudio(
                            context = context,
                            text = scriptText.trim(),
                            voiceMode = selectedVoice,
                            apiKey = apiKey.trim()
                        )
                        renderProgress = 0.25f

                        val audioDurationMs = getAudioDurationMs(audioFile).coerceAtLeast(3000L)
                        val durSec = String.format(Locale.US, "%.1f", audioDurationMs / 1000.0)

                        val (outW, outH, actualLabel) = resolveBestHardwareResolution(use4K)

                        statusText = "[30%] Menyiapkan ${selectedImageUris.size} slide ($actualLabel • $durSec dtk)..."
                        val slideBitmaps = prepareSlideBitmaps(
                            context = context,
                            uris = selectedImageUris,
                            headline = headline,
                            script = scriptText.trim(),
                            width = outW,
                            height = outH,
                            onProgress = { ratio ->
                                val pct = 0.30f + (ratio * 0.35f)
                                renderProgress = pct
                                statusText = "[${(pct * 100).toInt()}%] Menyusun slide & subtitle (${(ratio * selectedImageUris.size).toInt()}/${selectedImageUris.size})..."
                            }
                        )

                        renderProgress = 0.68f
                        statusText = "[68%] Encoding GPU Hardware $actualLabel ($durSec dtk)..."
                        val tempOut = File(context.cacheDir, "render_${actualLabel}_${System.currentTimeMillis()}.mp4")
                        renderUltraFastOpenGLMediaCodec(
                            slideBitmaps = slideBitmaps,
                            audioFile = audioFile,
                            totalDurationMs = audioDurationMs,
                            outputFile = tempOut,
                            width = outW,
                            height = outH,
                            onProgress = { ratio ->
                                val pct = 0.68f + (ratio * 0.27f)
                                renderProgress = pct
                                statusText = "[${(pct * 100).toInt()}%] Merender GPU $actualLabel ($durSec dtk)..."
                            }
                        )

                        slideBitmaps.forEach { if (!it.isRecycled) it.recycle() }

                        renderProgress = 0.97f
                        statusText = "[97%] Menyimpan video MP4 ke Galeri HP..."
                        saveVideoToGallery(context, tempOut, "NewsCast_${actualLabel}_${System.currentTimeMillis()}.mp4")
                        val elapsed = String.format(Locale.US, "%.1f", (System.currentTimeMillis() - startMs) / 1000.0)
                        renderProgress = 1.0f
                        statusText = "[100%] SELESAI dalam $elapsed detik! Video $actualLabel ($durSec dtk) tersimpan di Galeri."
                        Toast.makeText(context, "Video $actualLabel selesai ($elapsed dtk)!", Toast.LENGTH_LONG).show()
                    } catch (e: Throwable) {
                        val errName = e.javaClass.simpleName
                        val errMsg = e.message ?: "Terjadi kesalahan saat merender"
                        statusText = "Error render ($errName): $errMsg"
                    } finally {
                        isProcessing = false
                    }
                }
            },
            enabled = !isProcessing,
            modifier = Modifier.fillMaxWidth()
        ) {
            val pctText = if (isProcessing) " (${(renderProgress * 100).toInt()}%)" else ""
            Text("3. Render GPU $resLabel & Simpan$pctText")
        }

        if (isProcessing || renderProgress > 0f) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                LinearProgressIndicator(
                    progress = { renderProgress },
                    modifier = Modifier.weight(1f).height(8.dp)
                )
                Text(
                    text = "${(renderProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text(statusText, style = MaterialTheme.typography.bodyMedium)
    }
}

fun resolveBestHardwareResolution(request4K: Boolean): Triple<Int, Int, String> {
    if (!request4K) return Triple(1080, 1920, "1080p")

    val candidates = listOf(
        Triple(2160, 3840, "4K"),
        Triple(1440, 2560, "2K-QHD"),
        Triple(1080, 1920, "1080p-HQ")
    )

    val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    for (candidate in candidates) {
        val (w, h, _) = candidate
        val mime = if (w >= 2160) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val supported = codecList.codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                try {
                    val caps = info.getCapabilitiesForType(mime).videoCapabilities
                    caps != null && caps.isSizeSupported(w, h)
                } catch (_: Exception) {
                    false
                }
        }
        if (supported) return candidate
    }
    return Triple(1080, 1920, "1080p-HQ")
}

// =========================================================================
// TAB 2: VIDEO & OVERLAY 4 LAYER
// =========================================================================
@OptIn(UnstableApi::class)
@Composable
fun OverlayMixerScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var bgVideoUri by remember { mutableStateOf<Uri?>(null) }
    var fgVideoUri by remember { mutableStateOf<Uri?>(null) }
    var framePngUri by remember { mutableStateOf<Uri?>(null) }
    var ornamentPngUri by remember { mutableStateOf<Uri?>(null) }
    var fgAlpha by remember { mutableFloatStateOf(0.55f) }
    var use4K by remember { mutableStateOf(false) }

    var isRendering by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Pilih Layer 1 (Video Background) dan overlay PNG/Video untuk digabung via GPU.") }

    val pickBgVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) bgVideoUri = uri
    }
    val pickFgVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) fgVideoUri = uri
    }
    val pickFramePng = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) framePngUri = uri
    }
    val pickOrnamentPng = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) ornamentPngUri = uri
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Video & Overlay 4 Layer (GPU Hardware)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

        OutlinedButton(
            onClick = { pickBgVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (bgVideoUri != null) "Layer 1: Video Background ✅ (Ganti)" else "Layer 1: Pilih Video Background (Wajib)")
        }

        OutlinedButton(
            onClick = { pickFgVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (fgVideoUri != null) "Layer 2: Video Depan / Efek ✅ (Ganti)" else "Layer 2: Pilih Video Depan (Opsional)")
        }

        if (fgVideoUri != null) {
            Text("Transparansi Layer 2 (Video Depan): ${(fgAlpha * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
            Slider(value = fgAlpha, onValueChange = { fgAlpha = it }, valueRange = 0.1f..1.0f)
        }

        OutlinedButton(
            onClick = { pickFramePng.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (framePngUri != null) "Layer 3: Overlay Bingkai PNG ✅ (Ganti)" else "Layer 3: Pilih Overlay Bingkai (PNG)")
        }

        OutlinedButton(
            onClick = { pickOrnamentPng.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (ornamentPngUri != null) "Layer 4: Overlay Ornamen PNG ✅ (Ganti)" else "Layer 4: Pilih Overlay Ornamen / Kaligrafi (PNG)")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilterChip(
                selected = !use4K,
                onClick = { use4K = false },
                label = { Text("1080p Full HD") },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = use4K,
                onClick = { use4K = true },
                label = { Text("4K Ultra HD") },
                modifier = Modifier.weight(1f)
            )
        }

        Button(
            onClick = {
                val bg = bgVideoUri
                if (bg == null) {
                    Toast.makeText(context, "Pilih minimal Layer 1 (Video Background)!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isRendering = true
                    renderProgress = 0.02f
                    val startMs = System.currentTimeMillis()
                    try {
                        val (outW, outH, actualLabel) = resolveBestHardwareResolution(use4K)
                        val tempOut = File(context.cacheDir, "overlay4layer_${System.currentTimeMillis()}.mp4")
                        statusText = "[5%] Memulai GPU OpenGL 4-Layer Mixer ($actualLabel)..."

                        render4LayerGpuTransformer(
                            context = context,
                            bgVideoUri = bg,
                            fgVideoUri = fgVideoUri,
                            fgAlpha = fgAlpha,
                            framePngUri = framePngUri,
                            ornamentPngUri = ornamentPngUri,
                            outputFile = tempOut,
                            width = outW,
                            height = outH,
                            onProgress = { pct ->
                                renderProgress = pct
                                statusText = "[${(pct * 100).toInt()}%] Menggabungkan 4 Layer via GPU Hardware..."
                            }
                        )

                        renderProgress = 0.97f
                        statusText = "[97%] Menyimpan hasil ke Galeri..."
                        saveVideoToGallery(context, tempOut, "Overlay4Layer_${actualLabel}_${System.currentTimeMillis()}.mp4")
                        val elapsed = String.format(Locale.US, "%.1f", (System.currentTimeMillis() - startMs) / 1000.0)
                        renderProgress = 1.0f
                        statusText = "[100%] SELESAI dalam $elapsed detik! Video 4-Layer ($actualLabel) tersimpan di Galeri."
                        Toast.makeText(context, "Video 4-Layer selesai ($elapsed dtk)!", Toast.LENGTH_LONG).show()
                    } catch (e: Throwable) {
                        statusText = "Error 4-Layer (${e.javaClass.simpleName}): ${e.message}"
                    } finally {
                        isRendering = false
                    }
                }
            },
            enabled = !isRendering,
            modifier = Modifier.fillMaxWidth()
        ) {
            val pctText = if (isRendering) " (${(renderProgress * 100).toInt()}%)" else ""
            Text("GABUNGKAN VIDEO 4 LAYER (GPU)$pctText")
        }

        if (isRendering || renderProgress > 0f) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                LinearProgressIndicator(
                    progress = { renderProgress },
                    modifier = Modifier.weight(1f).height(8.dp)
                )
                Text(
                    text = "${(renderProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text(statusText, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(UnstableApi::class)
suspend fun render4LayerGpuTransformer(
    context: Context,
    bgVideoUri: Uri,
    fgVideoUri: Uri?,
    fgAlpha: Float,
    framePngUri: Uri?,
    ornamentPngUri: Uri?,
    outputFile: File,
    width: Int,
    height: Int,
    onProgress: (Float) -> Unit
) = withContext(Dispatchers.Main) {
    val overlays = mutableListOf<TextureOverlay>()

    if (fgVideoUri != null) {
        val fgThumb = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, fgVideoUri)
                val raw = retriever.getFrameAtTime(0)
                if (raw != null) {
                    val scaled = Bitmap.createScaledBitmap(raw, width, height, true)
                    val alphaBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val c = Canvas(alphaBmp)
                    val p = Paint().apply { alpha = (fgAlpha * 255).toInt().coerceIn(25, 255) }
                    c.drawBitmap(scaled, 0f, 0f, p)
                    alphaBmp
                } else null
            } catch (_: Exception) {
                null
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
        }
        if (fgThumb != null) {
            overlays.add(BitmapOverlay.createStaticBitmapOverlay(fgThumb))
        }
    }

    if (framePngUri != null) {
        val bmp = withContext(Dispatchers.IO) { loadScaledBitmap(context, framePngUri, width, height) }
        if (bmp != null) {
            val exact = Bitmap.createScaledBitmap(bmp, width, height, true)
            overlays.add(BitmapOverlay.createStaticBitmapOverlay(exact))
        }
    }

    if (ornamentPngUri != null) {
        val bmp = withContext(Dispatchers.IO) { loadScaledBitmap(context, ornamentPngUri, width, height) }
        if (bmp != null) {
            val exact = Bitmap.createScaledBitmap(bmp, width, height, true)
            overlays.add(BitmapOverlay.createStaticBitmapOverlay(exact))
        }
    }

    val effectsList = mutableListOf<Effect>(
        Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
    )
    if (overlays.isNotEmpty()) {
        effectsList.add(OverlayEffect(ImmutableList.copyOf(overlays)))
    }

    val bgEdited = EditedMediaItem.Builder(MediaItem.fromUri(bgVideoUri))
        .setEffects(Effects(emptyList(), effectsList))
        .build()

    val composition = Composition.Builder(listOf(EditedMediaItemSequence(listOf(bgEdited)))).build()

    suspendCancellableCoroutine<Unit> { cont ->
        val handler = Handler(Looper.getMainLooper())
        val progressHolder = ProgressHolder()
        var finished = false

        val transformer = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished = true
                    onProgress(0.95f)
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished = true
                    if (cont.isActive) cont.resumeWithException(exportException)
                }
            })
            .build()

        val pollRunnable = object : Runnable {
            override fun run() {
                if (!finished && cont.isActive) {
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((progressHolder.progress / 100f).coerceIn(0.05f, 0.94f))
                    }
                    handler.postDelayed(this, 200)
                }
            }
        }

        transformer.start(composition, outputFile.absolutePath)
        handler.post(pollRunnable)

        cont.invokeOnCancellation {
            finished = true
            transformer.cancel()
        }
    }
}

// =========================================================================
// MESIN SUARA PENYIAR PRIA BARITON & WANITA
// =========================================================================
suspend fun synthesizeVoiceAudio(
    context: Context,
    text: String,
    voiceMode: String,
    apiKey: String
): File = withContext(Dispatchers.IO) {
    val isMale = voiceMode.contains("Pria", ignoreCase = true) || voiceMode == "AI Charon" || voiceMode == "AI Puck"

    if (apiKey.isNotBlank()) {
        val targetGeminiVoice = when {
            voiceMode == "AI Charon" -> "Charon"
            voiceMode == "AI Puck" -> "Puck"
            voiceMode == "AI Kore" -> "Kore"
            isMale -> "Charon"
            else -> "Kore"
        }
        try {
            return@withContext callGeminiTts(context, text, targetGeminiVoice, apiKey)
        } catch (e: Exception) {
            Log.e("NewsCastAI", "Gemini TTS fallback: ${e.message}")
        }
    }

    val rawWav = synthesizeOfflineAndroidTts(context, text, isMale)
    return@withContext if (isMale) {
        convertToDeepBaritoneMaleWav(context, rawWav)
    } else {
        rawWav
    }
}

private fun convertToDeepBaritoneMaleWav(context: Context, inputWav: File): File {
    return try {
        val bytes = inputWav.readBytes()
        if (bytes.size <= 44) return inputWav

        val header = bytes.copyOfRange(0, 44)
        val origSampleRate = ByteBuffer.wrap(header, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val channels = ByteBuffer.wrap(header, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        val bitsPerSample = ByteBuffer.wrap(header, 34, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()

        if (bitsPerSample != 16 || origSampleRate <= 8000) return inputWav

        val pcmBuffer = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val totalSamples = (bytes.size - 44) / 2
        val inSamples = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            inSamples[i] = pcmBuffer.short
        }

        val pitchFactor = 0.82
        val outLen = (totalSamples / pitchFactor).toInt()
        val outStream = ByteArrayOutputStream(outLen * 2)
        val outBuf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)

        for (i in 0 until outLen) {
            val srcPos = i * pitchFactor
            val idx0 = srcPos.toInt().coerceIn(0, totalSamples - 1)
            val idx1 = (idx0 + 1).coerceIn(0, totalSamples - 1)
            val frac = srcPos - idx0
            val interpolated = ((inSamples[idx0] * (1.0 - frac)) + (inSamples[idx1] * frac)).toInt().coerceIn(-32768, 32767)
            outBuf.clear()
            outBuf.putShort(interpolated.toShort())
            outStream.write(outBuf.array())
        }

        val maleWav = File(context.cacheDir, "tts_male_baritone_${System.currentTimeMillis()}.wav")
        writePcmAsWav(outStream.toByteArray(), maleWav, origSampleRate, channels, 16)
        maleWav
    } catch (_: Exception) {
        inputWav
    }
}

private suspend fun synthesizeOfflineAndroidTts(
    context: Context,
    text: String,
    isMale: Boolean
): File = suspendCancellableCoroutine { cont ->
    val wavFile = File(context.cacheDir, "tts_offline_${System.currentTimeMillis()}.wav")
    var tts: TextToSpeech? = null
    tts = TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("id", "ID")
            if (isMale) {
                tts?.setPitch(0.88f)
                tts?.setSpeechRate(1.16f)
            } else {
                tts?.setPitch(1.02f)
                tts?.setSpeechRate(1.00f)
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    try { tts?.shutdown() } catch (_: Exception) {}
                    if (cont.isActive) cont.resume(wavFile)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    try { tts?.shutdown() } catch (_: Exception) {}
                    if (cont.isActive) cont.resumeWithException(RuntimeException("Gagal merekam suara offline"))
                }
            })
            val params = Bundle()
            tts?.synthesizeToFile(text, params, wavFile, "news_utterance")
        } else {
            if (cont.isActive) cont.resumeWithException(RuntimeException("Engine TTS HP tidak siap"))
        }
    }
}

private fun callGeminiTts(context: Context, text: String, voiceName: String, apiKey: String): File {
    val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    val payload = JSONObject().apply {
        put("contents", JSONArray().put(
            JSONObject().put("parts", JSONArray().put(
                JSONObject().put("text", "Bacakan dengan intonasi pembawa berita profesional yang tegas, jelas, dan berwibawa: $text")
            ))
        ))
        put("generationConfig", JSONObject().apply {
            put("responseModalities", JSONArray().put("AUDIO"))
            put("speechConfig", JSONObject().put("voiceConfig",
                JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
            ))
        })
    }

    val request = Request.Builder()
        .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent?key=$apiKey")
        .post(payload.toString().toRequestBody("application/json".toMediaType()))
        .build()

    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw RuntimeException("TTS HTTP ${response.code}")
        val b64 = JSONObject(response.body?.string() ?: "{}")
            .getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
            .getJSONObject(0).getJSONObject("inlineData").getString("data")

        val pcmBytes = Base64.decode(b64, Base64.DEFAULT)
        val wavFile = File(context.cacheDir, "tts_gemini_${System.currentTimeMillis()}.wav")
        writePcmAsWav(pcmBytes, wavFile, 24000, 1, 16)
        return wavFile
    }
}

fun getAudioDurationMs(audioFile: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(audioFile.absolutePath)
        val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        durStr?.toLongOrNull() ?: 10_000L
    } catch (_: Exception) {
        10_000L
    } finally {
        try { retriever.release() } catch (_: Exception) {}
    }
}

// =========================================================================
// PENYIAPAN SLIDE BITMAP
// =========================================================================
suspend fun prepareSlideBitmaps(
    context: Context,
    uris: List<Uri>,
    headline: String,
    script: String,
    width: Int,
    height: Int,
    onProgress: (Float) -> Unit
): List<Bitmap> = withContext(Dispatchers.Default) {
    val scale = width / 1080f
    val words = script.split(Regex("\\s+")).filter { it.isNotBlank() }
    val chunks = words.chunked(6).map { it.joinToString(" ") }

    val bitmaps = mutableListOf<Bitmap>()
    uris.forEachIndexed { index, uri ->
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#09090B"))

        val src = loadScaledBitmap(context, uri, width, height)
        if (src != null) {
            val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 95 }
            val bgScale = maxOf(width.toFloat() / src.width, height.toFloat() / src.height)
            val bgW = src.width * bgScale
            val bgH = src.height * bgScale
            canvas.drawBitmap(
                src,
                null,
                RectF((width - bgW) / 2f, (height - bgH) / 2f, (width + bgW) / 2f, (height + bgH) / 2f),
                blurPaint
            )

            val fgScale = minOf(width.toFloat() / src.width, (height * 0.65f) / src.height)
            val fgW = src.width * fgScale
            val fgH = src.height * fgScale
            val top = (height - fgH) / 2f - (40f * scale)
            canvas.drawBitmap(
                src,
                null,
                RectF((width - fgW) / 2f, top, (width + fgW) / 2f, top + fgH),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            src.recycle()
        }

        val gradPaint = Paint().apply {
            shader = LinearGradient(
                0f, height * 0.55f, 0f, height.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb(235, 0, 0, 0)),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, height * 0.55f, width.toFloat(), height.toFloat(), gradPaint)

        val padX = 56f * scale
        val topY = 120f * scale
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E11D48") }
        canvas.drawRoundRect(
            RectF(padX, topY, padX + (260f * scale), topY + (54f * scale)),
            12f * scale, 12f * scale, badgePaint
        )

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 32f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("NEWS FLASH", padX + (24f * scale), topY + (38f * scale), textPaint)

        textPaint.textSize = 44f * scale
        val titleLines = wrapTextLines(textPaint, headline.uppercase(), width - (padX * 2f))
        titleLines.take(2).forEachIndexed { lineIdx, lineText ->
            canvas.drawText(lineText, padX, topY + (115f * scale) + (lineIdx * 54f * scale), textPaint)
        }

        if (chunks.isNotEmpty()) {
            val chunkIdx = ((index.toFloat() / uris.size) * chunks.size).toInt().coerceIn(0, chunks.lastIndex)
            val subText = chunks[chunkIdx]
            textPaint.textSize = 42f * scale
            val subLines = wrapTextLines(textPaint, subText, width - (160f * scale))
            val lineHeight = 56f * scale
            val boxHeight = (subLines.size * lineHeight) + (64f * scale)
            val boxTop = height - (200f * scale) - boxHeight

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 9, 9, 11) }
            canvas.drawRoundRect(
                RectF(48f * scale, boxTop, width - (48f * scale), boxTop + boxHeight),
                22f * scale, 22f * scale, boxPaint
            )

            subLines.forEachIndexed { lineIdx, lineText ->
                canvas.drawText(
                    lineText,
                    80f * scale,
                    boxTop + (56f * scale) + (lineIdx * lineHeight),
                    textPaint
                )
            }
        }

        bitmaps.add(bmp)
        onProgress((index + 1).toFloat() / uris.size.toFloat())
    }
    return@withContext bitmaps
}

fun loadScaledBitmap(context: Context, uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? {
    return try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }

        var inSampleSize = 1
        if (options.outHeight > reqHeight || options.outWidth > reqWidth) {
            val halfHeight = options.outHeight / 2
            val halfWidth = options.outWidth / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }

        val decodeOptions = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOptions) }
    } catch (_: Exception) {
        null
    }
}

fun wrapTextLines(paint: Paint, text: String, maxWidth: Float): List<String> {
    val words = text.split(" ")
    val lines = mutableListOf<String>()
    var current = ""
    for (word in words) {
        val test = if (current.isEmpty()) word else "$current $word"
        if (paint.measureText(test) <= maxWidth) {
            current = test
        } else {
            if (current.isNotEmpty()) lines.add(current)
            current = word
        }
    }
    if (current.isNotEmpty()) lines.add(current)
    return lines
}

// =========================================================================
// MESIN RENDER ULTRA-CEPAT: GPU OpenGL ES 2.0 + HARDWARE MediaCodec
// =========================================================================
suspend fun renderUltraFastOpenGLMediaCodec(
    slideBitmaps: List<Bitmap>,
    audioFile: File,
    totalDurationMs: Long,
    outputFile: File,
    width: Int,
    height: Int,
    onProgress: (Float) -> Unit
) = withContext(Dispatchers.Default) {
    val videoOnlyFile = File(outputFile.parentFile, "v_only_${System.currentTimeMillis()}.mp4")
    val audioOnlyFile = File(outputFile.parentFile, "a_only_${System.currentTimeMillis()}.mp4")

    encodeVideoTrackOpenGL(
        slideBitmaps = slideBitmaps,
        totalDurationMs = totalDurationMs,
        videoOutputFile = videoOnlyFile,
        width = width,
        height = height,
        onProgress = { p -> onProgress(p * 0.65f) }
    )
    onProgress(0.68f)

    val hasAudio = encodeAudioTrackAAC(audioFile, totalDurationMs, audioOnlyFile)
    onProgress(0.88f)

    muxVideoAndAudioTracks(
        videoFile = videoOnlyFile,
        audioFile = if (hasAudio) audioOnlyFile else null,
        finalOutputFile = outputFile
    )
    onProgress(1.0f)

    videoOnlyFile.delete()
    audioOnlyFile.delete()
}

private fun encodeVideoTrackOpenGL(
    slideBitmaps: List<Bitmap>,
    totalDurationMs: Long,
    videoOutputFile: File,
    width: Int,
    height: Int,
    onProgress: (Float) -> Unit
) {
    val mimeType = if (width >= 2160) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
    val bitRate = when {
        width >= 2160 -> 24_000_000
        width >= 1440 -> 16_000_000
        else -> 12_000_000
    }
    val videoFormat = MediaFormat.createVideoFormat(mimeType, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }

    val videoEncoder = MediaCodec.createEncoderByType(mimeType)
    videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val inputSurface = videoEncoder.createInputSurface()
    val eglHelper = EglSurfaceHelper(inputSurface)
    videoEncoder.start()

    val muxer = MediaMuxer(videoOutputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var trackIndex = -1
    var muxerStarted = false
    val bufferInfo = MediaCodec.BufferInfo()

    fun drainVideo(endOfStream: Boolean) {
        if (endOfStream) videoEncoder.signalEndOfInputStream()
        var emptySpins = 0
        while (true) {
            val status = videoEncoder.dequeueOutputBuffer(bufferInfo, 10_000)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    emptySpins++
                    if (emptySpins > 150) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(videoEncoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                status >= 0 -> {
                    emptySpins = 0
                    val encoded = videoEncoder.getOutputBuffer(status)
                    if (encoded != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                        encoded.position(bufferInfo.offset)
                        encoded.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                    }
                    videoEncoder.releaseOutputBuffer(status, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
    }

    val slideDurationUs = (totalDurationMs * 1000L) / slideBitmaps.size.coerceAtLeast(1)
    slideBitmaps.forEachIndexed { index, bitmap ->
        val ptsUs = index * slideDurationUs
        eglHelper.drawBitmapFrame(bitmap, ptsUs * 1000L)
        drainVideo(false)
        onProgress((index + 1).toFloat() / slideBitmaps.size.toFloat())
    }

    val lastBitmap = slideBitmaps.last()
    val finalPtsUs = (totalDurationMs * 1000L) - 33_333L
    if (finalPtsUs > (slideBitmaps.size - 1) * slideDurationUs) {
        eglHelper.drawBitmapFrame(lastBitmap, finalPtsUs * 1000L)
        drainVideo(false)
    }

    drainVideo(true)

    eglHelper.release()
    videoEncoder.stop()
    videoEncoder.release()
    if (muxerStarted) {
        muxer.stop()
    }
    muxer.release()
}

private fun encodeAudioTrackAAC(
    audioFile: File,
    totalDurationMs: Long,
    audioOutputFile: File
): Boolean {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(audioFile.absolutePath)
    } catch (_: Exception) {
        return false
    }

    var srcAudioTrack = -1
    var srcFormat: MediaFormat? = null
    for (i in 0 until extractor.trackCount) {
        val fmt = extractor.getTrackFormat(i)
        if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
            srcAudioTrack = i
            srcFormat = fmt
            break
        }
    }
    if (srcAudioTrack < 0 || srcFormat == null) {
        extractor.release()
        return false
    }

    extractor.selectTrack(srcAudioTrack)
    val srcMime = srcFormat.getString(MediaFormat.KEY_MIME) ?: MediaFormat.MIMETYPE_AUDIO_RAW
    val sampleRate = if (srcFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 24000
    val channelCount = if (srcFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1

    val aacFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
    }

    val aacEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    aacEncoder.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    aacEncoder.start()

    val muxer = MediaMuxer(audioOutputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var audioTrackIndex = -1
    var muxerStarted = false
    val outInfo = MediaCodec.BufferInfo()

    fun drainAac(endOfStream: Boolean) {
        var emptySpins = 0
        while (true) {
            val status = aacEncoder.dequeueOutputBuffer(outInfo, 5_000)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    emptySpins++
                    if (emptySpins > 150) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        audioTrackIndex = muxer.addTrack(aacEncoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                status >= 0 -> {
                    emptySpins = 0
                    val encoded = aacEncoder.getOutputBuffer(status)
                    if (encoded != null && (outInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && outInfo.size > 0 && muxerStarted) {
                        encoded.position(outInfo.offset)
                        encoded.limit(outInfo.offset + outInfo.size)
                        muxer.writeSampleData(audioTrackIndex, encoded, outInfo)
                    }
                    aacEncoder.releaseOutputBuffer(status, false)
                    if ((outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
    }

    val decoder: MediaCodec? = if (srcMime != MediaFormat.MIMETYPE_AUDIO_RAW) {
        MediaCodec.createDecoderByType(srcMime).apply {
            configure(srcFormat, null, null, 0)
            start()
        }
    } else null

    var inputDone = false
    var decoderDone = (decoder == null)
    val decInfo = MediaCodec.BufferInfo()
    var safetyLoops = 0

    while (!decoderDone && safetyLoops < 10_000) {
        safetyLoops++
        if (!inputDone) {
            val inIdx = decoder!!.dequeueInputBuffer(5_000)
            if (inIdx >= 0) {
                val inBuf = decoder.getInputBuffer(inIdx)!!
                val size = extractor.readSampleData(inBuf, 0)
                if (size < 0) {
                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
        }

        val outIdx = decoder!!.dequeueOutputBuffer(decInfo, 5_000)
        if (outIdx >= 0) {
            val pcmBuf = decoder.getOutputBuffer(outIdx)
            if (pcmBuf != null && decInfo.size > 0) {
                var offset = decInfo.offset
                val end = decInfo.offset + decInfo.size
                while (offset < end) {
                    val encInIdx = aacEncoder.dequeueInputBuffer(10_000)
                    if (encInIdx >= 0) {
                        val encInBuf = aacEncoder.getInputBuffer(encInIdx)!!
                        encInBuf.clear()
                        val chunk = minOf(end - offset, encInBuf.remaining())
                        val dup = pcmBuf.duplicate()
                        dup.position(offset)
                        dup.limit(offset + chunk)
                        encInBuf.put(dup)
                        aacEncoder.queueInputBuffer(encInIdx, 0, chunk, decInfo.presentationTimeUs, 0)
                        offset += chunk
                    }
                    drainAac(false)
                }
            }
            decoder.releaseOutputBuffer(outIdx, false)
            if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                decoderDone = true
            }
        }
    }

    if (decoder == null) {
        val rawBuf = ByteBuffer.allocate(65536)
        while (true) {
            val size = extractor.readSampleData(rawBuf, 0)
            if (size < 0) break
            val encInIdx = aacEncoder.dequeueInputBuffer(10_000)
            if (encInIdx >= 0) {
                val encInBuf = aacEncoder.getInputBuffer(encInIdx)!!
                encInBuf.clear()
                rawBuf.position(0)
                rawBuf.limit(minOf(size, encInBuf.remaining()))
                encInBuf.put(rawBuf)
                aacEncoder.queueInputBuffer(encInIdx, 0, rawBuf.limit(), extractor.sampleTime, 0)
                extractor.advance()
            }
            drainAac(false)
        }
    }

    val eosInIdx = aacEncoder.dequeueInputBuffer(10_000)
    if (eosInIdx >= 0) {
        aacEncoder.queueInputBuffer(eosInIdx, 0, 0, totalDurationMs * 1000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }
    drainAac(true)

    try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
    try { extractor.release() } catch (_: Exception) {}
    try { aacEncoder.stop(); aacEncoder.release() } catch (_: Exception) {}
    if (muxerStarted) {
        try { muxer.stop() } catch (_: Exception) {}
    }
    try { muxer.release() } catch (_: Exception) {}
    return muxerStarted
}

private fun muxVideoAndAudioTracks(
    videoFile: File,
    audioFile: File?,
    finalOutputFile: File
) {
    val muxer = MediaMuxer(finalOutputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val vExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
    var vTrackOut = -1
    if (vExtractor.trackCount > 0) {
        vExtractor.selectTrack(0)
        vTrackOut = muxer.addTrack(vExtractor.getTrackFormat(0))
    }

    var aExtractor: MediaExtractor? = null
    var aTrackOut = -1
    if (audioFile != null && audioFile.exists() && audioFile.length() > 0) {
        aExtractor = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }
        if (aExtractor.trackCount > 0) {
            aExtractor.selectTrack(0)
            aTrackOut = muxer.addTrack(aExtractor.getTrackFormat(0))
        }
    }

    muxer.start()
    val buf = ByteBuffer.allocate(1024 * 1024)
    val info = MediaCodec.BufferInfo()

    if (vTrackOut >= 0) {
        while (true) {
            val sampleSize = vExtractor.readSampleData(buf, 0)
            if (sampleSize < 0) break
            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = vExtractor.sampleTime
            info.flags = vExtractor.sampleFlags
            muxer.writeSampleData(vTrackOut, buf, info)
            vExtractor.advance()
        }
    }

    if (aExtractor != null && aTrackOut >= 0) {
        while (true) {
            val sampleSize = aExtractor.readSampleData(buf, 0)
            if (sampleSize < 0) break
            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = aExtractor.sampleTime
            info.flags = aExtractor.sampleFlags
            muxer.writeSampleData(aTrackOut, buf, info)
            aExtractor.advance()
        }
    }

    vExtractor.release()
    aExtractor?.release()
    muxer.stop()
    muxer.release()
}

// =========================================================================
// HELPER OPENGL ES 2.0 SURFACE
// =========================================================================
private class EglSurfaceHelper(surface: Surface) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var textureId = 0

    private val vertexData: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(floatArrayOf(
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f
        )).apply { position(0) }

    init {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, configs.size, numConfigs, 0)

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfaceAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, """
            attribute vec4 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = aTex;
            }
        """.trimIndent())
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """.trimIndent())

        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    fun drawBitmapFrame(bitmap: Bitmap, presentationTimeNs: Long) {
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        GLES20.glViewport(0, 0, bitmap.width, bitmap.height)
        GLES20.glUseProgram(program)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)

        val posLoc = GLES20.glGetAttribLocation(program, "aPos")
        val texLoc = GLES20.glGetAttribLocation(program, "aTex")

        vertexData.position(0)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, vertexData)
        GLES20.glEnableVertexAttribArray(posLoc)

        vertexData.position(2)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, vertexData)
        GLES20.glEnableVertexAttribArray(texLoc)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun release() {
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(eglDisplay, eglSurface)
        EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)
    }

    private fun compileShader(type: Int, code: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, code)
        GLES20.glCompileShader(shader)
        return shader
    }
}

fun writePcmAsWav(pcm: ByteArray, file: File, sampleRate: Int, channels: Int, bitDepth: Int) {
    val byteRate = sampleRate * channels * (bitDepth / 8)
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt(36 + pcm.size)
        put("WAVE".toByteArray())
        put("fmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(channels.toShort())
        putInt(sampleRate)
        putInt(byteRate)
        putShort((channels * (bitDepth / 8)).toShort())
        putShort(bitDepth.toShort())
        put("data".toByteArray())
        putInt(pcm.size)
    }.array()
    FileOutputStream(file).use {
        it.write(header)
        it.write(pcm)
    }
}

fun saveVideoToGallery(context: Context, sourceFile: File, displayName: String) {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/NewsCastAI")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
    resolver.openOutputStream(uri)?.use { out -> sourceFile.inputStream().use { it.copyTo(out) } }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
}
