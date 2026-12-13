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
// 1. MODEL DATA KARAKTER SUARA (ELEVENLABS + BAWAAN VERSI 15)
// =========================================================================
data class VoiceCharacterOption(
    val id: String,
    val label: String,
    val provider: String,
    val voiceIdOrKey: String
)

fun getBuiltInVoiceOptions(): List<VoiceCharacterOption> = listOf(
    VoiceCharacterOption("BUILTIN_PRIA", "Penyiar Pria (Bariton)", "BUILTIN", "MALE"),
    VoiceCharacterOption("BUILTIN_WANITA", "Penyiar Wanita (Tegas)", "BUILTIN", "FEMALE"),
    VoiceCharacterOption("BUILTIN_CHARON", "AI Charon", "BUILTIN", "AI Charon"),
    VoiceCharacterOption("BUILTIN_KORE", "AI Kore", "BUILTIN", "AI Kore"),
    VoiceCharacterOption("BUILTIN_PUCK", "AI Puck", "BUILTIN", "AI Puck")
)

fun getDefaultElevenLabsPremadeVoices(): List<VoiceCharacterOption> = listOf(
    VoiceCharacterOption("11LABS_nPczCjzI2devNBz1zQrb", "11Labs: Brian (Bariton)", "ELEVENLABS", "nPczCjzI2devNBz1zQrb"),
    VoiceCharacterOption("11LABS_JBFqnCBsd6RMkjVDRZzb", "11Labs: George (Penyiar)", "ELEVENLABS", "JBFqnCBsd6RMkjVDRZzb"),
    VoiceCharacterOption("11LABS_onwK4e9ZLuTAKqWW03F9", "11Labs: Daniel (Berita)", "ELEVENLABS", "onwK4e9ZLuTAKqWW03F9"),
    VoiceCharacterOption("11LABS_EXAVITQu4vr4xnSDxMaL", "11Labs: Sarah (Wanita)", "ELEVENLABS", "EXAVITQu4vr4xnSDxMaL"),
    VoiceCharacterOption("11LABS_Xb7hH8MSUJpSbSDYk0k2", "11Labs: Alice (Jernih)", "ELEVENLABS", "Xb7hH8MSUJpSbSDYk0k2")
)

suspend fun fetchElevenLabsVoices(apiKey: String): List<VoiceCharacterOption> = withContext(Dispatchers.IO) {
    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank()) throw RuntimeException("Masukkan ElevenLabs API Key terlebih dahulu!")

    val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    val req = Request.Builder()
        .url("https://api.elevenlabs.io/v1/voices")
        .header("xi-api-key", cleanKey)
        .get()
        .build()

    val result = mutableListOf<VoiceCharacterOption>()
    client.newCall(req).execute().use { resp ->
        val bodyStr = resp.body?.string() ?: ""
        if (!resp.isSuccessful) {
            if (bodyStr.contains("voices_read", ignoreCase = true)) {
                return@withContext getDefaultElevenLabsPremadeVoices()
            }
            val errMsg = try {
                val detailObj = JSONObject(bodyStr).optJSONObject("detail")
                detailObj?.optString("message")
                    ?: JSONObject(bodyStr).optString("detail")
                    ?: "HTTP ${resp.code}"
            } catch (_: Exception) {
                "HTTP ${resp.code}"
            }
            throw RuntimeException("Gagal memuat suara ElevenLabs: $errMsg")
        }
        val voicesArr = JSONObject(bodyStr).optJSONArray("voices") ?: JSONArray()
        for (i in 0 until voicesArr.length()) {
            val vObj = voicesArr.optJSONObject(i) ?: continue
            val vId = vObj.optString("voice_id", "")
            val vName = vObj.optString("name", "")
            if (vId.isNotBlank() && vName.isNotBlank()) {
                result.add(
                    VoiceCharacterOption(
                        id = "11LABS_$vId",
                        label = "11Labs: $vName",
                        provider = "ELEVENLABS",
                        voiceIdOrKey = vId
                    )
                )
            }
        }
        Unit
    }
    if (result.isEmpty()) return@withContext getDefaultElevenLabsPremadeVoices()
    result
}

suspend fun synthesizeElevenLabsAudio(
    context: Context,
    text: String,
    voiceId: String,
    apiKey: String
): File = withContext(Dispatchers.IO) {
    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank()) {
        throw RuntimeException("ElevenLabs API Key belum diisi!")
    }

    val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    val candidates = listOf(voiceId, "nPczCjzI2devNBz1zQrb", "EXAVITQu4vr4xnSDxMaL").distinct()
    var lastErr = ""

    for (targetVoiceId in candidates) {
        val payload = JSONObject().apply {
            put("text", text)
            put("model_id", "eleven_multilingual_v2")
            put("voice_settings", JSONObject().apply {
                put("stability", 0.52)
                put("similarity_boost", 0.78)
                put("style", 0.15)
                put("use_speaker_boost", true)
            })
        }

        val req = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$targetVoiceId?output_format=mp3_44100_128")
            .header("xi-api-key", cleanKey)
            .header("Accept", "audio/mpeg")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        var outMp3: File? = null
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                lastErr = try {
                    val j = JSONObject(errBody)
                    val dObj = j.optJSONObject("detail")
                    if (dObj != null) {
                        val st = dObj.optString("status", "")
                        val ms = dObj.optString("message", "")
                        listOf(st, ms).filter { it.isNotBlank() }.joinToString(": ")
                    } else {
                        j.optString("detail", "").ifBlank { errBody.take(140) }
                    }
                } catch (_: Exception) {
                    errBody.take(140)
                }.ifBlank { "HTTP ${resp.code}" }
            } else {
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                if (bytes.size >= 512) {
                    val file = File(context.cacheDir, "eleven_${System.currentTimeMillis()}.mp3")
                    FileOutputStream(file).use { it.write(bytes) }
                    outMp3 = file
                } else {
                    lastErr = "Audio ElevenLabs kosong"
                }
            }
            Unit
        }
        if (outMp3 != null) return@withContext outMp3!!
    }
    throw RuntimeException("ElevenLabs TTS gagal: $lastErr")
}

