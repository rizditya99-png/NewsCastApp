package com.newscast.ai

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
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
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Html
import android.util.Base64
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
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    NewsCastScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewsCastScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("newscast_prefs", Context.MODE_PRIVATE) }

    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var newsUrl by remember { mutableStateOf("") }
    var headline by remember { mutableStateOf("") }
    var scriptText by remember { mutableStateOf("") }
    var selectedVoice by remember {
        mutableStateOf(prefs.getString("selected_voice", "BeritaPria") ?: "BeritaPria")
    }
    var is4K by remember { mutableStateOf(prefs.getBoolean("render_4k", false)) }
    var selectedImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var statusMessage by remember { mutableStateOf("Siap render cepat GPU (durasi otomatis ikut suara)") }
    var isProcessing by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableFloatStateOf(0f) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedImages = selectedImages + uris
        }
    }

    val wordCount = remember(scriptText) {
        scriptText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "NewsCast AI (GPU Ultra-Fast Render)",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )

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
                    Toast.makeText(context, "Masukkan Link Berita terlebih dahulu!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isProcessing = true
                    renderProgress = 0.2f
                    statusMessage = "Mengambil inti berita dari web..."
                    try {
                        val (title, script) = fetchNewsSmart(apiKey.trim(), newsUrl.trim())
                        headline = title
                        scriptText = script
                        renderProgress = 1f
                        statusMessage = "Naskah siap! Pilih gambar (unlimited) lalu render."
                    } catch (e: Exception) {
                        statusMessage = "Gagal ambil berita: ${e.message ?: e.javaClass.simpleName}"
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

        OutlinedTextField(
            value = scriptText,
            onValueChange = { scriptText = it },
            label = { Text("Naskah Voice Over ($wordCount kata • Durasi otomatis ikut panjang teks)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3
        )

        Text(
            text = "Karakter Suara Pembaca Berita Tetap (Tersimpan Otomatis):",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "BeritaPria" to "Penyiar Pria (Bariton)",
                "BeritaWanita" to "Penyiar Wanita (Tegas)"
            ).forEach { (id, label) ->
                FilterChip(
                    selected = selectedVoice == id,
                    onClick = {
                        selectedVoice = id
                        prefs.edit().putString("selected_voice", id).apply()
                    },
                    label = { Text(label) }
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Charon", "Kore", "Puck").forEach { voice ->
                FilterChip(
                    selected = selectedVoice == voice,
                    onClick = {
                        selectedVoice = voice
                        prefs.edit().putString("selected_voice", voice).apply()
                    },
                    label = { Text("AI $voice") }
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !is4K,
                onClick = {
                    is4K = false
                    prefs.edit().putBoolean("render_4k", false).apply()
                },
                label = { Text("1080p Full HD (Super Cepat)") }
            )
            FilterChip(
                selected = is4K,
                onClick = {
                    is4K = true
                    prefs.edit().putBoolean("render_4k", true).apply()
                },
                label = { Text("4K Ultra HD (2160×3840)") }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                enabled = !isProcessing,
                modifier = Modifier.weight(1f)
            ) {
                Text("2. Pilih/Tambah Gambar (${selectedImages.size} dipilih)")
            }

            if (selectedImages.isNotEmpty()) {
                OutlinedButton(
                    onClick = { selectedImages = emptyList() },
                    enabled = !isProcessing
                ) {
                    Text("Reset")
                }
            }
        }

        Button(
            onClick = {
                if (scriptText.isBlank() || selectedImages.isEmpty()) {
                    Toast.makeText(context, "Lengkapi Naskah dan Gambar terlebih dahulu!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isProcessing = true
                    renderProgress = 0.02f
                    val startTimeMs = System.currentTimeMillis()
                    val tempFiles = mutableListOf<File>()
                    val targetW = if (is4K) 2160 else 1080
                    val targetH = if (is4K) 3840 else 1920
                    val resLabel = if (is4K) "4K" else "1080p"

                    try {
                        // Tahap 1: Siapkan slide (2% -> 35%)
                        val slideFiles = prepareVerticalSlides(
                            context = context,
                            uris = selectedImages,
                            headline = headline,
                            script = scriptText,
                            width = targetW,
                            height = targetH,
                            onProgress = { slidePct ->
                                renderProgress = 0.02f + (slidePct * 0.33f)
                                val pctInt = (renderProgress * 100).toInt()
                                statusMessage = "[$pctInt%] Menyiapkan slide $resLabel..."
                            }
                        )
                        tempFiles.addAll(slideFiles)

                        // Tahap 2: Rekam suara (35% -> 55%)
                        renderProgress = 0.40f
                        statusMessage = "[40%] Merekam suara pembaca berita ($selectedVoice)..."
                        val audioFile = when (selectedVoice) {
                            "BeritaPria" -> generateNewsAnchorTtsWav(context, scriptText.trim(), isMale = true)
                            "BeritaWanita" -> generateNewsAnchorTtsWav(context, scriptText.trim(), isMale = false)
                            else -> {
                                if (apiKey.isBlank()) {
                                    generateNewsAnchorTtsWav(context, scriptText.trim(), isMale = true)
                                } else {
                                    try {
                                        generateVoiceOverWav(context, apiKey.trim(), scriptText.trim(), selectedVoice)
                                    } catch (_: Exception) {
                                        statusMessage = "[45%] Kuota AI penuh, beralih ke Penyiar Pria Bariton..."
                                        generateNewsAnchorTtsWav(context, scriptText.trim(), isMale = true)
                                    }
                                }
                            }
                        }
                        tempFiles.add(audioFile)
                        renderProgress = 0.55f

                        val audioDurationMs = getAudioDurationMs(audioFile)
                        val durationSecText = String.format(Locale.US, "%.1f", audioDurationMs / 1000.0)

                        // Tahap 3: Render GPU OpenGL + Hardware MediaCodec (55% -> 95%)
                        val outputMp4 = File(context.cacheDir, "render_${resLabel}_${System.currentTimeMillis()}.mp4")
                        tempFiles.add(outputMp4)

                        renderUltraFastOpenGLMediaCodec(
                            slides = slideFiles,
                            wavAudioFile = audioFile,
                            totalDurationMs = audioDurationMs,
                            width = targetW,
                            height = targetH,
                            outputFile = outputMp4,
                            onProgress = { encodePct ->
                                renderProgress = 0.55f + (encodePct * 0.40f)
                                val pctInt = (renderProgress * 100).toInt()
                                statusMessage = "[$pctInt%] Merender GPU $resLabel ($durationSecText dtk)..."
                            }
                        )

                        // Tahap 4: Simpan ke Galeri (95% -> 100%)
                        renderProgress = 0.96f
                        statusMessage = "[96%] Menyimpan video ke Galeri HP..."
                        saveVideoToGallery(context, outputMp4, resLabel)

                        renderProgress = 1.0f
                        val elapsedSec = String.format(Locale.US, "%.1f", (System.currentTimeMillis() - startTimeMs) / 1000.0)
                        statusMessage = "[100%] SELESAI dalam ${elapsedSec} detik! Video $resLabel ($durationSecText dtk) tersimpan di Galeri."
                        Toast.makeText(context, "100% Selesai dalam ${elapsedSec} detik!", Toast.LENGTH_LONG).show()
                    } catch (e: Throwable) {
                        val detail = e.message ?: e.cause?.message ?: e.javaClass.simpleName
                        statusMessage = "Error render: $detail"
                    } finally {
                        tempFiles.forEach { runCatching { it.delete() } }
                        isProcessing = false
                    }
                }
            },
            enabled = !isProcessing,
            modifier = Modifier.fillMaxWidth()
        ) {
            val btnPercent = if (isProcessing) " (${(renderProgress * 100).toInt()}%)" else ""
            Text("3. Render GPU ${if (is4K) "4K" else "1080p"} & Simpan$btnPercent")
        }

        if (isProcessing || renderProgress > 0f) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LinearProgressIndicator(
                    progress = { renderProgress },
                    modifier = Modifier
                        .weight(1f)
                        .height(8.dp)
                )
                Text(
                    text = "${(renderProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

private val httpClient = OkHttpClient.Builder()
    .connectTimeout(25, TimeUnit.SECONDS)
    .readTimeout(45, TimeUnit.SECONDS)
    .build()

suspend fun fetchNewsSmart(apiKey: String, url: String): Pair<String, String> = withContext(Dispatchers.IO) {
    val cleanUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"

    val webReq = Request.Builder()
        .url(cleanUrl)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
        .build()

    val htmlBody = httpClient.newCall(webReq).execute().use { resp ->
        if (!resp.isSuccessful) throw Exception("Web tidak bisa diakses (HTTP ${resp.code})")
        resp.body?.string() ?: throw Exception("Halaman web kosong")
    }

    val rawTitleMatch = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .find(htmlBody)?.groupValues?.get(1) ?: "BERITA TERKINI"
    val cleanFullTitle = Html.fromHtml(rawTitleMatch, Html.FROM_HTML_MODE_LEGACY).toString()
        .substringBefore("|")
        .substringBefore(" - ")
        .trim()

    val shortHeadline = cleanFullTitle.split(Regex("\\s+")).take(4).joinToString(" ").ifBlank { "BERITA TERKINI" }

    val paragraphs = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .findAll(htmlBody)
        .map { Html.fromHtml(it.groupValues[1], Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim() }
        .filter { it.length > 45 && !it.contains("Baca juga", ignoreCase = true) && !it.contains("Copyright", ignoreCase = true) }
        .take(6)
        .toList()

    val articleSnippet = if (paragraphs.isNotEmpty()) {
        paragraphs.joinToString(" ")
    } else {
        cleanFullTitle
    }

    if (apiKey.isNotBlank()) {
        try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey"
            val prompt = """
                Rangkum teks berita berikut menjadi narasi pembawa berita Bahasa Indonesia yang padat dan menarik (sekitar 30-45 kata).
                Teks berita:
                Judul: $cleanFullTitle
                Isi: ${articleSnippet.take(1800)}
                
                Format wajib:
                JUDUL: [Maksimal 4 kata]
                NASKAH: [30-45 kata tanpa tanda bintang atau kurung]
            """.trimIndent()

            val bodyJson = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }))
            }

            val req = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val raw = resp.body?.string() ?: ""
                    val text = JSONObject(raw)
                        .getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts")
                        .getJSONObject(0).getString("text")

                    var aiTitle = shortHeadline
                    var aiScript = ""
                    text.lines().forEach { line ->
                        if (line.startsWith("JUDUL:", ignoreCase = true)) {
                            aiTitle = line.substringAfter(":").replace("*", "").trim()
                        } else if (line.startsWith("NASKAH:", ignoreCase = true)) {
                            aiScript = line.substringAfter(":").replace("*", "").trim()
                        }
                    }
                    if (aiScript.isNotBlank()) {
                        return@withContext Pair(aiTitle, aiScript)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    val combinedText = "$cleanFullTitle. $articleSnippet"
    val words = combinedText.split(Regex("\\s+")).filter { it.isNotBlank() }
    val scriptAuto = words.take(38).joinToString(" ").trimEnd(',', ';', ':') + "."
    Pair(shortHeadline, scriptAuto)
}

suspend fun generateVoiceOverWav(context: Context, apiKey: String, script: String, voiceName: String): File = withContext(Dispatchers.IO) {
    val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent?key=$apiKey"
    val styleInstruction = "Bacakan dengan suara bariton penyiar berita televisi Indonesia yang berwibawa, artikulasi sangat jernih, tempo stabil 140 kata per menit: $script"
    val bodyJson = JSONObject().apply {
        put("contents", JSONArray().put(JSONObject().apply {
            put("parts", JSONArray().put(JSONObject().put("text", styleInstruction)))
        }))
        put("generationConfig", JSONObject().apply {
            put("responseModalities", JSONArray().put("AUDIO"))
            put("speechConfig", JSONObject().apply {
                put("voiceConfig", JSONObject().apply {
                    put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                })
            })
        })
    }

    val request = Request.Builder()
        .url(endpoint)
        .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
        .build()

    httpClient.newCall(request).execute().use { resp ->
        val raw = resp.body?.string() ?: throw Exception("TTS kosong")
        if (!resp.isSuccessful) throw Exception("TTS Error ${resp.code}")

        val base64Audio = JSONObject(raw)
            .getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
            .getJSONObject(0).getJSONObject("inlineData").getString("data")

        val pcmBytes = Base64.decode(base64Audio, Base64.DEFAULT)
        val wavFile = File(context.cacheDir, "voiceover_${System.currentTimeMillis()}.wav")
        writePcmToWav(pcmBytes, wavFile, sampleRate = 24000)
        wavFile
    }
}

suspend fun generateNewsAnchorTtsWav(context: Context, script: String, isMale: Boolean): File = suspendCancellableCoroutine { cont ->
    val outFile = File(context.cacheDir, "anchor_voice_${System.currentTimeMillis()}.wav")
    var tts: TextToSpeech? = null
    tts = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            val indoLocale = Locale("id", "ID")
            tts?.language = indoLocale

            val availableVoices = tts?.voices?.filter { it.locale.language == "id" } ?: emptyList()
            val chosenVoice = if (isMale) {
                availableVoices.firstOrNull {
                    it.name.contains("idd", ignoreCase = true) ||
                    it.name.contains("male", ignoreCase = true) ||
                    it.name.contains("network", ignoreCase = true)
                } ?: availableVoices.lastOrNull()
            } else {
                availableVoices.firstOrNull {
                    it.name.contains("idc", ignoreCase = true) ||
                    it.name.contains("female", ignoreCase = true) ||
                    it.name.contains("local", ignoreCase = true)
                } ?: availableVoices.firstOrNull()
            }

            if (chosenVoice != null) {
                tts?.voice = chosenVoice
            }

            tts?.setPitch(if (isMale) 0.82f else 1.02f)
            tts?.setSpeechRate(if (isMale) 1.03f else 1.06f)

            val newsFormattedScript = script
                .replace("MSI", "M S I")
                .replace(",", ", ")
                .replace(".", ". ")

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    tts?.shutdown()
                    if (!outFile.exists() || outFile.length() <= 44L) {
                        if (cont.isActive) cont.resumeWithException(Exception("File suara TTS kosong, pastikan paket suara Bahasa Indonesia aktif di Setelan HP"))
                    } else {
                        if (cont.isActive) cont.resume(outFile)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    tts?.shutdown()
                    if (cont.isActive) cont.resumeWithException(Exception("Gagal merekam suara pembaca berita"))
                }
            })
            val params = Bundle()
            tts?.synthesizeToFile(newsFormattedScript, params, outFile, "news_anchor_utt")
        } else {
            if (cont.isActive) cont.resumeWithException(Exception("Engine suara tidak tersedia di HP ini"))
        }
    }
}

fun getAudioDurationMs(audioFile: File): Long {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(audioFile.absolutePath)
        val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        val dur = durStr?.toLongOrNull() ?: 0L
        if (dur > 500L) return dur
    } catch (_: Exception) {
    } finally {
        runCatching { retriever.release() }
    }
    if (audioFile.length() > 44L) {
        val bytes = audioFile.readBytes()
        val byteRate = ByteBuffer.wrap(bytes, 28, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (byteRate > 0) {
            return ((audioFile.length() - 44L) * 1000L / byteRate).coerceAtLeast(3000L)
        }
    }
    return 15_000L
}

fun writePcmToWav(pcmData: ByteArray, outFile: File, sampleRate: Int) {
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray())
    header.putInt(36 + pcmData.size)
    header.put("WAVE".toByteArray())
    header.put("fmt ".toByteArray())
    header.putInt(16)
    header.putShort(1)
    header.putShort(1)
    header.putInt(sampleRate)
    header.putInt(sampleRate * 2)
    header.putShort(2)
    header.putShort(16)
    header.put("data".toByteArray())
    header.putInt(pcmData.size)

    FileOutputStream(outFile).use { fos ->
        fos.write(header.array())
        fos.write(pcmData)
    }
}

fun decodeSampledBitmapFromUri(context: Context, uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    }

    var inSampleSize = 1
    if (options.outHeight > reqHeight || options.outWidth > reqWidth) {
        val halfHeight = options.outHeight / 2
        val halfWidth = options.outWidth / 2
        while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
            inSampleSize *= 2
        }
    }

    val decodeOptions = BitmapFactory.Options().apply {
        this.inSampleSize = inSampleSize
        this.inPreferredConfig = Bitmap.Config.ARGB_8888
    }

    return context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, decodeOptions)
    } ?: throw Exception("Gagal memuat salah satu gambar dari galeri")
}

