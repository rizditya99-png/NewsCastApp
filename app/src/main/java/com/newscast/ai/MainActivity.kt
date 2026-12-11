package com.newscast.ai

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Html
import android.util.Base64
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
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
    var selectedImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var statusMessage by remember { mutableStateOf("Siap render video vertikal 1080p (durasi otomatis ikut suara)") }
    var isProcessing by remember { mutableStateOf(false) }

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
            text = "NewsCast AI (Hardware Render 1080p)",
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
                    statusMessage = "Mengambil inti berita dari web..."
                    try {
                        val (title, script) = fetchNewsSmart(apiKey.trim(), newsUrl.trim())
                        headline = title
                        scriptText = script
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
                    val tempFiles = mutableListOf<File>()
                    try {
                        // LANGKAH A: Baca gambar dari galeri terlebih dahulu sebelum izin URI PhotoPicker kedaluwarsa
                        statusMessage = "Menyiapkan ${selectedImages.size} slide 1080p..."
                        val slideFiles = prepareVerticalSlides(context, selectedImages, headline, scriptText)
                        tempFiles.addAll(slideFiles)

                        // LANGKAH B: Rekam suara narator
                        statusMessage = "Merekam suara pembaca berita ($selectedVoice)..."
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
                                        statusMessage = "Kuota AI penuh, otomatis pakai Penyiar Pria Bariton..."
                                        generateNewsAnchorTtsWav(context, scriptText.trim(), isMale = true)
                                    }
                                }
                            }
                        }
                        tempFiles.add(audioFile)

                        val audioDurationMs = getAudioDurationMs(audioFile)
                        val durationSecText = String.format(Locale.US, "%.1f", audioDurationMs / 1000.0)

                        // LANGKAH C: Render video 1080p
                        statusMessage = "Merender video 1080p ($durationSecText detik) dengan mesin HP..."
                        val outputMp4 = File(context.cacheDir, "render_1080p_${System.currentTimeMillis()}.mp4")
                        tempFiles.add(outputMp4)

                        try {
                            renderWithMedia3Hardware(
                                context = context,
                                slides = slideFiles,
                                audioFile = audioFile,
                                totalDurationMs = audioDurationMs,
                                outputFile = outputMp4
                            )
                        } catch (_: Throwable) {
                            // Fallback Hardware MediaCodec langsung (100% bebas IllegalStateException multi-slide)
                            if (outputMp4.exists()) outputMp4.delete()
                            renderWithDirectHardwareMediaCodec(
                                slides = slideFiles,
                                wavAudioFile = audioFile,
                                totalDurationMs = audioDurationMs,
                                outputFile = outputMp4
                            )
                        }

                        statusMessage = "Menyimpan ke Galeri HP..."
                        saveVideoToGallery(context, outputMp4)

                        statusMessage = "SELESAI! Video 1080p ($durationSecText detik) tersimpan di Galeri (Movies/NewsCastAI)."
                        Toast.makeText(context, "Video berhasil disimpan ke Galeri!", Toast.LENGTH_LONG).show()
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
            Text("3. Render 1080p (Ikut Durasi Suara) & Simpan")
        }

        if (isProcessing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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

suspend fun prepareVerticalSlides(context: Context, uris: List<Uri>, headline: String, script: String): List<File> = withContext(Dispatchers.IO) {
    val words = script.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    val chunkSize = (words.size.toFloat() / uris.size).let { kotlin.math.ceil(it.toDouble()).toInt() }.coerceAtLeast(1)

    uris.mapIndexed { index, uri ->
        val srcBitmap = decodeSampledBitmapFromUri(context, uri, 1080, 1440)

        val outBitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBitmap)
        canvas.drawColor(Color.BLACK)

        val scale = minOf(1080f / srcBitmap.width, 1300f / srcBitmap.height)
        val drawW = srcBitmap.width * scale
        val drawH = srcBitmap.height * scale
        val left = (1080f - drawW) / 2f
        val top = (1920f - drawH) / 2f - 40f
        canvas.drawBitmap(srcBitmap, null, RectF(left, top, left + drawW, top + drawH), Paint(Paint.FILTER_BITMAP_FLAG))

        val paintBadge = Paint().apply { color = Color.parseColor("#E11D48") }
        canvas.drawRoundRect(RectF(60f, 120f, 340f, 180f), 16f, 16f, paintBadge)

        val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText("NEWS FLASH", 85f, 162f, paintText)

        paintText.textSize = 48f
        canvas.drawText(headline.uppercase().take(28), 60f, 245f, paintText)

        val startIdx = index * chunkSize
        val endIdx = minOf(startIdx + chunkSize, words.size)
        val subText = if (startIdx < words.size) words.subList(startIdx, endIdx).joinToString(" ") else ""

        if (subText.isNotBlank()) {
            val bgPaint = Paint().apply { color = Color.argb(210, 15, 15, 20) }
            canvas.drawRoundRect(RectF(50f, 1520f, 1030f, 1740f), 24f, 24f, bgPaint)
            paintText.textSize = 40f
            canvas.drawText(subText.take(42), 80f, 1600f, paintText)
            if (subText.length > 42) {
                canvas.drawText(subText.drop(42).take(42), 80f, 1665f, paintText)
            }
        }

        val slideFile = File(context.cacheDir, "slide_${index}_${System.currentTimeMillis()}.jpg")
        FileOutputStream(slideFile).use { outBitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        srcBitmap.recycle()
        outBitmap.recycle()
        slideFile
    }
}

suspend fun renderWithMedia3Hardware(
    context: Context,
    slides: List<File>,
    audioFile: File,
    totalDurationMs: Long,
    outputFile: File
) = withContext(Dispatchers.Main) {
    suspendCancellableCoroutine { continuation ->
        val safeTotalMs = totalDurationMs.coerceAtLeast(2000L)
        val durationPerSlideMs = (safeTotalMs / slides.size).coerceAtLeast(500L)

        val imageItems = slides.map { file ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(file))
                .setMimeType(MimeTypes.IMAGE_JPEG)
                .setImageDurationMs(durationPerSlideMs)
                .build()
            EditedMediaItem.Builder(mediaItem)
                .setFrameRate(30)
                .build()
        }

        val audioMediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(audioFile))
            .setMimeType(MimeTypes.AUDIO_WAV)
            .build()
        val audioEditedItem = EditedMediaItem.Builder(audioMediaItem).build()

        val composition = Composition.Builder(
            listOf(
                EditedMediaItemSequence(imageItems),
                EditedMediaItemSequence(listOf(audioEditedItem))
            )
        ).build()

        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    if (continuation.isActive) {
                        val reason = exportException.message ?: "Media3 ErrorCode ${exportException.errorCode}"
                        continuation.resumeWithException(Exception(reason, exportException))
                    }
                }
            })
            .build()

        transformer.start(composition, outputFile.absolutePath)
    }
}

