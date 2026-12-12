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
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Html
import android.util.Log
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            try {
                getSharedPreferences("newscast_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("last_crash_log", "${throwable.javaClass.simpleName}: ${throwable.message}")
                    .apply()
            } catch (_: Throwable) {
            }
            defaultHandler?.uncaughtException(Thread.currentThread(), throwable)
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
// 1. PENGELOLA ASET SUARA LOKAL (NEURAL ONNX ZIP/FOLDER + VOICES + IMPORT HP)
// =========================================================================
data class LocalAudioAsset(
    val id: String,
    val label: String,
    val sourceType: String, // "NEURAL_ONNX_ZIP", "NEURAL_ONNX", "ASSET", "FILE", "TTS_BUILT_IN"
    val pathOrKey: String
)

fun loadAllLocalAudioAssets(context: Context): List<LocalAudioAsset> {
    val result = mutableListOf<LocalAudioAsset>()

    // 1. Scan otomatis file .zip maupun folder di dalam app/src/main/assets/tts_models/
    try {
        val modelEntries = context.assets.list("tts_models") ?: emptyArray()
        modelEntries.sorted().forEach { entryName ->
            if (entryName.endsWith(".zip", ignoreCase = true)) {
                val cleanLabel = entryName.substringBeforeLast(".")
                    .replace("_", " ")
                    .replace("-", " ")
                result.add(
                    LocalAudioAsset(
                        id = "onnx_zip_$entryName",
                        label = "Neural AI: $cleanLabel",
                        sourceType = "NEURAL_ONNX_ZIP",
                        pathOrKey = "tts_models/$entryName"
                    )
                )
            } else {
                val subFiles = context.assets.list("tts_models/$entryName") ?: emptyArray()
                if (subFiles.any { it.endsWith(".onnx", ignoreCase = true) }) {
                    val cleanLabel = entryName.replace("_", " ").replace("-", " ")
                    result.add(
                        LocalAudioAsset(
                            id = "onnx_$entryName",
                            label = "Neural AI: $cleanLabel",
                            sourceType = "NEURAL_ONNX",
                            pathOrKey = "tts_models/$entryName"
                        )
                    )
                }
            }
        }
    } catch (_: Exception) {
    }

    // 2. Scan file MP3/WAV/M4A/OGG di dalam folder APK: app/src/main/assets/voices/
    try {
        val assetFiles = context.assets.list("voices") ?: emptyArray()
        assetFiles.sorted().forEach { fileName ->
            val lower = fileName.lowercase(Locale.US)
            if (lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".m4a") || lower.endsWith(".ogg")) {
                val cleanLabel = fileName.substringBeforeLast(".")
                    .replace("_", " ")
                    .replace("-", " ")
                result.add(
                    LocalAudioAsset(
                        id = "asset_$fileName",
                        label = "APK Audio: $cleanLabel",
                        sourceType = "ASSET",
                        pathOrKey = "voices/$fileName"
                    )
                )
            }
        }
    } catch (_: Exception) {
    }

    // 3. Scan file audio yang di-import dari HP ke folder internal: filesDir/custom_voices/
    try {
        val customDir = File(context.filesDir, "custom_voices")
        if (customDir.exists() && customDir.isDirectory) {
            customDir.listFiles()?.sortedBy { it.name }?.forEach { file ->
                if (file.isFile && file.length() > 256) {
                    val cleanLabel = file.nameWithoutExtension
                        .replace("_", " ")
                        .replace("-", " ")
                    result.add(
                        LocalAudioAsset(
                            id = "file_${file.name}",
                            label = "HP Audio: $cleanLabel",
                            sourceType = "FILE",
                            pathOrKey = file.absolutePath
                        )
                    )
                }
            }
        }
    } catch (_: Exception) {
    }

    // 4. Mesin TTS offline bawaan HP (Pria Bariton & Wanita Tegas)
    result.add(LocalAudioAsset("tts_male", "TTS Offline: Penyiar Pria (Bariton)", "TTS_BUILT_IN", "MALE"))
    result.add(LocalAudioAsset("tts_female", "TTS Offline: Penyiar Wanita (Tegas)", "TTS_BUILT_IN", "FEMALE"))

    return result
}

fun importAudioUriToLocalAssets(context: Context, uri: Uri): LocalAudioAsset {
    val customDir = File(context.filesDir, "custom_voices")
    if (!customDir.exists()) customDir.mkdirs()

    var rawName = "Suara_Lokal_${System.currentTimeMillis()}.mp3"
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIdx >= 0) {
                val fetched = cursor.getString(nameIdx)
                if (!fetched.isNullOrBlank()) rawName = fetched
            }
        }
    } catch (_: Exception) {
    }

    val safeFileName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val destFile = File(customDir, safeFileName)
    context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(destFile).use { output ->
            input.copyTo(output)
        }
    } ?: throw RuntimeException("Gagal membaca file audio dari penyimpanan HP.")

    val cleanLabel = destFile.nameWithoutExtension.replace("_", " ").replace("-", " ")
    return LocalAudioAsset(
        id = "file_${destFile.name}",
        label = "HP Audio: $cleanLabel",
        sourceType = "FILE",
        pathOrKey = destFile.absolutePath
    )
}

// =========================================================================
// 2. FUNGSI PERANGKUM BERITA AI (MENDUKUNG GEMINI AI & CHATGPT / OPENAI)
// =========================================================================
data class NewsSummaryResult(
    val headline: String,
    val script: String,
    val engineInfo: String
)

suspend fun fetchAndSummarizeNewsMultiAI(url: String, apiKey: String): NewsSummaryResult = withContext(Dispatchers.IO) {
    val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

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
    val trimmedKey = apiKey.trim()
    var lastAiError = ""

    if (trimmedKey.isNotBlank()) {
        val systemInstructionText = """
            Anda adalah penulis naskah berita singkat (TikTok/Reels/Shorts) profesional.
            Tugas Anda: Baca dan ambil inti utama dari tautan/artikel berita yang diberikan, lalu TULIS ULANG (rangkum) menjadi naskah narasi voice-over dalam Bahasa Indonesia yang padat, jelas, dan menarik untuk DURASI TEPAT 15 DETIK (WAJIB 28 hingga 35 kata saja).
            ATURAN KETAT:
            1. Baris pertama wajib diawali "JUDUL: " diikuti judul singkat maksimal 4 kata.
            2. Baris kedua langsung isi rangkuman naskah narasi (28-35 kata, gaya bahasa penyiar berita yang mengalir, JANGAN copy-paste judul atau nama penulis).
            3. DILARANG menulis instruksi kamera, efek suara, tanda kurung seperti [Musik], atau tanda bintang (**).
        """.trimIndent()

        val userPromptWithContext = buildString {
            append("Buatkan rangkuman naskah berita narasi 15 detik (28-35 kata) dari link ini: $url")
            if (cleanFullTitle.isNotBlank()) append("\n\nJudul halaman: $cleanFullTitle")
            if (extractedBody.isNotBlank()) append("\n\nIsi artikel:\n${extractedBody.take(4500)}")
        }

        if (trimmedKey.startsWith("sk-")) {
            val openAiModels = listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-3.5-turbo")
            for (modelName in openAiModels) {
                try {
                    val payload = JSONObject().apply {
                        put("model", modelName)
                        put("temperature", 0.5)
                        put("messages", JSONArray().apply {
                            put(JSONObject().apply {
                                put("role", "system")
                                put("content", systemInstructionText)
                            })
                            put(JSONObject().apply {
                                put("role", "user")
                                put("content", userPromptWithContext)
                            })
                        })
                    }

                    val parsed = executeOpenAiRequest(client, trimmedKey, payload)
                    if (parsed != null && parsed.second.split(Regex("\\s+")).size >= 15) {
                        return@withContext NewsSummaryResult(
                            headline = parsed.first,
                            script = parsed.second,
                            engineInfo = "Dirangkum ChatGPT ($modelName)"
                        )
                    }
                } catch (e: Exception) {
                    lastAiError = "ChatGPT($modelName): ${e.message}"
                    Log.e("NewsCastAI", lastAiError)
                }
            }
        } else {
            val searchModels = listOf("gemini-3-flash-preview", "gemini-3.5-flash", "gemini-2.5-flash")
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

                    val parsed = executeGeminiRequest(client, modelName, trimmedKey, payload)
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

            val standardModels = listOf("gemini-3-flash-preview", "gemini-3.5-flash", "gemini-2.5-flash")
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

                    val parsed = executeGeminiRequest(client, modelName, trimmedKey, payload)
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
    }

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
        trimmedKey.isBlank() -> "Mode Tanpa API Key (Isi Gemini atau ChatGPT sk-... untuk rangkuman AI)"
        lastAiError.isNotBlank() -> "Fallback Lokal (API Key bermasalah: ${lastAiError.take(55)})"
        else -> "Ringkasan Otomatis"
    }

    return@withContext NewsSummaryResult(
        headline = shortHeadline,
        script = finalFallback,
        engineInfo = reasonInfo
    )
}