suspend fun prepareVerticalSlides(
    context: Context,
    uris: List<Uri>,
    headline: String,
    script: String,
    width: Int,
    height: Int,
    onProgress: suspend (Float) -> Unit
): List<File> = withContext(Dispatchers.IO) {
    val scaleFactor = width / 1080f
    val words = script.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    val chunkSize = (words.size.toFloat() / uris.size).let { kotlin.math.ceil(it.toDouble()).toInt() }.coerceAtLeast(1)

    uris.mapIndexed { index, uri ->
        val srcBitmap = decodeSampledBitmapFromUri(context, uri, width, (height * 0.75f).toInt())

        val outBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBitmap)
        canvas.drawColor(Color.BLACK)

        val imgScale = minOf(width.toFloat() / srcBitmap.width, (1300f * scaleFactor) / srcBitmap.height)
        val drawW = srcBitmap.width * imgScale
        val drawH = srcBitmap.height * imgScale
        val left = (width - drawW) / 2f
        val top = (height - drawH) / 2f - (40f * scaleFactor)
        canvas.drawBitmap(srcBitmap, null, RectF(left, top, left + drawW, top + drawH), Paint(Paint.FILTER_BITMAP_FLAG))

        val paintBadge = Paint().apply { color = Color.parseColor("#E11D48") }
        canvas.drawRoundRect(
            RectF(60f * scaleFactor, 120f * scaleFactor, 340f * scaleFactor, 180f * scaleFactor),
            16f * scaleFactor,
            16f * scaleFactor,
            paintBadge
        )

        val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f * scaleFactor
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText("NEWS FLASH", 85f * scaleFactor, 162f * scaleFactor, paintText)

        paintText.textSize = 48f * scaleFactor
        canvas.drawText(headline.uppercase().take(28), 60f * scaleFactor, 245f * scaleFactor, paintText)

        val startIdx = index * chunkSize
        val endIdx = minOf(startIdx + chunkSize, words.size)
        val subText = if (startIdx < words.size) words.subList(startIdx, endIdx).joinToString(" ") else ""

        if (subText.isNotBlank()) {
            val bgPaint = Paint().apply { color = Color.argb(210, 15, 15, 20) }
            canvas.drawRoundRect(
                RectF(50f * scaleFactor, 1520f * scaleFactor, 1030f * scaleFactor, 1740f * scaleFactor),
                24f * scaleFactor,
                24f * scaleFactor,
                bgPaint
            )
            paintText.textSize = 40f * scaleFactor
            canvas.drawText(subText.take(42), 80f * scaleFactor, 1600f * scaleFactor, paintText)
            if (subText.length > 42) {
                canvas.drawText(subText.drop(42).take(42), 80f * scaleFactor, 1665f * scaleFactor, paintText)
            }
        }

        val slideFile = File(context.cacheDir, "slide_${index}_${System.currentTimeMillis()}.jpg")
        FileOutputStream(slideFile).use { outBitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        srcBitmap.recycle()
        outBitmap.recycle()

        withContext(Dispatchers.Main) {
            onProgress((index + 1).toFloat() / uris.size)
        }
        slideFile
    }
}