// Fallback Hardware MediaCodec + MediaMuxer langsung (100% stabil di semua merk HP Android)
suspend fun renderWithDirectHardwareMediaCodec(
    slides: List<File>,
    wavAudioFile: File,
    totalDurationMs: Long,
    outputFile: File
) = withContext(Dispatchers.Default) {
    val width = 1080
    val height = 1920
    val fps = 24
    val totalFrames = ((totalDurationMs.coerceAtLeast(2000L) / 1000.0) * fps).toInt().coerceAtLeast(fps * 2)

    val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, 4_500_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
    }

    val videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val inputSurface = videoEncoder.createInputSurface()
    videoEncoder.start()

    // Baca info PCM dari file WAV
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

    // 1. Encode Video Frames ke Surface
    var currentSlideIdx = -1
    var currentBitmap: Bitmap? = null
    for (frameIdx in 0 until totalFrames) {
        val slideIdx = ((frameIdx.toLong() * slides.size) / totalFrames).toInt().coerceIn(0, slides.lastIndex)
        if (slideIdx != currentSlideIdx) {
            currentBitmap?.recycle()
            currentBitmap = BitmapFactory.decodeFile(slides[slideIdx].absolutePath)
            currentSlideIdx = slideIdx
        }
        val canvas = inputSurface.lockCanvas(null)
        try {
            currentBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        } finally {
            inputSurface.unlockCanvasAndPost(canvas)
        }
        drainEncoder(videoEncoder, isVideo = true, endOfStream = false)
    }
    currentBitmap?.recycle()
    drainEncoder(videoEncoder, isVideo = true, endOfStream = true)

    // 2. Encode Audio PCM ke AAC
    var pcmOffset = 0
    val bytesPerSample = 2 * channels
    var audioEosSent = false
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
        }
        drainEncoder(audioEncoder, isVideo = false, endOfStream = false)
    }
    drainEncoder(audioEncoder, isVideo = false, endOfStream = true)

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

fun saveVideoToGallery(context: Context, videoFile: File) {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "NewsCast_1080p_${System.currentTimeMillis()}.mp4")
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