// =========================================================================
// 2. FUNGSI PERANGKUM BERITA AI (GEMINI 2.5 / 3 & CHATGPT GPT-4o)
// =========================================================================
data class NewsSummaryResult(
    val headline: String,
    val script: String,
    val engineInfo: String
)

suspend fun fetchAndSummarizeNewsSmartAi(
    url: String,
    rawApiKey: String,
    preferredEngine: String = "AUTO"
): NewsSummaryResult = withContext(Dispatchers.IO) {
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
    val shortHeadline = cleanFullTitle.split(Regex("\\s+")).take(8).joinToString(" ").ifBlank { "Berita Terkini Hari Ini" }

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
    val trimmedKey = rawApiKey.trim()
    var firstAiError = ""

    if (trimmedKey.isNotBlank()) {
        val fullInstructionAndContent = buildString {
            appendLine("Anda adalah penulis naskah berita singkat (TikTok/Reels/Shorts) profesional.")
            appendLine("Tugas Anda: Baca dan ambil inti utama dari tautan/artikel berita di bawah ini, lalu TULIS ULANG (rangkum) menjadi:")
            appendLine("1. Baris pertama diawali \"JUDUL: \" diikuti judul berita menarik dalam format Title Case (5 hingga 8 kata, maksimal 3 baris saat ditampilkan di kartu).")
            appendLine("2. Baris berikutnya langsung berupa naskah narasi berita utuh sepanjang 28 hingga 35 kata (pas untuk dibacakan selama 15 detik).")
            appendLine("Aturan wajib:")
            appendLine("- Langsung mulai dengan kalimat inti berita (jangan menulis 'Berita ini membahas...', 'Dalam artikel ini...', atau salam pembuka).")
            appendLine("- Jangan sertakan nama penulis, editor, tanggal, jam WIB, atau nama situs media.")
            appendLine("- Gunakan bahasa Indonesia jurnalistik yang mengalir alami, padat fakta, dan enak didengar.")
            appendLine()
            appendLine("URL Berita: $url")
            if (cleanFullTitle.isNotBlank()) appendLine("Judul Halaman: $cleanFullTitle")
            if (extractedBody.isNotBlank()) {
                appendLine("Teks Artikel:")
                appendLine(extractedBody.take(4000))
            } else {
                appendLine("Teks halaman tidak terbaca langsung oleh scraper. Gunakan Google Search untuk mencari dan membaca berita pada URL tersebut lalu rangkum intinya.")
            }
        }

        val useGemini = when (preferredEngine.uppercase()) {
            "GEMINI" -> true
            "CHATGPT" -> false
            else -> !trimmedKey.startsWith("sk-", ignoreCase = true)
        }

        if (useGemini) {
            val geminiModels = listOf(
                "gemini-2.5-flash",
                "gemini-2.5-pro",
                "gemini-2.5-flash-lite",
                "gemini-3-flash-preview",
                "gemini-3-pro-preview"
            )
            for (modelName in geminiModels) {
                try {
                    val payloadWithSearch = JSONObject().apply {
                        put("contents", JSONArray().apply {
                            put(JSONObject().apply {
                                put("parts", JSONArray().apply {
                                    put(JSONObject().apply { put("text", fullInstructionAndContent) })
                                })
                            })
                        })
                        put("tools", JSONArray().apply {
                            put(JSONObject().apply { put("google_search", JSONObject()) })
                        })
                    }

                    val parsed = try {
                        executeGeminiRequest(client, trimmedKey, modelName, payloadWithSearch)
                    } catch (_: Exception) {
                        val payloadPlain = JSONObject().apply {
                            put("contents", JSONArray().apply {
                                put(JSONObject().apply {
                                    put("parts", JSONArray().apply {
                                        put(JSONObject().apply { put("text", fullInstructionAndContent) })
                                    })
                                })
                            })
                        }
                        executeGeminiRequest(client, trimmedKey, modelName, payloadPlain)
                    }

                    if (parsed != null && parsed.second.split(Regex("\\s+")).size >= 15) {
                        return@withContext NewsSummaryResult(
                            headline = parsed.first,
                            script = parsed.second,
                            engineInfo = "Dirangkum Google Gemini ($modelName)"
                        )
                    }
                } catch (e: Exception) {
                    val err = "Gemini($modelName): ${e.message}"
                    if (firstAiError.isBlank()) firstAiError = err
                    Log.e("NewsCastAI", err)
                }
            }
        } else {
            val openAiModels = listOf(
                "gpt-4o-mini",
                "gpt-4.1-mini",
                "gpt-4o",
                "gpt-3.5-turbo"
            )
            for (modelName in openAiModels) {
                try {
                    val payload = JSONObject().apply {
                        put("model", modelName)
                        put("temperature", 0.5)
                        put("messages", JSONArray().apply {
                            put(JSONObject().apply {
                                put("role", "user")
                                put("content", fullInstructionAndContent)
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
                    val err = "ChatGPT($modelName): ${e.message}"
                    if (firstAiError.isBlank()) firstAiError = err
                    Log.e("NewsCastAI", err)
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
        trimmedKey.isBlank() -> "Mode Tanpa API Key AI (Isi API Key Gemini AIzaSy... / ChatGPT sk-...)"
        firstAiError.isNotBlank() -> "Fallback Lokal ($firstAiError)"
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
    apiKey: String,
    modelName: String,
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
        val candidates = JSONObject(bodyStr).optJSONArray("candidates")
        val parts = candidates?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text", "") ?: ""
                if (t.isNotBlank()) sb.append(t).append("\n")
            }
        }
        val content = sb.toString().trim()
        if (content.isNotBlank()) {
            parsedResult = parseHeadlineAndScript(content)
        }
        Unit
    }
    return parsedResult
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

private fun parseHeadlineAndScript(rawText: String): Pair<String, String> {
    val lines = rawText.split("\n").map { it.trim() }.filter { it.isNotBlank() }
    var extractedHeadline = "Berita Terkini Hari Ini"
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
    return Pair(extractedHeadline.ifBlank { "Berita Terkini Hari Ini" }, finalScript)
}

@Composable
fun NewsCastScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("newscast_prefs", Context.MODE_PRIVATE) }

    var chatGptApiKey by remember { mutableStateOf(prefs.getString("chatgpt_api_key", "") ?: "") }
    var aiProviderChoice by remember { mutableStateOf(prefs.getString("ai_provider_choice", "AUTO") ?: "AUTO") }
    var elevenLabsApiKey by remember { mutableStateOf(prefs.getString("elevenlabs_api_key", "") ?: "") }

    val savedElevenVoices = remember {
        val rawJson = prefs.getString("elevenlabs_cached_voices", "[]") ?: "[]"
        val list = mutableListOf<VoiceCharacterOption>()
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    VoiceCharacterOption(
                        id = o.optString("id"),
                        label = o.optString("label"),
                        provider = "ELEVENLABS",
                        voiceIdOrKey = o.optString("voiceIdOrKey")
                    )
                )
            }
        } catch (_: Exception) {
        }
        list
    }

    var elevenVoices by remember { mutableStateOf<List<VoiceCharacterOption>>(savedElevenVoices) }
    val allVoices = remember(elevenVoices) { elevenVoices + getBuiltInVoiceOptions() }

    var newsUrl by remember { mutableStateOf("") }
    var headline by remember { mutableStateOf("Hakim Danish Sudah Siap-siap Ngebut di Moto3 2027") }
    var scriptText by remember { mutableStateOf("") }

    var selectedVoiceId by remember {
        mutableStateOf(
            prefs.getString("selected_voice_v16", allVoices.first().id) ?: allVoices.first().id
        )
    }

    var use4K by remember { mutableStateOf(false) }
    var selectedMediaUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var isProcessing by remember { mutableStateOf(false) }
    var isFetchingVoices by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Siap membuat video berita otomatis.") }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(15)
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedMediaUris = selectedMediaUris + uris
            val vidCount = selectedMediaUris.count { isVideoUri(context, it) }
            val imgCount = selectedMediaUris.size - vidCount
            statusText = "${selectedMediaUris.size} media siap ($imgCount foto, $vidCount video)."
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
            value = chatGptApiKey,
            onValueChange = {
                chatGptApiKey = it
                prefs.edit().putString("chatgpt_api_key", it.trim()).apply()
            },
            label = { Text("API Key AI (Gemini AIzaSy... atau ChatGPT sk-...)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            val aiOptions = listOf(
                "AUTO" to "Auto Deteksi",
                "GEMINI" to "Gemini (2.5 / 3)",
                "CHATGPT" to "ChatGPT (GPT-4o)"
            )
            aiOptions.forEach { (code, label) ->
                FilterChip(
                    selected = aiProviderChoice == code,
                    onClick = {
                        aiProviderChoice = code
                        prefs.edit().putString("ai_provider_choice", code).apply()
                    },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = elevenLabsApiKey,
                onValueChange = {
                    elevenLabsApiKey = it
                    prefs.edit().putString("elevenlabs_api_key", it.trim()).apply()
                },
                label = { Text("ElevenLabs API Key") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            OutlinedButton(
                onClick = {
                    scope.launch {
                        isFetchingVoices = true
                        statusText = "Memuat daftar karakter suara dari akun ElevenLabs..."
                        try {
                            val fetched = fetchElevenLabsVoices(elevenLabsApiKey)
                            elevenVoices = fetched
                            val jsonArr = JSONArray()
                            fetched.forEach { v ->
                                jsonArr.put(JSONObject().apply {
                                    put("id", v.id)
                                    put("label", v.label)
                                    put("voiceIdOrKey", v.voiceIdOrKey)
                                })
                            }
                            prefs.edit().putString("elevenlabs_cached_voices", jsonArr.toString()).apply()
                            if (fetched.isNotEmpty()) {
                                selectedVoiceId = fetched.first().id
                                prefs.edit().putString("selected_voice_v16", selectedVoiceId).apply()
                            }
                            statusText = "Berhasil memuat ${fetched.size} karakter suara ElevenLabs!"
                            Toast.makeText(context, "${fetched.size} suara ElevenLabs siap dipilih!", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            statusText = e.message ?: "Gagal memuat suara ElevenLabs"
                        } finally {
                            isFetchingVoices = false
                        }
                    }
                },
                enabled = !isFetchingVoices && elevenLabsApiKey.isNotBlank()
            ) {
                Text(if (isFetchingVoices) "Memuat..." else "Muat Suara")
            }
        }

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
                    statusText = "[25%] Merangkum berita dengan AI ($aiProviderChoice)..."
                    try {
                        val res = fetchAndSummarizeNewsSmartAi(
                            url = newsUrl.trim(),
                            rawApiKey = chatGptApiKey.trim(),
                            preferredEngine = aiProviderChoice
                        )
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
            label = { Text("Judul Kartu Putih Bawah (Tampilan Viral)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 3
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

        val activeVoice = allVoices.find { it.id == selectedVoiceId } ?: allVoices.first()
        Text(
            "Karakter Suara Pembaca Berita Tetap (Tersimpan Otomatis):",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )

        if (elevenVoices.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                elevenVoices.forEach { voice ->
                    FilterChip(
                        selected = selectedVoiceId == voice.id,
                        onClick = {
                            selectedVoiceId = voice.id
                            prefs.edit().putString("selected_voice_v16", voice.id).apply()
                        },
                        label = { Text(voice.label) }
                    )
                }
            }
        }

        val builtIns = getBuiltInVoiceOptions()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            builtIns.take(2).forEach { voice ->
                FilterChip(
                    selected = selectedVoiceId == voice.id,
                    onClick = {
                        selectedVoiceId = voice.id
                        prefs.edit().putString("selected_voice_v16", voice.id).apply()
                    },
                    label = { Text(voice.label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            builtIns.drop(2).forEach { voice ->
                FilterChip(
                    selected = selectedVoiceId == voice.id,
                    onClick = {
                        selectedVoiceId = voice.id
                        prefs.edit().putString("selected_voice_v16", voice.id).apply()
                    },
                    label = { Text(voice.label) }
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
                    mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                },
                modifier = Modifier.weight(1f)
            ) {
                val vidCount = selectedMediaUris.count { isVideoUri(context, it) }
                val imgCount = selectedMediaUris.size - vidCount
                val labelMedia = if (selectedMediaUris.isEmpty()) {
                    "2. Pilih Foto & Video (0 dipilih)"
                } else {
                    "2. Media: $imgCount Foto + $vidCount Video"
                }
                Text(labelMedia)
            }
            if (selectedMediaUris.isNotEmpty()) {
                OutlinedButton(
                    onClick = { selectedMediaUris = emptyList() }
                ) {
                    Text("Reset")
                }
            }
        }

        val resLabel = if (use4K) "4K" else "1080p"
        Button(
            onClick = {
                if (scriptText.isBlank() || selectedMediaUris.isEmpty()) {
                    Toast.makeText(context, "Isi naskah & pilih minimal 1 foto/video!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isProcessing = true
                    renderProgress = 0.02f
                    val startMs = System.currentTimeMillis()
                    try {
                        statusText = "[5%] Membuat suara (${activeVoice.label})..."
                        val (audioFile, usedVoiceInfo) = resolveVoiceAudioV16(
                            context = context,
                            text = scriptText.trim(),
                            voice = activeVoice,
                            elevenLabsApiKey = elevenLabsApiKey.trim()
                        )
                        renderProgress = 0.22f

                        val audioDurationMs = getAudioDurationMs(audioFile).coerceAtLeast(3000L)
                        val durSec = String.format(Locale.US, "%.1f", audioDurationMs / 1000.0)
                        val (outW, outH, actualLabel) = resolveBestHardwareResolution(use4K)

                        statusText = "[25%] Menyiapkan ${selectedMediaUris.size} segmen foto & video ($actualLabel • $durSec dtk)..."
                        val mediaSegments = prepareMixedMediaSegments(
                            context = context,
                            uris = selectedMediaUris,
                            headline = headline,
                            width = outW,
                            height = outH,
                            onProgress = { ratio ->
                                val pct = 0.25f + (ratio * 0.25f)
                                renderProgress = pct
                                statusText = "[${(pct * 100).toInt()}%] Memuat foto & video (${(ratio * selectedMediaUris.size).toInt()}/${selectedMediaUris.size})..."
                            }
                        )

                        renderProgress = 0.52f
                        statusText = "[52%] Merender Mix Foto+Video GPU $actualLabel ($durSec dtk)..."
                        val tempOut = File(context.cacheDir, "render_${actualLabel}_${System.currentTimeMillis()}.mp4")
                        var finalUsedLabel = actualLabel
                        try {
                            renderMixedMediaOpenGLMediaCodec(
                                segments = mediaSegments,
                                headline = headline,
                                audioFile = audioFile,
                                totalDurationMs = audioDurationMs,
                                outputFile = tempOut,
                                width = outW,
                                height = outH,
                                onProgress = { ratio ->
                                    val pct = 0.52f + (ratio * 0.43f)
                                    renderProgress = pct
                                    statusText = when {
                                        ratio < 0.88f -> "[${(pct * 100).toInt()}%] Merender Mix Foto+Video $actualLabel ($durSec dtk)..."
                                        ratio < 0.94f -> "[${(pct * 100).toInt()}%] Mengonversi audio AAC..."
                                        else -> "[${(pct * 100).toInt()}%] Menggabungkan video & audio MP4..."
                                    }
                                }
                            )
                        } catch (e4k: Throwable) {
                            if (outW > 1080) {
                                finalUsedLabel = "1080p"
                                statusText = "[55%] Hardware 4K tidak merespons, otomatis mengalihkan ke 1080p Full HD..."
                                renderMixedMediaOpenGLMediaCodec(
                                    segments = mediaSegments,
                                    headline = headline,
                                    audioFile = audioFile,
                                    totalDurationMs = audioDurationMs,
                                    outputFile = tempOut,
                                    width = 1080,
                                    height = 1920,
                                    onProgress = { ratio ->
                                        val pct = 0.52f + (ratio * 0.43f)
                                        renderProgress = pct
                                        statusText = when {
                                            ratio < 0.88f -> "[${(pct * 100).toInt()}%] Merender Mix Foto+Video 1080p ($durSec dtk)..."
                                            ratio < 0.94f -> "[${(pct * 100).toInt()}%] Mengonversi audio AAC..."
                                            else -> "[${(pct * 100).toInt()}%] Menggabungkan video & audio MP4..."
                                        }
                                    }
                                )
                            } else {
                                throw e4k
                            }
                        }

                        mediaSegments.forEach { seg ->
                            seg.staticCardBitmap?.let { if (!it.isRecycled) it.recycle() }
                            try { seg.retriever?.release() } catch (_: Exception) {}
                        }

                        renderProgress = 0.97f
                        statusText = "[97%] Menyimpan video MP4 ke Galeri HP..."
                        saveVideoToGallery(context, tempOut, "NewsCast_${finalUsedLabel}_${System.currentTimeMillis()}.mp4")
                        val elapsed = String.format(Locale.US, "%.1f", (System.currentTimeMillis() - startMs) / 1000.0)
                        renderProgress = 1.0f
                        statusText = "[100%] SELESAI ($elapsed dtk)! Suara: $usedVoiceInfo • Tersimpan di Galeri."
                        Toast.makeText(context, "Video $finalUsedLabel selesai ($elapsed dtk)!", Toast.LENGTH_LONG).show()
                    } catch (e: Throwable) {
                        val errName = e.javaClass.simpleName
                        val errMsg = e.message ?: e.cause?.message ?: "Gagal pada tahap muxing/encoder"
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
// 3. RESOLVER AUDIO V16 (ELEVENLABS + NEURAL BARITON/WANITA + FALLBACK TTS)
// =========================================================================
suspend fun resolveVoiceAudioV16(
    context: Context,
    text: String,
    voice: VoiceCharacterOption,
    elevenLabsApiKey: String
): Pair<File, String> = withContext(Dispatchers.IO) {
    if (voice.provider == "ELEVENLABS") {
        val mp3 = synthesizeElevenLabsAudio(context, text, voice.voiceIdOrKey, elevenLabsApiKey)
        return@withContext Pair(mp3, voice.label)
    }

    val isMale = voice.label.contains("Pria", ignoreCase = true) ||
        voice.voiceIdOrKey == "AI Charon" ||
        voice.voiceIdOrKey == "AI Puck"
    val neuralVoice = if (isMale) "id-ID-ArdiNeural" else "id-ID-GadisNeural"
    val rateStr = if (isMale) "-4%" else "+0%"
    val pitchStr = if (isMale) "-6Hz" else "+0Hz"

    try {
        val mp3 = callEdgeNeuralTts(context, text, neuralVoice, rateStr, pitchStr)
        return@withContext Pair(mp3, voice.label)
    } catch (_: Exception) {
        val wav = synthesizeOfflineAndroidTts(context, text, isMale)
        return@withContext Pair(wav, "${voice.label} (TTS Offline)")
    }
}

private fun callEdgeNeuralTts(
    context: Context,
    text: String,
    voiceName: String,
    rate: String,
    pitch: String
): File {
    val cleanText = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    val ssml = """
        <speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='id-ID'>
            <voice name='$voiceName'>
                <prosody rate='$rate' pitch='$pitch'>$cleanText</prosody>
            </voice>
        </speak>
    """.trimIndent()

    val connId = java.util.UUID.randomUUID().toString().replace("-", "")
    val wsUrl = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1?TrustedClientToken=6A5AA1D4EAFF4E9FB37E23D68491D6F4&ConnectionId=$connId"

    val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val request = Request.Builder()
        .url(wsUrl)
        .header("Pragma", "no-cache")
        .header("Cache-Control", "no-cache")
        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0")
        .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
        .build()

    val mp3File = File(context.cacheDir, "tts_neural_${System.currentTimeMillis()}.mp3")
    val outStream = FileOutputStream(mp3File)
    val latch = java.util.concurrent.CountDownLatch(1)
    var wsError: Throwable? = null

    val ws = client.newWebSocket(request, object : okhttp3.WebSocketListener() {
        override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
            val timestamp = java.time.Instant.now().toString()
            val configMsg = "X-Timestamp:$timestamp\r\n" +
                "Content-Type:application/json; charset=utf-8\r\n" +
                "Path:speech.config\r\n\r\n" +
                """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
            webSocket.send(configMsg)

            val reqId = java.util.UUID.randomUUID().toString().replace("-", "")
            val ssmlMsg = "X-RequestId:$reqId\r\n" +
                "Content-Type:application/ssml+xml\r\n" +
                "X-Timestamp:$timestamp\r\n" +
                "Path:ssml\r\n\r\n" +
                ssml
            webSocket.send(ssmlMsg)
        }

        override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
            if (text.contains("Path:turn.end")) {
                webSocket.close(1000, "done")
                latch.countDown()
            }
        }

        override fun onMessage(webSocket: okhttp3.WebSocket, bytes: okio.ByteString) {
            val arr = bytes.toByteArray()
            if (arr.size > 2) {
                val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                val dataOffset = 2 + headerLen
                if (dataOffset < arr.size) {
                    val headerStr = String(arr, 2, headerLen, Charsets.UTF_8)
                    if (headerStr.contains("Path:audio")) {
                        outStream.write(arr, dataOffset, arr.size - dataOffset)
                    }
                }
            }
        }

        override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
            wsError = t
            latch.countDown()
        }
    })

    latch.await(25, TimeUnit.SECONDS)
    outStream.flush()
    outStream.close()
    ws.cancel()

    if (wsError != null || !mp3File.exists() || mp3File.length() < 512) {
        throw RuntimeException("Gagal mengunduh audio Neural: ${wsError?.message}")
    }
    return mp3File
}

private suspend fun synthesizeOfflineAndroidTts(
    context: Context,
    text: String,
    isMale: Boolean
): File = suspendCancellableCoroutine { cont ->
    val wavFile = File(context.cacheDir, "tts_offline_${System.currentTimeMillis()}.wav")
    var ttsEngine: TextToSpeech? = null
    ttsEngine = TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) {
            ttsEngine?.language = Locale("id", "ID")
            ttsEngine?.setPitch(if (isMale) 0.82f else 1.05f)
            ttsEngine?.setSpeechRate(0.96f)
            val utteranceId = "utt_${System.currentTimeMillis()}"
            ttsEngine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    ttsEngine?.shutdown()
                    if (cont.isActive) cont.resume(wavFile)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    ttsEngine?.shutdown()
                    if (cont.isActive) cont.resumeWithException(RuntimeException("TTS Offline HP gagal"))
                }
            })
            ttsEngine?.synthesizeToFile(text, null, wavFile, utteranceId)
        } else {
            ttsEngine?.shutdown()
            if (cont.isActive) cont.resumeWithException(RuntimeException("Engine TTS HP tidak tersedia"))
        }
    }
}

// =========================================================================
// 4. CEK DURASI AUDIO & RESOLUSI HARDWARE GPU TERBAIK
// =========================================================================
fun getAudioDurationMs(audioFile: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(audioFile.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 15000L
    } catch (_: Exception) {
        15000L
    } finally {
        try { retriever.release() } catch (_: Exception) {}
    }
}

fun resolveBestHardwareResolution(request4K: Boolean): Triple<Int, Int, String> {
    if (!request4K) return Triple(1080, 1920, "1080p")
    val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    val supports4K = codecList.codecInfos.any { info ->
        if (!info.isEncoder) return@any false
        info.supportedTypes.any { type ->
            if (type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) || type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true)) {
                val caps = info.getCapabilitiesForType(type).videoCapabilities
                caps != null && caps.isSizeSupported(2160, 3840)
            } else false
        }
    }
    return if (supports4K) {
        Triple(2160, 3840, "4K")
    } else {
        Triple(1080, 1920, "1080p")
    }
}

// =========================================================================
// 5. GENERATOR MIX FOTO + VIDEO & KARTU PUTIH VIRAL + CENTANG HIJAU
// =========================================================================
data class MixedMediaSegment(
    val isVideo: Boolean,
    val staticCardBitmap: Bitmap?,
    val retriever: MediaMetadataRetriever?,
    val videoDurationMs: Long
)

fun isVideoUri(context: Context, uri: Uri): Boolean {
    val mime = try {
        context.contentResolver.getType(uri)
    } catch (_: Exception) {
        null
    }
    if (mime?.startsWith("video/") == true) return true
    val path = uri.toString().lowercase(Locale.US)
    return path.endsWith(".mp4") || path.endsWith(".mov") || path.endsWith(".mkv") || path.endsWith(".webm")
}

fun createViralCardOverlayBitmap(headline: String, width: Int, height: Int): Bitmap {
    val scale = width / 1080f
    val overlayBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(overlayBmp)

    val cleanTitle = headline.trim().ifBlank { "Berita Terkini Hari Ini" }
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F0F12")
        textSize = 54f * scale
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    val cardMarginX = 96f * scale
    val cardWidth = width - (cardMarginX * 2f)
    val maxTextWidth = cardWidth - (96f * scale)
    val titleLines = wrapTextLines(titlePaint, cleanTitle, maxTextWidth).take(4)

    val lineHeight = 72f * scale
    val textBlockHeight = titleLines.size * lineHeight
    val padTopText = 104f * scale
    val padBottomText = 64f * scale
    val cardHeight = padTopText + textBlockHeight + padBottomText

    val cardBottom = height - (165f * scale)
    val cardTop = cardBottom - cardHeight
    val cardCornerRadius = 64f * scale

    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 0, 0, 0)
        maskFilter = BlurMaskFilter(28f * scale, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(
        RectF(cardMarginX, cardTop + (10f * scale), width - cardMarginX, cardBottom + (12f * scale)),
        cardCornerRadius,
        cardCornerRadius,
        shadowPaint
    )

    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    canvas.drawRoundRect(
        RectF(cardMarginX, cardTop, width - cardMarginX, cardBottom),
        cardCornerRadius,
        cardCornerRadius,
        cardPaint
    )

    val firstLineBaseline = cardTop + padTopText + (42f * scale)
    titleLines.forEachIndexed { lineIdx, line ->
        canvas.drawText(
            line,
            width / 2f,
            firstLineBaseline + (lineIdx * lineHeight),
            titlePaint
        )
    }

    val badgeCenterX = width / 2f
    val badgeCenterY = cardTop
    val outerWhiteRadius = 74f * scale
    val darkRingRadius = 65f * scale
    val greenCircleRadius = 60f * scale

    val badgeShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 0, 0, 0)
        maskFilter = BlurMaskFilter(16f * scale, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawCircle(badgeCenterX, badgeCenterY + (6f * scale), outerWhiteRadius, badgeShadowPaint)

    val outerWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    canvas.drawCircle(badgeCenterX, badgeCenterY, outerWhiteRadius, outerWhitePaint)

    val darkRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#18181B")
        style = Paint.Style.FILL
    }
    canvas.drawCircle(badgeCenterX, badgeCenterY, darkRingRadius, darkRingPaint)

    val greenCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            badgeCenterX, badgeCenterY - greenCircleRadius,
            badgeCenterX, badgeCenterY + greenCircleRadius,
            intArrayOf(Color.parseColor("#38B000"), Color.parseColor("#1B7F00")),
            null,
            Shader.TileMode.CLAMP
        )
    }
    canvas.drawCircle(badgeCenterX, badgeCenterY, greenCircleRadius, greenCirclePaint)

    val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 15f * scale
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val checkPath = Path().apply {
        moveTo(badgeCenterX - (25f * scale), badgeCenterY + (2f * scale))
        lineTo(badgeCenterX - (7f * scale), badgeCenterY + (20f * scale))
        lineTo(badgeCenterX + (27f * scale), badgeCenterY - (18f * scale))
    }
    canvas.drawPath(checkPath, checkPaint)

    return overlayBmp
}

fun composeFullBleedFrameWithOverlay(
    srcBitmap: Bitmap?,
    cardOverlayBitmap: Bitmap,
    width: Int,
    height: Int,
    reusableTarget: Bitmap? = null
): Bitmap {
    val outBmp = reusableTarget ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(outBmp)
    canvas.drawColor(Color.parseColor("#0A0A0D"))

    if (srcBitmap != null) {
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val imgRatio = srcBitmap.width.toFloat() / srcBitmap.height.toFloat()
        val targetRatio = width.toFloat() / height.toFloat()
        val dstRect = if (imgRatio > targetRatio) {
            val scaledW = height * imgRatio
            RectF((width - scaledW) / 2f, 0f, (width + scaledW) / 2f, height.toFloat())
        } else {
            val scaledH = width / imgRatio
            val topOffset = ((height - scaledH) * 0.25f)
            RectF(0f, topOffset, width.toFloat(), topOffset + scaledH)
        }
        canvas.drawBitmap(srcBitmap, null, dstRect, imgPaint)
    }

    canvas.drawBitmap(cardOverlayBitmap, 0f, 0f, null)
    return outBmp
}

suspend fun prepareMixedMediaSegments(
    context: Context,
    uris: List<Uri>,
    headline: String,
    width: Int,
    height: Int,
    onProgress: (Float) -> Unit
): List<MixedMediaSegment> = withContext(Dispatchers.IO) {
    val cardOverlay = createViralCardOverlayBitmap(headline, width, height)
    val count = uris.size.coerceAtLeast(1)
    val result = ArrayList<MixedMediaSegment>(count)

    for (idx in 0 until count) {
        val uri = uris[idx]
        if (isVideoUri(context, uri)) {
            val retriever = MediaMetadataRetriever()
            var vidDurMs = 5000L
            try {
                retriever.setDataSource(context, uri)
                vidDurMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.coerceAtLeast(500L) ?: 5000L
            } catch (e: Exception) {
                Log.w("NewsCastAI", "Gagal buka video uri $uri: ${e.message}")
            }
            result.add(
                MixedMediaSegment(
                    isVideo = true,
                    staticCardBitmap = null,
                    retriever = retriever,
                    videoDurationMs = vidDurMs
                )
            )
        } else {
            val srcBmp = decodeSampledBitmapFromUri(context, uri, width, height)
            val composedBmp = composeFullBleedFrameWithOverlay(srcBmp, cardOverlay, width, height)
            srcBmp?.recycle()
            result.add(
                MixedMediaSegment(
                    isVideo = false,
                    staticCardBitmap = composedBmp,
                    retriever = null,
                    videoDurationMs = 0L
                )
            )
        }
        onProgress((idx + 1).toFloat() / count.toFloat())
    }

    cardOverlay.recycle()
    result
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
// 6. ULTRA-FAST GPU HARDWARE ENCODER (MIX FOTO + VIDEO + OPENGL MEDIACODEC)
// =========================================================================
suspend fun renderMixedMediaOpenGLMediaCodec(
    segments: List<MixedMediaSegment>,
    headline: String,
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

    val hasVideoSegments = segments.any { it.isVideo }
    val cardOverlayBitmap = if (hasVideoSegments) createViralCardOverlayBitmap(headline, width, height) else null
    val dynamicVideoComposite = if (hasVideoSegments) Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) else null

    val textureIds = IntArray(segments.size)
    GLES20.glGenTextures(segments.size, textureIds, 0)
    segments.forEachIndexed { idx, seg ->
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureIds[idx])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        if (!seg.isVideo && seg.staticCardBitmap != null) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, seg.staticCardBitmap, 0)
        }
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

    val framesPerSegment = (totalFrames.toFloat() / segments.size.coerceAtLeast(1)).coerceAtLeast(1f)
    for (frameIdx in 0 until totalFrames) {
        val segIdx = (frameIdx / framesPerSegment).toInt().coerceIn(0, segments.size - 1)
        val segLocalFrame = frameIdx - (segIdx * framesPerSegment).toInt()
        val segProgress = ((frameIdx % framesPerSegment) / framesPerSegment).coerceIn(0f, 1f)
        val segment = segments[segIdx]

        val zoom = if (segment.isVideo) {
            1.0f
        } else {
            1.0f + (segProgress * 0.08f)
        }

        if (segment.isVideo && segment.retriever != null && cardOverlayBitmap != null && dynamicVideoComposite != null) {
            val localElapsedMs = ((segLocalFrame * 1000L) / fps) % segment.videoDurationMs.coerceAtLeast(500L)
            val rawVideoFrame = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    segment.retriever.getScaledFrameAtTime(
                        localElapsedMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        width,
                        height
                    )
                } else {
                    segment.retriever.getFrameAtTime(
                        localElapsedMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                }
            } catch (_: Exception) {
                null
            }

            composeFullBleedFrameWithOverlay(
                srcBitmap = rawVideoFrame,
                cardOverlayBitmap = cardOverlayBitmap,
                width = width,
                height = height,
                reusableTarget = dynamicVideoComposite
            )
            rawVideoFrame?.recycle()

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureIds[segIdx])
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, dynamicVideoComposite, 0)
        }

        eglSurfaceHelper.drawTexturedQuad(textureIds[segIdx], zoom)
        val ptsNs = (frameIdx * 1_000_000_000L) / fps
        eglSurfaceHelper.setPresentationTime(ptsNs)
        eglSurfaceHelper.swapBuffers()

        drainEncoder(false)

        if (frameIdx % 12 == 0) {
            onProgress((frameIdx.toFloat() / totalFrames.toFloat()) * 0.85f)
        }
    }

    drainEncoder(true)
    cardOverlayBitmap?.recycle()
    dynamicVideoComposite?.recycle()
    GLES20.glDeleteTextures(textureIds.size, textureIds, 0)
    try { videoEncoder.stop() } catch (_: Exception) {}
    try { videoEncoder.release() } catch (_: Exception) {}
    eglSurfaceHelper.release()

    if (muxerStarted) {
        try { muxer.stop() } catch (_: Exception) {}
    }
    try { muxer.release() } catch (_: Exception) {}

    onProgress(0.90f)
    if (!muxerStarted || !outputFile.exists() || outputFile.length() < 1024L) {
        throw RuntimeException("Encoder GPU ${width}x${height} tidak menghasilkan frame video (0 byte)")
    }
    val videoOnlyFile = File(outputFile.parentFile, "vonly_${outputFile.name}")
    outputFile.copyTo(videoOnlyFile, overwrite = true)
    onProgress(0.92f)
    muxVideoAndAudioToMp4(videoOnlyFile, audioFile, outputFile) { subStep ->
        onProgress(subStep)
    }
    videoOnlyFile.delete()
    onProgress(1.0f)
}

fun muxVideoAndAudioToMp4(
    videoMp4: File,
    audioFile: File,
    finalMp4: File,
    onStep: (Float) -> Unit = {}
) {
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
    val buf = ByteBuffer.allocate(4 * 1024 * 1024)
    val info = MediaCodec.BufferInfo()

    if (vTrack >= 0) {
        while (true) {
            val size = vExtractor.readSampleData(buf, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = vExtractor.sampleTime.coerceAtLeast(0L)
            info.flags = vExtractor.sampleFlags
            muxer.writeSampleData(vTrack, buf, info)
            vExtractor.advance()
        }
    }

    if (aTrack >= 0 && aExtractor != null) {
        var lastAudioPts = -1L
        while (true) {
            val size = aExtractor.readSampleData(buf, 0)
            if (size < 0) break
            val pts = aExtractor.sampleTime.coerceAtLeast(0L)
            if (pts > maxVDurationUs) break
            if (pts >= lastAudioPts) {
                info.offset = 0
                info.size = size
                info.presentationTimeUs = pts
                info.flags = aExtractor.sampleFlags
                muxer.writeSampleData(aTrack, buf, info)
                lastAudioPts = pts
            }
            aExtractor.advance()
        }
    }

    try { muxer.stop() } catch (_: Exception) {}
    try { muxer.release() } catch (_: Exception) {}
    try { vExtractor.release() } catch (_: Exception) {}
    try { aExtractor?.release() } catch (_: Exception) {}
    if (aacTemp.exists()) aacTemp.delete()
    onStep(0.99f)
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
        if (System.currentTimeMillis() - startMs > 8_000L) break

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
            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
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
    val directWav = tryReadWavDirectly(inputAudio)
    if (directWav != null) {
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

    var actualSampleRate = if (inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 24000
    var actualChannels = if (inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1

    var encoder: MediaCodec? = null
    val muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var muxerTrack = -1
    var muxerStarted = false

    fun ensureEncoderStarted(sr: Int, ch: Int): MediaCodec {
        encoder?.let { return it }
        val safeSr = if (sr in listOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)) sr else 44100
        val safeCh = ch.coerceIn(1, 2)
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
        if (System.currentTimeMillis() - startLoopMs > 12_000L) break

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
                if (isEos) decoderDone = true
            }
        }

        val enc = encoder
        if (decoderDone && enc != null && !encoderEosQueued) {
            val encInIdx = enc.dequeueInputBuffer(5_000)
            if (encInIdx >= 0) {
                val finalPtsUs = (totalSamplesFed * 1_000_000L) / actualSampleRate.coerceAtLeast(8000)
                enc.queueInputBuffer(encInIdx, 0, 0, finalPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                encoderEosQueued = true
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
                if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) encoderDone = true
            } else {
                emptyPollCount++
                if (encoderEosQueued && emptyPollCount > 40) encoderDone = true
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
                    pollRunnable?.let { mainHandler.removeCallbacks(it) }
                    transformer.cancel()
                }
            }
        } catch (t: Throwable) {
            if (cont.isActive) cont.resumeWithException(t)
        }
    }
}