private fun executeOpenAiRequest(
    client: OkHttpClient,
    apiKey: String,
    payload: JSONObject
): Pair<String, String>? {
    val req = Request.Builder()
        .url("https://api.openai.com/v1/chat/completions")
        .header("Authorization", "Bearer $apiKey")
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
        val content = JSONObject(bodyStr)
            .optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content", "")?.trim() ?: ""

        if (content.isNotBlank()) {
            parsedResult = parseHeadlineAndScript(content)
        }
        Unit
    }
    return parsedResult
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

    var apiKey by remember { mutableStateOf(prefs.getString("ai_api_key", prefs.getString("gemini_api_key", "") ?: "") ?: "") }
    var localAssets by remember { mutableStateOf(loadAllLocalAudioAssets(context)) }

    var newsUrl by remember { mutableStateOf("") }
    var headline by remember { mutableStateOf("BREAKING NEWS") }
    var scriptText by remember { mutableStateOf("") }

    var selectedAssetId by remember {
        mutableStateOf(
            prefs.getString("selected_local_asset_id", localAssets.firstOrNull()?.id ?: "tts_male")
                ?: "tts_male"
        )
    }

    var use4K by remember { mutableStateOf(false) }
    var selectedImageUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var isProcessing by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Siap merangkum berita (Gemini / ChatGPT) & merender video.") }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedImageUris = selectedImageUris + uris
        }
    }

    val audioFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val imported = importAudioUriToLocalAssets(context, uri)
                localAssets = loadAllLocalAudioAssets(context)
                selectedAssetId = imported.id
                prefs.edit().putString("selected_local_asset_id", imported.id).apply()
                statusText = "Aset suara lokal ditambahkan: ${imported.label}"
                Toast.makeText(context, "Berhasil menambah: ${imported.label}", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                statusText = "Gagal import audio: ${e.message}"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val detectedProvider = when {
            apiKey.trim().startsWith("sk-") -> "Terdeteksi: ChatGPT / OpenAI API Key"
            apiKey.trim().startsWith("AIza") -> "Terdeteksi: Google Gemini API Key"
            apiKey.isNotBlank() -> "API Key Kustom (Gemini)"
            else -> "Opsional: Bisa pakai Gemini (AIza...) atau ChatGPT (sk-...)"
        }

        OutlinedTextField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                prefs.edit().putString("ai_api_key", it.trim()).apply()
            },
            label = { Text("API Key AI (Gemini AIza... atau ChatGPT sk-...)") },
            supportingText = { Text(detectedProvider) },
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
                        val res = fetchAndSummarizeNewsMultiAI(newsUrl.trim(), apiKey.trim())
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
            label = { Text("Naskah Voice Over / Subtitle ($wordCount kata)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 4
        )

        val activeAsset = localAssets.find { it.id == selectedAssetId } ?: localAssets.first()
        Text(
            "Karakter Suara Offline Aktif: ${activeAsset.label}",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { audioFilePicker.launch("audio/*") },
                modifier = Modifier.weight(1f)
            ) {
                Text("+ Import Audio MP3/WAV HP (${localAssets.size})")
            }

            if (activeAsset.sourceType == "FILE") {
                OutlinedButton(
                    onClick = {
                        try {
                            File(activeAsset.pathOrKey).delete()
                            localAssets = loadAllLocalAudioAssets(context)
                            selectedAssetId = localAssets.first().id
                            prefs.edit().putString("selected_local_asset_id", selectedAssetId).apply()
                            Toast.makeText(context, "Aset dihapus", Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {
                        }
                    }
                ) {
                    Text("Hapus")
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            localAssets.forEach { asset ->
                FilterChip(
                    selected = selectedAssetId == asset.id,
                    onClick = {
                        selectedAssetId = asset.id
                        prefs.edit().putString("selected_local_asset_id", asset.id).apply()
                    },
                    label = { Text(asset.label) }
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
                        statusText = "[5%] Memproses suara offline (${activeAsset.label})..."
                        val (audioFile, usedVoiceInfo) = resolveLocalVoiceAudio(
                            context = context,
                            text = scriptText.trim(),
                            asset = activeAsset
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
                                statusText = when {
                                    ratio < 0.88f -> "[${(pct * 100).toInt()}%] Merender GPU $actualLabel ($durSec dtk)..."
                                    ratio < 0.94f -> "[${(pct * 100).toInt()}%] Mengonversi audio AAC..."
                                    else -> "[${(pct * 100).toInt()}%] Menggabungkan video & audio MP4..."
                                }
                            }
                        )

                        slideBitmaps.forEach { if (!it.isRecycled) it.recycle() }

                        renderProgress = 0.97f
                        statusText = "[97%] Menyimpan video MP4 ke Galeri HP..."
                        saveVideoToGallery(context, tempOut, "NewsCast_${actualLabel}_${System.currentTimeMillis()}.mp4")
                        val elapsed = String.format(Locale.US, "%.1f", (System.currentTimeMillis() - startMs) / 1000.0)
                        renderProgress = 1.0f
                        statusText = "[100%] SELESAI ($elapsed dtk)! Suara: $usedVoiceInfo • Tersimpan di Galeri."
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

// =========================================================================
// 3. EKSTRAKTOR SUARA OFFLINE (SHERPA-ONNX ZIP/FOLDER + ASSETS + TTS BARITON)
// =========================================================================
suspend fun resolveLocalVoiceAudio(
    context: Context,
    text: String,
    asset: LocalAudioAsset
): Pair<File, String> = withContext(Dispatchers.IO) {
    when (asset.sourceType) {
        "NEURAL_ONNX_ZIP", "NEURAL_ONNX" -> {
            try {
                val wavFile = synthesizeSherpaOnnxOffline(
                    context = context,
                    text = text,
                    assetPath = asset.pathOrKey,
                    isZip = asset.sourceType == "NEURAL_ONNX_ZIP"
                )
                return@withContext Pair(wavFile, asset.label)
            } catch (e: Throwable) {
                Log.w("NewsCastAI", "Sherpa-ONNX fallback ke TTS HP: ${e.message}")
                val fallbackWav = synthesizeOfflineAndroidTts(context, text, true)
                return@withContext Pair(fallbackWav, "${asset.label} (Fallback TTS)")
            }
        }
        "ASSET" -> {
            val ext = asset.pathOrKey.substringAfterLast(".", "mp3")
            val outFile = File(context.cacheDir, "local_asset_${System.currentTimeMillis()}.$ext")
            context.assets.open(asset.pathOrKey).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            return@withContext Pair(outFile, asset.label)
        }
        "FILE" -> {
            val f = File(asset.pathOrKey)
            if (!f.exists() || f.length() < 256) {
                throw RuntimeException("File audio lokal tidak ditemukan: ${asset.label}")
            }
            return@withContext Pair(f, asset.label)
        }
        else -> {
            val isMale = asset.pathOrKey == "MALE"
            val wav = synthesizeOfflineAndroidTts(context, text, isMale)
            return@withContext Pair(wav, asset.label)
        }
    }
}

private fun extractAssetZipToCache(context: Context, assetZipPath: String, destDir: File) {
    val marker = File(destDir, ".extracted_ok")
    if (marker.exists()) return
    if (!destDir.exists()) destDir.mkdirs()

    context.assets.open(assetZipPath).use { rawIn ->
        ZipInputStream(rawIn).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (outFile.canonicalPath.startsWith(destDir.canonicalPath)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
    marker.writeText("ok")
}

private fun copyAssetFolderToCache(context: Context, assetPath: String, destDir: File) {
    val files = context.assets.list(assetPath) ?: emptyArray()
    if (files.isEmpty()) {
        if (!destDir.exists() || destDir.length() == 0L) {
            destDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                FileOutputStream(destDir).use { output ->
                    input.copyTo(output)
                }
            }
        }
    } else {
        if (!destDir.exists()) destDir.mkdirs()
        for (child in files) {
            copyAssetFolderToCache(context, "$assetPath/$child", File(destDir, child))
        }
    }
}

private fun synthesizeSherpaOnnxOffline(
    context: Context,
    text: String,
    assetPath: String,
    isZip: Boolean
): File {
    val modelKeyName = assetPath.substringAfterLast("/").substringBeforeLast(".")
    val cacheModelDir = File(context.filesDir, "extracted_onnx/$modelKeyName")

    if (isZip) {
        extractAssetZipToCache(context, assetPath, cacheModelDir)
    } else {
        copyAssetFolderToCache(context, assetPath, cacheModelDir)
    }

    // Cari file .onnx secara rekursif (aman meski di dalam ZIP terbungkus 1 subfolder lagi)
    val onnxFile = cacheModelDir.walkTopDown().firstOrNull { it.isFile && it.extension.equals("onnx", ignoreCase = true) }
        ?: throw RuntimeException("File .onnx tidak ditemukan di $assetPath")
    val actualModelRoot = onnxFile.parentFile ?: cacheModelDir
    val tokensFile = File(actualModelRoot, "tokens.txt")
    val dataDir = File(actualModelRoot, "espeak-ng-data")

    val vitsClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig")
    val vitsConfig = vitsClass.getDeclaredConstructor().newInstance()
    vitsClass.getMethod("setModel", String::class.java).invoke(vitsConfig, onnxFile.absolutePath)
    vitsClass.getMethod("setTokens", String::class.java).invoke(vitsConfig, tokensFile.absolutePath)
    if (dataDir.exists()) {
        vitsClass.getMethod("setDataDir", String::class.java).invoke(vitsConfig, dataDir.absolutePath)
    }

    val modelConfigClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsModelConfig")
    val modelConfig = modelConfigClass.getDeclaredConstructor().newInstance()
    modelConfigClass.getMethod("setVits", vitsClass).invoke(modelConfig, vitsConfig)
    modelConfigClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelConfig, 4)

    val ttsConfigClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsConfig")
    val ttsConfig = ttsConfigClass.getDeclaredConstructor().newInstance()
    ttsConfigClass.getMethod("setModel", modelConfigClass).invoke(ttsConfig, modelConfig)

    val offlineTtsClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
    val offlineTts = try {
        offlineTtsClass.getDeclaredConstructor(
            android.content.res.AssetManager::class.java,
            ttsConfigClass
        ).newInstance(null, ttsConfig)
    } catch (_: NoSuchMethodException) {
        offlineTtsClass.getDeclaredConstructor(ttsConfigClass).newInstance(ttsConfig)
    }

    val audioObj = offlineTtsClass.getMethod(
        "generate",
        String::class.java,
        Int::class.javaPrimitiveType,
        Float::class.javaPrimitiveType
    ).invoke(offlineTts, text, 0, 1.0f)

    val samples = audioObj.javaClass.getMethod("getSamples").invoke(audioObj) as FloatArray
    val sampleRate = audioObj.javaClass.getMethod("getSampleRate").invoke(audioObj) as Int

    try {
        offlineTtsClass.getMethod("release").invoke(offlineTts)
    } catch (_: Exception) {
    }

    val outWav = File(context.cacheDir, "neural_onnx_${System.currentTimeMillis()}.wav")
    writeFloatSamplesToWav(samples, sampleRate, outWav)
    return outWav
}

private fun writeFloatSamplesToWav(samples: FloatArray, sampleRate: Int, outputWav: File) {
    val pcmBytes = ByteArray(samples.size * 2)
    val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
    for (s in samples) {
        val clamped = (s * 32767.0f).toInt().coerceIn(-32768, 32767)
        buf.putShort(clamped.toShort())
    }

    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(36 + pcmBytes.size)
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(sampleRate)
        putInt(sampleRate * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(pcmBytes.size)
    }.array()

    FileOutputStream(outputWav).use { fos ->
        fos.write(header)
        fos.write(pcmBytes)
    }
}

private suspend fun synthesizeOfflineAndroidTts(
    context: Context,
    text: String,
    isMale: Boolean
): File = suspendCancellableCoroutine { cont ->
    val rawWav = File(context.cacheDir, "tts_raw_${System.currentTimeMillis()}.wav")
    var ttsEngine: TextToSpeech? = null
    ttsEngine = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            try {
                ttsEngine?.language = Locale("id", "ID")
                ttsEngine?.setPitch(if (isMale) 0.85f else 1.04f)
                ttsEngine?.setSpeechRate(if (isMale) 0.94f else 1.0f)

                val uttId = "newscast_${System.currentTimeMillis()}"
                ttsEngine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        try { ttsEngine?.shutdown() } catch (_: Exception) {}
                        if (cont.isActive) {
                            if (isMale) {
                                try {
                                    val baritoneWav = File(context.cacheDir, "tts_baritone_${System.currentTimeMillis()}.wav")
                                    convertToDeepBaritoneMaleWav(rawWav, baritoneWav, 0.82)
                                    cont.resume(baritoneWav)
                                } catch (_: Exception) {
                                    cont.resume(rawWav)
                                }
                            } else {
                                cont.resume(rawWav)
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        try { ttsEngine?.shutdown() } catch (_: Exception) {}
                        if (cont.isActive) cont.resumeWithException(RuntimeException("TTS Offline gagal"))
                    }
                })
                ttsEngine?.synthesizeToFile(text, null, rawWav, uttId)
            } catch (e: Exception) {
                try { ttsEngine?.shutdown() } catch (_: Exception) {}
                if (cont.isActive) cont.resumeWithException(e)
            }
        } else {
            if (cont.isActive) cont.resumeWithException(RuntimeException("Mesin TTS HP tidak tersedia"))
        }
    }
}

private fun convertToDeepBaritoneMaleWav(inputWav: File, outputWav: File, pitchFactor: Double) {
    val bytes = inputWav.readBytes()
    if (bytes.size <= 44) {
        inputWav.copyTo(outputWav, overwrite = true)
        return
    }
    var dataOffset = 12
    var dataSize = 0
    var sampleRate = 22050
    var channels = 1

    while (dataOffset + 8 <= bytes.size) {
        val chunkId = String(bytes, dataOffset, 4, Charsets.US_ASCII)
        val chunkSize = ByteBuffer.wrap(bytes, dataOffset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (chunkId == "fmt " && dataOffset + 24 <= bytes.size) {
            channels = ByteBuffer.wrap(bytes, dataOffset + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt().coerceAtLeast(1)
            sampleRate = ByteBuffer.wrap(bytes, dataOffset + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(8000)
        } else if (chunkId == "data") {
            dataOffset += 8
            dataSize = chunkSize.coerceAtMost(bytes.size - dataOffset)
            break
        }
        dataOffset += 8 + chunkSize
    }

    if (dataSize <= 0) {
        inputWav.copyTo(outputWav, overwrite = true)
        return
    }

    val totalInSamples = dataSize / 2
    val inShorts = ShortArray(totalInSamples)
    ByteBuffer.wrap(bytes, dataOffset, totalInSamples * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(inShorts)

    val outSamples = (totalInSamples / pitchFactor).toInt().coerceAtLeast(1)
    val outPcm = ByteArray(outSamples * 2)
    val outBuf = ByteBuffer.wrap(outPcm).order(ByteOrder.LITTLE_ENDIAN)

    for (i in 0 until outSamples) {
        val srcPos = i * pitchFactor
        val idx0 = srcPos.toInt().coerceIn(0, totalInSamples - 1)
        val idx1 = (idx0 + 1).coerceIn(0, totalInSamples - 1)
        val frac = srcPos - idx0
        val sample = (inShorts[idx0] * (1.0 - frac) + inShorts[idx1] * frac).toInt().coerceIn(-32768, 32767)
        outBuf.putShort(sample.toShort())
    }

    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(36 + outPcm.size)
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1)
        putShort(channels.toShort())
        putInt(sampleRate)
        putInt(sampleRate * channels * 2)
        putShort((channels * 2).toShort())
        putShort(16)
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(outPcm.size)
    }.array()

    FileOutputStream(outputWav).use { fos ->
        fos.write(header)
        fos.write(outPcm)
    }
}

fun getAudioDurationMs(audioFile: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(audioFile.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 15_000L
    } catch (_: Exception) {
        15_000L
    } finally {
        try { retriever.release() } catch (_: Exception) {}
    }
}

// =========================================================================
// 4. CEK RESOLUSI HARDWARE MAKSIMAL (ANTI ERROR NO_MEMORY PADA 4K)
// =========================================================================
fun resolveBestHardwareResolution(request4K: Boolean): Triple<Int, Int, String> {
    if (!request4K) return Triple(1080, 1920, "1080p")

    val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    val candidates = listOf(
        Triple(2160, 3840, "4K"),
        Triple(1440, 2560, "2K-QHD"),
        Triple(1080, 1920, "1080p-HQ")
    )
    val mimes = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)

    for ((w, h, label) in candidates) {
        for (mime in mimes) {
            val supported = codecList.codecInfos.any { info ->
                if (!info.isEncoder) return@any false
                try {
                    val caps = info.getCapabilitiesForType(mime)
                    val vCaps = caps.videoCapabilities ?: return@any false
                    vCaps.isSizeSupported(w, h)
                } catch (_: Exception) {
                    false
                }
            }
            if (supported) {
                return Triple(w, h, label)
            }
        }
    }
    return Triple(1080, 1920, "1080p")
}

// =========================================================================
// 5. GENERATOR SLIDE HD/4K + SUBTITLE UTUH PER KATA
// =========================================================================
suspend fun prepareSlideBitmaps(
    context: Context,
    uris: List<Uri>,
    headline: String,
    script: String,
    width: Int,
    height: Int,
    onProgress: (Float) -> Unit
): List<Bitmap> = withContext(Dispatchers.IO) {
    val scale = width / 1080f
    val words = script.split(Regex("\\s+")).filter { it.isNotBlank() }
    val chunks = words.chunked(6).map { it.joinToString(" ") }
    val slideCount = uris.size.coerceAtLeast(1)

    val outList = ArrayList<Bitmap>(slideCount)
    for (idx in 0 until slideCount) {
        val uri = uris[idx]
        val srcBitmap = decodeSampledBitmapFromUri(context, uri, width, height)
        val slideBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(slideBmp)
        canvas.drawColor(Color.parseColor("#09090B"))

        if (srcBitmap != null) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 85 }
            val imgRatio = srcBitmap.width.toFloat() / srcBitmap.height.toFloat()
            val targetRatio = width.toFloat() / height.toFloat()
            val bgRect = if (imgRatio > targetRatio) {
                val bgW = height * imgRatio
                RectF((width - bgW) / 2f, 0f, (width + bgW) / 2f, height.toFloat())
            } else {
                val bgH = width / imgRatio
                RectF(0f, (height - bgH) / 2f, width.toFloat(), (height + bgH) / 2f)
            }
            canvas.drawBitmap(srcBitmap, null, bgRect, bgPaint)

            val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val fgRect = if (imgRatio > targetRatio) {
                val fgH = width / imgRatio
                val top = (height - fgH) / 2f - (40f * scale)
                RectF(0f, top, width.toFloat(), top + fgH)
            } else {
                val fgH = height * 0.66f
                val fgW = fgH * imgRatio
                val left = (width - fgW) / 2f
                val top = (height - fgH) / 2f - (40f * scale)
                RectF(left, top, left + fgW, top + fgH)
            }
            canvas.drawBitmap(srcBitmap, null, fgRect, fgPaint)
            srcBitmap.recycle()
        }

        val gradPaint = Paint().apply {
            shader = LinearGradient(
                0f, height * 0.56f, 0f, height.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb(215, 0, 0, 0), Color.argb(248, 0, 0, 0)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, height * 0.56f, width.toFloat(), height.toFloat(), gradPaint)

        val padX = 56f * scale
        val topY = 120f * scale
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E11D48") }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val badgeText = "NEWS FLASH"
        val badgeW = badgeTextPaint.measureText(badgeText) + (40f * scale)
        canvas.drawRoundRect(RectF(padX, topY, padX + badgeW, topY + (56f * scale)), 14f * scale, 14f * scale, badgePaint)
        canvas.drawText(badgeText, padX + (20f * scale), topY + (40f * scale), badgeTextPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 46f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(6f * scale, 2f * scale, 2f * scale, Color.BLACK)
        }
        val titleLines = wrapTextLines(titlePaint, headline.uppercase(Locale.getDefault()), width - padX * 2)
        titleLines.take(2).forEachIndexed { lineIdx, line ->
            canvas.drawText(line, padX, topY + (115f * scale) + (lineIdx * 58f * scale), titlePaint)
        }

        val subIndex = ((idx.toFloat() / slideCount.toFloat()) * chunks.size.coerceAtLeast(1)).toInt()
            .coerceIn(0, (chunks.size - 1).coerceAtLeast(0))
        val activeSub = chunks.getOrElse(subIndex) { "" }
        if (activeSub.isNotBlank()) {
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 46f * scale
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subLines = wrapTextLines(subPaint, activeSub, width - (140f * scale))
            val lineH = 62f * scale
            val boxH = (subLines.size * lineH) + (44f * scale)
            val boxTop = height - (210f * scale) - boxH

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 12, 12, 16) }
            canvas.drawRoundRect(
                RectF(48f * scale, boxTop, width - (48f * scale), boxTop + boxH),
                24f * scale,
                24f * scale,
                boxPaint
            )

            subLines.forEachIndexed { lIdx, line ->
                canvas.drawText(line, width / 2f, boxTop + (56f * scale) + (lIdx * lineH), subPaint)
            }
        }

        outList.add(slideBmp)
        onProgress((idx + 1).toFloat() / slideCount.toFloat())
    }
    outList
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

fun decodeSampledBitmapFromUri(context: Context, uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? {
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
        val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    } catch (_: Exception) {
        null
    }
}

// =========================================================================
// 6. ULTRA-FAST GPU HARDWARE ENCODER (OPENGL ES + MEDIACODEC SURFACE)
// =========================================================================
suspend fun renderUltraFastOpenGLMediaCodec(
    slideBitmaps: List<Bitmap>,
    audioFile: File,
    totalDurationMs: Long,
    outputFile: File,
    width: Int = 1080,
    height: Int = 1920,
    onProgress: (Float) -> Unit
) = withContext(Dispatchers.Default) {
    val fps = 24
    val totalFrames = ((totalDurationMs / 1000.0) * fps).toInt().coerceAtLeast(24)
    val bitrate = when {
        width >= 2160 -> 18_000_000
        width >= 1440 -> 12_000_000
        else -> 6_500_000
    }

    val preferredMimes = if (width > 1080) {
        listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)
    } else {
        listOf(MediaFormat.MIMETYPE_VIDEO_AVC)
    }

    var encoder: MediaCodec? = null
    var inputSurface: Surface? = null
    var activeMime = MediaFormat.MIMETYPE_VIDEO_AVC

    for (mime in preferredMimes) {
        try {
            val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val candidateEncoder = MediaCodec.createEncoderByType(mime)
            candidateEncoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = candidateEncoder.createInputSurface()
            candidateEncoder.start()
            encoder = candidateEncoder
            activeMime = mime
            break
        } catch (e: Exception) {
            Log.w("NewsCastAI", "Codec $mime gagal pada ${width}x${height}: ${e.message}")
        }
    }

    val videoEncoder = encoder ?: throw RuntimeException("Encoder GPU tidak mendukung resolusi ${width}x${height} ($activeMime)")
    val eglSurfaceHelper = EglSurfaceHelper(inputSurface!!, width, height)
    eglSurfaceHelper.makeCurrent()

    val textureIds = IntArray(slideBitmaps.size)
    GLES20.glGenTextures(slideBitmaps.size, textureIds, 0)
    slideBitmaps.forEachIndexed { idx, bmp ->
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureIds[idx])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
    }

    val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var videoTrackIndex = -1
    var muxerStarted = false
    val bufferInfo = MediaCodec.BufferInfo()

    fun drainEncoder(endOfStream: Boolean) {
        if (endOfStream) {
            videoEncoder.signalEndOfInputStream()
        }
        while (true) {
            val outIndex = videoEncoder.dequeueOutputBuffer(bufferInfo, 10_000)
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    videoTrackIndex = muxer.addTrack(videoEncoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
            } else if (outIndex >= 0) {
                val encodedData = videoEncoder.getOutputBuffer(outIndex)
                if (encodedData != null && bufferInfo.size > 0 && muxerStarted) {
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                    }
                }
                videoEncoder.releaseOutputBuffer(outIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
    }

    val framesPerSlide = (totalFrames.toFloat() / slideBitmaps.size.coerceAtLeast(1)).coerceAtLeast(1f)
    for (frameIdx in 0 until totalFrames) {
        val slideIdx = (frameIdx / framesPerSlide).toInt().coerceIn(0, slideBitmaps.size - 1)
        val slideProgress = ((frameIdx % framesPerSlide) / framesPerSlide).coerceIn(0f, 1f)
        val zoom = 1.0f + (slideProgress * 0.08f)

        eglSurfaceHelper.drawTexturedQuad(textureIds[slideIdx], zoom)
        val ptsNs = (frameIdx * 1_000_000_000L) / fps
        eglSurfaceHelper.setPresentationTime(ptsNs)
        eglSurfaceHelper.swapBuffers()

        drainEncoder(false)

        if (frameIdx % 12 == 0) {
            onProgress((frameIdx.toFloat() / totalFrames.toFloat()) * 0.85f)
        }
    }

    drainEncoder(true)
    GLES20.glDeleteTextures(textureIds.size, textureIds, 0)
    try { videoEncoder.stop() } catch (_: Exception) {}
    try { videoEncoder.release() } catch (_: Exception) {}
    eglSurfaceHelper.release()

    if (muxerStarted) {
        try { muxer.stop() } catch (_: Exception) {}
    }
    try { muxer.release() } catch (_: Exception) {}

    onProgress(0.90f)
    Log.d("NewsCastRender", "Video encoding selesai (90%), memulai muxing audio: ${audioFile.name} (${audioFile.length()} bytes)")
    val videoOnlyFile = File(outputFile.parentFile, "vonly_${outputFile.name}")
    outputFile.copyTo(videoOnlyFile, overwrite = true)
    onProgress(0.92f)
    muxVideoAndAudioToMp4(videoOnlyFile, audioFile, outputFile) { subStep ->
        onProgress(subStep)
    }
    videoOnlyFile.delete()
    Log.d("NewsCastRender", "Muxing audio + video selesai (100%)")
    onProgress(1.0f)
}

fun muxVideoAndAudioToMp4(
    videoMp4: File,
    audioFile: File,
    finalMp4: File,
    onStep: (Float) -> Unit = {}
) {
    Log.d("NewsCastRender", "muxVideoAndAudioToMp4 mulai")
    onStep(0.93f)
    val aacTemp = File(finalMp4.parentFile, "audio_${System.currentTimeMillis()}.m4a")
    val hasValidAudio = try {
        encodeAudioTrackAAC(audioFile, aacTemp)
        aacTemp.exists() && aacTemp.length() > 256L
    } catch (e: Throwable) {
        Log.e("NewsCastRender", "encodeAudioTrackAAC error: ${e.message}", e)
        false
    }

    onStep(0.96f)
    val vExtractor = MediaExtractor().apply { setDataSource(videoMp4.absolutePath) }
    val aExtractor = if (hasValidAudio) MediaExtractor().apply { setDataSource(aacTemp.absolutePath) } else null
    val muxer = MediaMuxer(finalMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

    var vTrack = -1
    var maxVDurationUs = 15_000_000L
    for (i in 0 until vExtractor.trackCount) {
        val fmt = vExtractor.getTrackFormat(i)
        if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
            vExtractor.selectTrack(i)
            vTrack = muxer.addTrack(fmt)
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                maxVDurationUs = fmt.getLong(MediaFormat.KEY_DURATION)
            }
            break
        }
    }

    var aTrack = -1
    if (aExtractor != null) {
        for (i in 0 until aExtractor.trackCount) {
            val fmt = aExtractor.getTrackFormat(i)
            if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                aExtractor.selectTrack(i)
                aTrack = muxer.addTrack(fmt)
                break
            }
        }
    }

    muxer.start()
    val buf = ByteBuffer.allocate(512 * 1024)
    val info = MediaCodec.BufferInfo()

    if (vTrack >= 0) {
        while (true) {
            val size = vExtractor.readSampleData(buf, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = vExtractor.sampleTime
            info.flags = vExtractor.sampleFlags
            muxer.writeSampleData(vTrack, buf, info)
            vExtractor.advance()
        }
    }

    if (aTrack >= 0 && aExtractor != null) {
        while (true) {
            val size = aExtractor.readSampleData(buf, 0)
            if (size < 0) break
            val pts = aExtractor.sampleTime
            if (pts > maxVDurationUs) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = pts
            info.flags = aExtractor.sampleFlags
            muxer.writeSampleData(aTrack, buf, info)
            aExtractor.advance()
        }
    }

    try { muxer.stop() } catch (_: Exception) {}
    try { muxer.release() } catch (_: Exception) {}
    try { vExtractor.release() } catch (_: Exception) {}
    try { aExtractor?.release() } catch (_: Exception) {}
    if (aacTemp.exists()) aacTemp.delete()
    onStep(0.99f)
    Log.d("NewsCastRender", "muxVideoAndAudioToMp4 selesai")
}

private data class WavPcmData(
    val pcmBytes: ByteArray,
    val sampleRate: Int,
    val channels: Int
)

private fun tryReadWavDirectly(file: File): WavPcmData? {
    if (!file.exists() || file.length() <= 44L) return null
    val bytes = file.readBytes()
    if (bytes.size <= 44) return null
    val riff = String(bytes, 0, 4, Charsets.US_ASCII)
    val wave = String(bytes, 8, 4, Charsets.US_ASCII)
    if (riff != "RIFF" || wave != "WAVE") return null

    var offset = 12
    var sampleRate = 22050
    var channels = 1
    var dataStart = -1
    var dataLen = 0

    while (offset + 8 <= bytes.size) {
        val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
        val chunkSize = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (chunkId == "fmt " && offset + 24 <= bytes.size) {
            channels = ByteBuffer.wrap(bytes, offset + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt().coerceIn(1, 2)
            sampleRate = ByteBuffer.wrap(bytes, offset + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(8000, 48000)
        } else if (chunkId == "data") {
            dataStart = offset + 8
            dataLen = chunkSize.coerceAtMost(bytes.size - dataStart)
            break
        }
        if (chunkSize < 0) break
        offset += 8 + chunkSize
    }

    if (dataStart < 0 || dataLen <= 0) return null
    val pcm = bytes.copyOfRange(dataStart, dataStart + dataLen)
    return WavPcmData(pcm, sampleRate, channels)
}

private fun encodeRawPcmToM4a(pcmData: WavPcmData, outputM4a: File) {
    val safeSr = if (pcmData.sampleRate in listOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)) {
        pcmData.sampleRate
    } else {
        44100
    }
    val safeCh = pcmData.channels.coerceIn(1, 2)
    val outFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, safeSr, safeCh).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
    }

    val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    enc.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    enc.start()

    val muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var muxerTrack = -1
    var muxerStarted = false
    val encInfo = MediaCodec.BufferInfo()

    var pcmOffset = 0
    val totalBytes = pcmData.pcmBytes.size
    val bytesPerSampleFrame = 2 * safeCh
    var totalSamplesFed = 0L
    var eosQueued = false
    val startMs = System.currentTimeMillis()

    while (true) {
        if (System.currentTimeMillis() - startMs > 8_000L) {
            Log.w("NewsCastRender", "Timeout encodeRawPcmToM4a 8 detik")
            break
        }

        if (!eosQueued) {
            val inIdx = enc.dequeueInputBuffer(5_000)
            if (inIdx >= 0) {
                val inBuf = enc.getInputBuffer(inIdx)!!
                inBuf.clear()
                if (pcmOffset < totalBytes) {
                    val toCopy = minOf(totalBytes - pcmOffset, inBuf.remaining())
                    inBuf.put(pcmData.pcmBytes, pcmOffset, toCopy)
                    val ptsUs = (totalSamplesFed * 1_000_000L) / safeSr
                    totalSamplesFed += (toCopy / bytesPerSampleFrame).coerceAtLeast(1)
                    pcmOffset += toCopy
                    enc.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
                } else {
                    val finalPtsUs = (totalSamplesFed * 1_000_000L) / safeSr
                    enc.queueInputBuffer(inIdx, 0, 0, finalPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                }
            }
        }

        val outIdx = enc.dequeueOutputBuffer(encInfo, 5_000)
        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            if (!muxerStarted) {
                muxerTrack = muxer.addTrack(enc.outputFormat)
                muxer.start()
                muxerStarted = true
            }
        } else if (outIdx >= 0) {
            val outBuf = enc.getOutputBuffer(outIdx)
            if (outBuf != null && encInfo.size > 0 && muxerStarted) {
                if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    outBuf.position(encInfo.offset)
                    outBuf.limit(encInfo.offset + encInfo.size)
                    muxer.writeSampleData(muxerTrack, outBuf, encInfo)
                }
            }
            enc.releaseOutputBuffer(outIdx, false)
            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                break
            }
        }
    }

    try { enc.stop() } catch (_: Exception) {}
    try { enc.release() } catch (_: Exception) {}
    if (muxerStarted) {
        try { muxer.stop() } catch (_: Exception) {}
    }
    try { muxer.release() } catch (_: Exception) {}
}