// Mesin Render GPU OpenGL ES + Hardware MediaCodec dengan Pelaporan Progres Persen Real-Time
suspend fun renderUltraFastOpenGLMediaCodec(
    slides: List<File>,
    wavAudioFile: File,
    totalDurationMs: Long,
    width: Int,
    height: Int,
    outputFile: File,
    onProgress: suspend (Float) -> Unit
) = withContext(Dispatchers.Default) {
    val safeDurationMs = totalDurationMs.coerceAtLeast(2000L)
    val bitrate = if (width >= 2160) 14_000_000 else 5_000_000

    val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }

    val videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val inputSurface = videoEncoder.createInputSurface()
    videoEncoder.start()

    val wavBytes = wavAudioFile.readBytes()
    val sampleRate = ByteBuffer.wrap(wavBytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(16000)
    val channels = ByteBuffer.wrap(wavBytes, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt().coerceIn(1, 2)
    val pcmData = if (wavBytes.size > 44) wavBytes.copyOfRange(44, wavBytes.size) else ByteArray(sampleRate * 2)

    val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
    }
    val audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    audioEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    audioEncoder.start()

    val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var videoTrackIndex = -1
    var audioTrackIndex = -1
    var muxerStarted = false
    val bufferInfo = MediaCodec.BufferInfo()

    fun drainEncoder(encoder: MediaCodec, isVideo: Boolean, endOfStream: Boolean) {
        if (endOfStream && isVideo) {
            encoder.signalEndOfInputStream()
        }
        while (true) {
            val status = encoder.dequeueOutputBuffer(bufferInfo, 5000L)
            if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break
            } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (isVideo) {
                    videoTrackIndex = muxer.addTrack(encoder.outputFormat)
                } else {
                    audioTrackIndex = muxer.addTrack(encoder.outputFormat)
                }
                if (videoTrackIndex >= 0 && audioTrackIndex >= 0 && !muxerStarted) {
                    muxer.start()
                    muxerStarted = true
                }
            } else if (status >= 0) {
                val encodedData = encoder.getOutputBuffer(status)
                if (encodedData != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                    encodedData.position(bufferInfo.offset)
                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                    val trackIdx = if (isVideo) videoTrackIndex else audioTrackIndex
                    muxer.writeSampleData(trackIdx, encodedData, bufferInfo)
                }
                encoder.releaseOutputBuffer(status, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
    }

    val eglHelper = EglSurfaceRenderer(inputSurface, width, height)
    eglHelper.makeCurrent()

    val slideDurationNs = (safeDurationMs * 1_000_000L) / slides.size
    slides.forEachIndexed { idx, file ->
        val bmp = BitmapFactory.decodeFile(file.absolutePath)
        val ptsNs = idx * slideDurationNs
        eglHelper.drawBitmapWithPts(bmp, ptsNs)
        bmp.recycle()
        drainEncoder(videoEncoder, isVideo = true, endOfStream = false)

        withContext(Dispatchers.Main) {
            onProgress(((idx + 1).toFloat() / slides.size) * 0.65f)
        }
    }

    val lastBmp = BitmapFactory.decodeFile(slides.last().absolutePath)
    eglHelper.drawBitmapWithPts(lastBmp, safeDurationMs * 1_000_000L)
    lastBmp.recycle()
    drainEncoder(videoEncoder, isVideo = true, endOfStream = true)
    eglHelper.release()

    var pcmOffset = 0
    val bytesPerSample = 2 * channels
    var audioEosSent = false
    var chunkCounter = 0
    while (!audioEosSent) {
        val inIdx = audioEncoder.dequeueInputBuffer(5000L)
        if (inIdx >= 0) {
            val inBuf = audioEncoder.getInputBuffer(inIdx)!!
            inBuf.clear()
            if (pcmOffset >= pcmData.size) {
                audioEncoder.queueInputBuffer(inIdx, 0, 0, (pcmOffset / bytesPerSample) * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                audioEosSent = true
            } else {
                val chunkSize = minOf(inBuf.capacity(), pcmData.size - pcmOffset)
                inBuf.put(pcmData, pcmOffset, chunkSize)
                val ptsUs = (pcmOffset.toLong() / bytesPerSample) * 1_000_000L / sampleRate
                audioEncoder.queueInputBuffer(inIdx, 0, chunkSize, ptsUs, 0)
                pcmOffset += chunkSize
            }
            chunkCounter++
            if (chunkCounter % 15 == 0) {
                val audioRatio = (pcmOffset.toFloat() / pcmData.size.coerceAtLeast(1)).coerceIn(0f, 1f)
                withContext(Dispatchers.Main) {
                    onProgress(0.65f + (audioRatio * 0.35f))
                }
            }
        }
        drainEncoder(audioEncoder, isVideo = false, endOfStream = false)
    }
    drainEncoder(audioEncoder, isVideo = false, endOfStream = true)
    withContext(Dispatchers.Main) { onProgress(1.0f) }

    videoEncoder.stop()
    videoEncoder.release()
    inputSurface.release()
    audioEncoder.stop()
    audioEncoder.release()
    if (muxerStarted) {
        muxer.stop()
    }
    muxer.release()
}

private class EglSurfaceRenderer(surface: Surface, private val width: Int, private val height: Int) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var textureId = 0

    private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f
        ))
        position(0)
    }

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
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfaceAttribs, 0)
    }

    fun makeCurrent() {
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        GLES20.glViewport(0, 0, width, height)

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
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

    fun drawBitmapWithPts(bitmap: Bitmap, ptsNanoseconds: Long) {
        GLES20.glUseProgram(program)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)

        val posLoc = GLES20.glGetAttribLocation(program, "aPos")
        val texLoc = GLES20.glGetAttribLocation(program, "aTex")

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNanoseconds)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    fun release() {
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(eglDisplay, eglSurface)
        EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)
    }
}

fun saveVideoToGallery(context: Context, videoFile: File, resLabel: String) {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "NewsCast_${resLabel}_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/NewsCastAI")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
    }

    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw Exception("Gagal membuat file di Galeri")

    resolver.openOutputStream(uri)?.use { out ->
        videoFile.inputStream().use { input -> input.copyTo(out) }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
}