fun encodeAudioTrackAAC(inputAudio: File, outputM4a: File) {
    Log.d("NewsCastRender", "encodeAudioTrackAAC mulai: ${inputAudio.absolutePath}")
    // Jalur cepat tanpa decoder untuk file WAV PCM (Sherpa-ONNX / TTS Offline) -> anti-stuck 92%!
    val directWav = tryReadWavDirectly(inputAudio)
    if (directWav != null) {
        Log.d("NewsCastRender", "Membaca WAV PCM langsung: sr=${directWav.sampleRate}, ch=${directWav.channels}, bytes=${directWav.pcmBytes.size}")
        encodeRawPcmToM4a(directWav, outputM4a)
        return
    }

    val extractor = MediaExtractor().apply { setDataSource(inputAudio.absolutePath) }
    var trackIdx = -1
    var inFormat: MediaFormat? = null
    for (i in 0 until extractor.trackCount) {
        val fmt = extractor.getTrackFormat(i)
        if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
            trackIdx = i
            inFormat = fmt
            extractor.selectTrack(i)
            break
        }
    }
    if (trackIdx < 0 || inFormat == null) {
        extractor.release()
        return
    }

    val inMime = inFormat.getString(MediaFormat.KEY_MIME)!!
    val decoder = MediaCodec.createDecoderByType(inMime)
    decoder.configure(inFormat, null, null, 0)
    decoder.start()

    var actualSampleRate = if (inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 22050
    var actualChannels = if (inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1

    var encoder: MediaCodec? = null
    val muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var muxerTrack = -1
    var muxerStarted = false

    fun ensureEncoderStarted(sr: Int, ch: Int): MediaCodec {
        encoder?.let { return it }
        // Pastikan sample rate standar yang didukung semua hardware AAC encoder Android
        val safeSr = if (sr in listOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)) sr else 44100
        val safeCh = ch.coerceIn(1, 2)
        Log.d("NewsCastRender", "Memulai AAC encoder: sr=$safeSr, ch=$safeCh")
        val outFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, safeSr, safeCh).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        encoder = enc
        return enc
    }

    val decInfo = MediaCodec.BufferInfo()
    val encInfo = MediaCodec.BufferInfo()
    var inputDone = false
    var decoderDone = false
    var encoderEosQueued = false
    var encoderDone = false
    var totalSamplesFed = 0L
    var emptyPollCount = 0
    val startLoopMs = System.currentTimeMillis()

    while (!encoderDone) {
        // Pengaman anti-macet maksimal 12 detik untuk encoding audio
        if (System.currentTimeMillis() - startLoopMs > 12_000L) {
            Log.w("NewsCastRender", "Timeout encoding audio AAC setelah 12 detik, keluar loop dengan aman")
            break
        }

        if (!inputDone) {
            val inBufIdx = decoder.dequeueInputBuffer(5_000)
            if (inBufIdx >= 0) {
                val inBuf = decoder.getInputBuffer(inBufIdx)!!
                val sampleSize = extractor.readSampleData(inBuf, 0)
                if (sampleSize < 0) {
                    decoder.queueInputBuffer(inBufIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(inBufIdx, 0, sampleSize, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
        }

        if (!decoderDone) {
            val outBufIdx = decoder.dequeueOutputBuffer(decInfo, 5_000)
            if (outBufIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val newFmt = decoder.outputFormat
                if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    actualSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
                if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    actualChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
                ensureEncoderStarted(actualSampleRate, actualChannels)
            } else if (outBufIdx >= 0) {
                val enc = ensureEncoderStarted(actualSampleRate, actualChannels)
                val decOutBuf = decoder.getOutputBuffer(outBufIdx)
                val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                if (decOutBuf != null && decInfo.size > 0) {
                    decOutBuf.position(decInfo.offset)
                    decOutBuf.limit(decInfo.offset + decInfo.size)
                    var feedRetry = 0
                    while (decOutBuf.hasRemaining() && feedRetry < 200) {
                        val encInIdx = enc.dequeueInputBuffer(5_000)
                        if (encInIdx >= 0) {
                            val encInBuf = enc.getInputBuffer(encInIdx)!!
                            encInBuf.clear()
                            val toCopy = minOf(decOutBuf.remaining(), encInBuf.remaining())
                            val slice = ByteArray(toCopy)
                            decOutBuf.get(slice)
                            encInBuf.put(slice)
                            val ptsUs = (totalSamplesFed * 1_000_000L) / actualSampleRate.coerceAtLeast(8000)
                            totalSamplesFed += (toCopy / (2 * actualChannels.coerceIn(1, 2))).coerceAtLeast(1)
                            enc.queueInputBuffer(encInIdx, 0, toCopy, ptsUs, 0)
                            feedRetry = 0
                        } else {
                            feedRetry++
                            // Drain output encoder supaya input buffer tidak penuh
                            val drainIdx = enc.dequeueOutputBuffer(encInfo, 2_000)
                            if (drainIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !muxerStarted) {
                                muxerTrack = muxer.addTrack(enc.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            } else if (drainIdx >= 0) {
                                val outBuf = enc.getOutputBuffer(drainIdx)
                                if (outBuf != null && encInfo.size > 0 && muxerStarted && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                    outBuf.position(encInfo.offset)
                                    outBuf.limit(encInfo.offset + encInfo.size)
                                    muxer.writeSampleData(muxerTrack, outBuf, encInfo)
                                }
                                enc.releaseOutputBuffer(drainIdx, false)
                            }
                        }
                    }
                }
                decoder.releaseOutputBuffer(outBufIdx, false)
                if (isEos) {
                    decoderDone = true
                }
            }
        }

        val enc = encoder
        if (decoderDone && enc != null && !encoderEosQueued) {
            val encInIdx = enc.dequeueInputBuffer(5_000)
            if (encInIdx >= 0) {
                val finalPtsUs = (totalSamplesFed * 1_000_000L) / actualSampleRate.coerceAtLeast(8000)
                enc.queueInputBuffer(encInIdx, 0, 0, finalPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                encoderEosQueued = true
                Log.d("NewsCastRender", "EOS dikirim ke AAC encoder pada pts=$finalPtsUs us")
            }
        }

        if (enc != null) {
            val encOutIdx = enc.dequeueOutputBuffer(encInfo, 5_000)
            if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    muxerTrack = muxer.addTrack(enc.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                emptyPollCount = 0
            } else if (encOutIdx >= 0) {
                val outBuf = enc.getOutputBuffer(encOutIdx)
                if (outBuf != null && encInfo.size > 0 && muxerStarted) {
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        outBuf.position(encInfo.offset)
                        outBuf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(muxerTrack, outBuf, encInfo)
                    }
                }
                enc.releaseOutputBuffer(encOutIdx, false)
                emptyPollCount = 0
                if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    encoderDone = true
                }
            } else {
                emptyPollCount++
                if (encoderEosQueued && emptyPollCount > 40) {
                    encoderDone = true
                }
            }
        }
    }

    try { decoder.stop() } catch (_: Exception) {}
    try { decoder.release() } catch (_: Exception) {}
    try { extractor.release() } catch (_: Exception) {}
    try { encoder?.stop() } catch (_: Exception) {}
    try { encoder?.release() } catch (_: Exception) {}
    if (muxerStarted) {
        try { muxer.stop() } catch (_: Exception) {}
    }
    try { muxer.release() } catch (_: Exception) {}
}

// =========================================================================
// 7. HELPER OPENGL ES 2.0 UNTUK RENDER GPU SUPER CEPAT (KEN BURNS ZOOM)
// =========================================================================
class EglSurfaceHelper(
    surface: Surface,
    private val width: Int,
    private val height: Int
) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var programId = 0

    private val vertexData = floatArrayOf(
        -1f, -1f, 0f, 1f,
         1f, -1f, 1f, 1f,
        -1f,  1f, 0f, 0f,
         1f,  1f, 1f, 0f
    )
    private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(vertexData.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(vertexData)
        .apply { position(0) }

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
            0x3142, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, configs.size, numConfigs, 0)

        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfaceAttribs, 0)
    }

    fun makeCurrent() {
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        GLES20.glViewport(0, 0, width, height)
        if (programId == 0) {
            programId = createShaderProgram()
        }
    }

    private fun createShaderProgram(): Int {
        val vsCode = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform float uZoom;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos * uZoom, 0.0, 1.0);
                vTex = aTex;
            }
        """.trimIndent()
        val fsCode = """
            precision mediump float;
            uniform sampler2D uTex;
            varying vec2 vTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """.trimIndent()

        val vs = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER).also {
            GLES20.glShaderSource(it, vsCode)
            GLES20.glCompileShader(it)
        }
        val fs = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER).also {
            GLES20.glShaderSource(it, fsCode)
            GLES20.glCompileShader(it)
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
        }
    }

    fun drawTexturedQuad(textureId: Int, zoom: Float) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(programId)

        val posLoc = GLES20.glGetAttribLocation(programId, "aPos")
        val texLoc = GLES20.glGetAttribLocation(programId, "aTex")
        val zoomLoc = GLES20.glGetUniformLocation(programId, "uZoom")

        GLES20.glUniform1f(zoomLoc, zoom)

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texLoc)
    }

    fun setPresentationTime(nsecs: Long) {
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, nsecs)
    }

    fun swapBuffers() {
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun release() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(eglDisplay)
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
    }
}

// =========================================================================
// 8. PENYIMPAN VIDEO MP4 KE GALERI HP (MEDIASTORE)
// =========================================================================
fun saveVideoToGallery(context: Context, videoFile: File, displayName: String) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/NewsCastAI")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
    }

    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw RuntimeException("Gagal membuat entri MediaStore di Galeri")

    resolver.openOutputStream(uri)?.use { out ->
        videoFile.inputStream().use { input ->
            input.copyTo(out)
        }
    } ?: throw RuntimeException("Gagal menulis file video ke Galeri")

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
}

// =========================================================================
// 9. TAB 2: OVERLAY 4 LAYER (MEDIA3 TRANSFORMER)
// =========================================================================
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun OverlayMixerScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var baseVideoUri by remember { mutableStateOf<Uri?>(null) }
    var layerUris by remember { mutableStateOf<List<Uri?>>(listOf(null, null, null)) }
    var isRendering by remember { mutableStateOf(false) }
    var progressRatio by remember { mutableFloatStateOf(0f) }
    var statusMsg by remember { mutableStateOf("Pilih 1 video dasar & hingga 3 gambar/logo overlay.") }

    val baseVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) baseVideoUri = uri
    }

    var activeLayerSlot by remember { mutableIntStateOf(0) }
    val overlayImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val updated = layerUris.toMutableList()
            updated[activeLayerSlot] = uri
            layerUris = updated
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Mixer Video + 3 Layer Overlay",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        OutlinedButton(
            onClick = {
                baseVideoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (baseVideoUri != null) "Video Dasar: Terpilih ✓" else "1. Pilih Video Dasar (MP4)")
        }

        layerUris.forEachIndexed { idx, uri ->
            OutlinedButton(
                onClick = {
                    activeLayerSlot = idx
                    overlayImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Layer Overlay ${idx + 2}: ${if (uri != null) "Gambar Terpilih ✓" else "Pilih Gambar/Logo"}")
            }
        }

        Button(
            onClick = {
                val videoUri = baseVideoUri
                if (videoUri == null) {
                    Toast.makeText(context, "Pilih video dasar terlebih dahulu!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isRendering = true
                    progressRatio = 0.05f
                    statusMsg = "Menyiapkan komposisi 4 layer..."
                    try {
                        val outFile = File(context.cacheDir, "overlay4_${System.currentTimeMillis()}.mp4")
                        exportFourLayerVideo(
                            context = context,
                            baseVideoUri = videoUri,
                            overlayImageUris = layerUris.filterNotNull(),
                            outputFile = outFile,
                            onProgress = { p ->
                                progressRatio = p
                                statusMsg = "Merender Overlay (${(p * 100).toInt()}%)..."
                            }
                        )
                        saveVideoToGallery(context, outFile, "NewsCast_Overlay_${System.currentTimeMillis()}.mp4")
                        progressRatio = 1f
                        statusMsg = "Selesai! Video 4 Layer tersimpan di Galeri."
                        Toast.makeText(context, "Render Overlay Selesai!", Toast.LENGTH_LONG).show()
                    } catch (e: Throwable) {
                        statusMsg = "Gagal render overlay: ${e.message}"
                    } finally {
                        isRendering = false
                    }
                }
            },
            enabled = !isRendering,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Render & Simpan Video 4 Layer")
        }

        if (isRendering || progressRatio > 0f) {
            LinearProgressIndicator(
                progress = { progressRatio },
                modifier = Modifier.fillMaxWidth().height(8.dp)
            )
        }

        Text(statusMsg, style = MaterialTheme.typography.bodyMedium)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
suspend fun exportFourLayerVideo(
    context: Context,
    baseVideoUri: Uri,
    overlayImageUris: List<Uri>,
    outputFile: File,
    onProgress: (Float) -> Unit
) = suspendCancellableCoroutine { cont ->
    val mainHandler = Handler(Looper.getMainLooper())
    mainHandler.post {
        try {
            val overlays = ImmutableList.builder<TextureOverlay>()
            overlayImageUris.forEachIndexed { idx, imgUri ->
                val bmp = decodeSampledBitmapFromUri(context, imgUri, 540, 540)
                if (bmp != null) {
                    val overlaySettings = androidx.media3.effect.OverlaySettings.Builder()
                        .setAlphaScale(0.95f)
                        .build()
                    overlays.add(BitmapOverlay.createStaticBitmapOverlay(bmp, overlaySettings))
                }
            }

            val effectsList = mutableListOf<Effect>(
                Presentation.createForWidthAndHeight(1080, 1920, Presentation.LAYOUT_SCALE_TO_FIT)
            )
            val builtOverlays = overlays.build()
            if (builtOverlays.isNotEmpty()) {
                effectsList.add(OverlayEffect(builtOverlays))
            }

            val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(baseVideoUri))
                .setEffects(Effects(emptyList(), effectsList))
                .build()

            val composition = Composition.Builder(
                ImmutableList.of(EditedMediaItemSequence(ImmutableList.of(editedItem)))
            ).build()

            val progressHolder = ProgressHolder()
            var pollRunnable: Runnable? = null

            val transformer = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            transformer.start(composition, outputFile.absolutePath)

            pollRunnable = object : Runnable {
                override fun run() {
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(progressHolder.progress / 100f)
                    }
                    if (cont.isActive) {
                        mainHandler.postDelayed(this, 250L)
                    }
                }
            }
            mainHandler.post(pollRunnable)

            cont.invokeOnCancellation {
                mainHandler.post {
                    pollRunnable.let { mainHandler.removeCallbacks(it) }
                    transformer.cancel()
                }
            }
        } catch (t: Throwable) {
            if (cont.isActive) cont.resumeWithException(t)
        }
    }
}
