package com.plakatanima.uvc

import android.Manifest
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.*
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Rational
import android.util.Size
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener, TextToSpeech.OnInitListener {

    data class DetectedPlateItem(
        val plate: String,
        val rect: RectF,
        val widthRatio: Float,
        val isWatchlisted: Boolean
    )

    enum class AiConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        ERROR
    }

    private lateinit var previewView: PreviewView
    private lateinit var plateOverlay: PlateOverlayView
    private lateinit var nightModeOverlay: View
    private lateinit var hudContainer: View
    private lateinit var tvCameraStatus: TextView
    private lateinit var tvHistory: TextView
    private lateinit var tvAlertBanner: TextView
    private lateinit var tvGpsBadge: TextView
    private lateinit var tvAdasBadge: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvSpeedLimitSign: TextView
    private lateinit var tvDetectedPlate: TextView
    private lateinit var tvPlateCity: TextView
    private lateinit var tvPlateTime: TextView
    private lateinit var plateCardContainer: LinearLayout
    private lateinit var btnZoom: Button

    private lateinit var prefs: AppPrefs
    private lateinit var cameraExecutor: ExecutorService
    private val aiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var boundCamera: androidx.camera.core.Camera? = null
    private var locationManager: LocationManager? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableClassification()
            .enableMultipleObjects()
            .build()
    )

    private val historyList = LinkedList<String>()
    private val recentLoggedPlates = HashMap<String, Long>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val fullDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
    private val mainHandler = Handler(Looper.getMainLooper())

    private val isProcessing = AtomicBoolean(false)
    private val isCloudAiRunning = AtomicBoolean(false)
    private var lastAnalyzedTime = 0L
    private var lastCloudAiTime = 0L
    private var lastPlateText = ""
    private var lastPlateSeenTime = 0L
    private var lastAlertSpokenTime = 0L
    private var lastSpeedAlertTime = 0L
    private var lastAiErrorDetail = "AI bağlantı hatası"

    private var currentSpeedKmh = 0
    private val zoomLevels = listOf(1.0f, 1.5f, 2.0f)
    private var zoomIndex = 0
    private var detectedVehicleCount = 0
    private var aiState = AiConnectionState.DISCONNECTED
    private var hasNotifiedAiConnected = false

    private val defaultGeminiKey = ""

    private val clearOverlayRunnable = Runnable {
        plateOverlay.updateDetection(null, null, false)
    }

    private val hideBannerRunnable = Runnable {
        tvAlertBanner.visibility = View.GONE
        plateOverlay.updatePedestrianZone(false, false)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startPhoneCamera()
        startGpsSpeed()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = AppPrefs(this)
        tts = TextToSpeech(this, this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        previewView = findViewById(R.id.previewView)
        plateOverlay = findViewById(R.id.plateOverlay)
        nightModeOverlay = findViewById(R.id.nightModeOverlay)
        hudContainer = findViewById(R.id.hudContainer)
        tvCameraStatus = findViewById(R.id.tvCameraStatus)
        tvHistory = findViewById(R.id.tvHistory)
        tvAlertBanner = findViewById(R.id.tvAlertBanner)
        tvGpsBadge = findViewById(R.id.tvGpsBadge)
        tvAdasBadge = findViewById(R.id.tvAdasBadge)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvSpeedLimitSign = findViewById(R.id.tvSpeedLimitSign)
        tvDetectedPlate = findViewById(R.id.tvDetectedPlate)
        tvPlateCity = findViewById(R.id.tvPlateCity)
        tvPlateTime = findViewById(R.id.tvPlateTime)
        plateCardContainer = findViewById(R.id.plateCardContainer)
        btnZoom = findViewById(R.id.btnZoom)

        plateOverlay.updatePedestrianZone(false, false)
        syncInitialAiKeyState()
        applyUiPrefs()

        btnZoom.setOnClickListener {
            zoomIndex = (zoomIndex + 1) % zoomLevels.size
            val z = zoomLevels[zoomIndex]
            boundCamera?.cameraControl?.setZoomRatio(z)
            btnZoom.text = "${z}x"
            updateBadges()
        }

        findViewById<Button>(R.id.btnSnapshot).setOnClickListener {
            captureEvidenceSnapshot(lastPlateText.ifEmpty { "AI_ANALIZ" })
            runCloudAiSceneAnalysis(forceNow = true)
        }
        findViewById<Button>(R.id.btnLogs).setOnClickListener { showLogsDialog() }
        findViewById<Button>(R.id.btnNightMode).setOnClickListener {
            prefs.nightMode = !prefs.nightMode
            applyUiPrefs()
        }
        findViewById<Button>(R.id.btnPip).setOnClickListener { enterPipMode() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettingsDialog() }

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startPhoneCamera()
            startGpsSpeed()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun syncInitialAiKeyState() {
        val apiKey = getSavedApiKey()
        aiState = if (apiKey.isEmpty()) AiConnectionState.DISCONNECTED else AiConnectionState.CONNECTING
        hasNotifiedAiConnected = false
    }

    private fun getSavedApiKey(): String {
        val sp = getSharedPreferences("adas_ai_prefs", Context.MODE_PRIVATE)
        val saved = sp.getString("gemini_api_key", null)?.trim()
        return if (saved == null) defaultGeminiKey else saved
    }

    private fun setAiConnectionStatus(newState: AiConnectionState, notifyMessage: String? = null) {
        val previous = aiState
        aiState = newState
        applyUiPrefs()

        if (newState == AiConnectionState.CONNECTED && (!hasNotifiedAiConnected || previous != AiConnectionState.CONNECTED)) {
            hasNotifiedAiConnected = true
            val msg = notifyMessage ?: "✦ Yapay zekaya bağlandı"
            showAlertBanner(msg)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        } else if (newState == AiConnectionState.ERROR) {
            val errMsg = notifyMessage ?: lastAiErrorDetail
            showAlertBanner(errMsg)
            Toast.makeText(this, errMsg, Toast.LENGTH_LONG).show()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("tr", "TR")
            ttsReady = true
        }
    }

    private fun speak(message: String) {
        if (!prefs.ttsEnabled || !ttsReady) return
        val now = System.currentTimeMillis()
        if (now - lastAlertSpokenTime < 3500) return
        lastAlertSpokenTime = now
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "adas_tts")
    }

    private fun applyUiPrefs() {
        tvSpeedLimitSign.text = prefs.speedLimit.toString()
        nightModeOverlay.visibility = if (prefs.nightMode) View.VISIBLE else View.GONE

        when (aiState) {
            AiConnectionState.CONNECTED -> {
                tvAdasBadge.text = "✦ AI BAĞLI • A:$detectedVehicleCount"
                tvAdasBadge.setTextColor(Color.parseColor("#00E676"))
                tvAdasBadge.setBackgroundColor(Color.parseColor("#CC072A18"))
            }
            AiConnectionState.CONNECTING -> {
                tvAdasBadge.text = "✦ AI BEKLİYOR • A:$detectedVehicleCount"
                tvAdasBadge.setTextColor(Color.parseColor("#FFD600"))
                tvAdasBadge.setBackgroundColor(Color.parseColor("#CC2B2200"))
            }
            AiConnectionState.ERROR -> {
                tvAdasBadge.text = "✦ AI HATA • A:$detectedVehicleCount"
                tvAdasBadge.setTextColor(Color.parseColor("#FF5252"))
                tvAdasBadge.setBackgroundColor(Color.parseColor("#CC330808"))
            }
            AiConnectionState.DISCONNECTED -> {
                tvAdasBadge.text = "✦ AI KAPALI • A:$detectedVehicleCount"
                tvAdasBadge.setTextColor(Color.parseColor("#B0BEC5"))
                tvAdasBadge.setBackgroundColor(Color.parseColor("#CC1C252B"))
            }
        }
    }

    private fun updateBadges() {
        val gpsText = if (tvGpsBadge.text.contains("AKTİF")) "GPS AKTİF" else "GPS"
        tvGpsBadge.text = "$gpsText • ${zoomLevels[zoomIndex]}x"
    }

    private fun startPhoneCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            tvCameraStatus.text = "● İZİN BEKLENİYOR"
            return
        }

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder()
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val imageAnalyzer = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1920, 1080))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                            analyzeCameraFrame(imageProxy)
                        }
                    }

                cameraProvider.unbindAll()
                boundCamera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageAnalyzer
                )
                boundCamera?.cameraControl?.setZoomRatio(zoomLevels[zoomIndex])
                tvCameraStatus.text = "● KAMERA AKTİF"
                if (getSavedApiKey().isNotEmpty()) {
                    runCloudAiSceneAnalysis(forceNow = true)
                }
            } catch (e: Exception) {
                tvCameraStatus.text = "● HATA: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun normalizeTurkishPlate(raw: String): String? {
        val cleaned = raw.uppercase(Locale("tr", "TR"))
            .replace("TR", " ")
            .replace("İ", "I")
            .replace("Ş", "S")
            .replace("Ğ", "G")
            .replace("Ü", "U")
            .replace("Ö", "O")
            .replace("Ç", "C")
            .replace(Regex("[^A-Z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val compact = cleaned.replace(" ", "")
        if (compact.length !in 5..9) return null

        val match = Regex("^([0-9]{2})([A-Z]{1,3})([0-9]{2,4})$").find(compact) ?: return null
        val codeStr = match.groupValues[1]
        val letters = match.groupValues[2]
        val digits = match.groupValues[3]

        val provinceCode = codeStr.toIntOrNull() ?: return null
        if (provinceCode !in 1..81) return null
        if (TurkishCities.getCity("$codeStr $letters $digits").isEmpty()) return null

        return "$codeStr $letters $digits"
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyzeCameraFrame(imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastAnalyzedTime < 300 || !isProcessing.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }
        lastAnalyzedTime = now

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            isProcessing.set(false)
            imageProxy.close()
            return
        }

        try {
            val rotation = imageProxy.imageInfo.rotationDegrees
            val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
            val imgW = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
            val imgH = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

            val roiLeft = (imgW * 0.04f).toInt()
            val roiRight = (imgW * 0.96f).toInt()
            val roiTop = (imgH * 0.14f).toInt()
            val roiBottom = (imgH * 0.94f).toInt()

            objectDetector.process(inputImage)
                .addOnSuccessListener { objects ->
                    var vehicles = 0
                    var realPersonCount = 0
                    for (obj in objects) {
                        val box = obj.boundingBox
                        val areaRatio = (box.width().toFloat() * box.height().toFloat()) /
                            (imgW.toFloat() * imgH.toFloat())
                        for (label in obj.labels) {
                            val text = label.text.lowercase(Locale.ROOT)
                            if ((text.contains("vehicle") || text.contains("car") || text.contains("truck")) &&
                                label.confidence >= 0.45f
                            ) {
                                vehicles++
                            } else if (text.contains("person") && label.confidence >= 0.72f && areaRatio >= 0.02f) {
                                realPersonCount++
                            }
                        }
                    }
                    runOnUiThread {
                        detectedVehicleCount = vehicles
                        applyUiPrefs()
                        if (realPersonCount > 0 && currentSpeedKmh <= 25) {
                            plateOverlay.updatePedestrianZone(true, true)
                            showAlertBanner("👤 İNSAN / YAYA TESPİT EDİLDİ ($realPersonCount)")
                        } else {
                            plateOverlay.updatePedestrianZone(false, false)
                        }
                    }
                }

            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val candidates = ArrayList<String>()
                    val boxes = ArrayList<RectF>()
                    val widths = ArrayList<Float>()

                    for (block in visionText.textBlocks) {
                        val box = block.boundingBox ?: continue
                        val cx = box.centerX()
                        val cy = box.centerY()
                        if (cx !in roiLeft..roiRight || cy !in roiTop..roiBottom) continue

                        val parsed = TurkishPlateParser.parse(block.text) ?: block.text
                        val plate = normalizeTurkishPlate(parsed) ?: continue
                        if (candidates.contains(plate)) continue

                        val scaleX = plateOverlay.width.toFloat() / imgW.toFloat()
                        val scaleY = plateOverlay.height.toFloat() / imgH.toFloat()
                        val mappedRect = RectF(
                            box.left * scaleX - 8f,
                            box.top * scaleY - 5f,
                            box.right * scaleX + 8f,
                            box.bottom * scaleY + 5f
                        )
                        candidates.add(plate)
                        boxes.add(mappedRect)
                        widths.add(box.width().toFloat() / imgW.toFloat())
                    }

                    if (candidates.isNotEmpty()) {
                        val items = candidates.indices.map { idx ->
                            val p = candidates[idx]
                            val watch = prefs.getWatchlist()
                            val isWatch = watch.contains(p.replace(" ", "")) || watch.contains(p)
                            DetectedPlateItem(p, boxes[idx], widths[idx], isWatch)
                        }
                        runOnUiThread { onMultiplePlatesDetected(items) }
                        runCloudAiSceneAnalysis(forceNow = false)
                    }
                }
                .addOnCompleteListener {
                    isProcessing.set(false)
                    imageProxy.close()
                }
        } catch (_: Exception) {
            isProcessing.set(false)
            imageProxy.close()
        }
    }

    private fun runCloudAiSceneAnalysis(forceNow: Boolean) {
        val apiKey = getSavedApiKey()
        if (apiKey.isEmpty()) {
            setAiConnectionStatus(AiConnectionState.DISCONNECTED)
            return
        }

        val now = System.currentTimeMillis()
        if (!forceNow && now - lastCloudAiTime < 6000) return
        if (!isCloudAiRunning.compareAndSet(false, true)) return
        lastCloudAiTime = now

        val bmp = previewView.bitmap
        if (bmp == null) {
            isCloudAiRunning.set(false)
            return
        }

        setAiConnectionStatus(AiConnectionState.CONNECTING)

        val scaled = Bitmap.createScaledBitmap(bmp, 768, 432, true)
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 75, baos)
        val base64Image = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

        aiScope.launch {
            try {
                val aiResult = withContext(Dispatchers.IO) {
                    queryGeminiVision(apiKey, base64Image)
                }
                if (aiResult != null) {
                    setAiConnectionStatus(AiConnectionState.CONNECTED, "✦ Yapay zekaya bağlandı")
                    val cleanPlate = normalizeTurkishPlate(aiResult)
                    if (cleanPlate != null) {
                        val dummyRect = RectF(
                            plateOverlay.width * 0.25f,
                            plateOverlay.height * 0.45f,
                            plateOverlay.width * 0.75f,
                            plateOverlay.height * 0.65f
                        )
                        onMultiplePlatesDetected(
                            listOf(
                                DetectedPlateItem(
                                    plate = cleanPlate,
                                    rect = dummyRect,
                                    widthRatio = 0.22f,
                                    isWatchlisted = prefs.getWatchlist().contains(cleanPlate.replace(" ", ""))
                                )
                            )
                        )
                    } else if (aiResult.uppercase(Locale.ROOT).contains("INSAN_VAR")) {
                        showAlertBanner("👤 AI DOĞRULAMALI İNSAN TESPİTİ")
                        speak("Ön bölgede insan tespit edildi")
                    } else if (forceNow) {
                        Toast.makeText(this@MainActivity, "AI: $aiResult", Toast.LENGTH_LONG).show()
                    }
                } else {
                    setAiConnectionStatus(AiConnectionState.ERROR, lastAiErrorDetail)
                }
            } catch (e: Exception) {
                lastAiErrorDetail = "AI Ağ Hatası: ${e.message ?: "Bilinmiyor"}"
                setAiConnectionStatus(AiConnectionState.ERROR, lastAiErrorDetail)
            } finally {
                isCloudAiRunning.set(false)
            }
        }
    }

    private fun queryGeminiVision(apiKey: String, base64Jpeg: String): String? {
        val trimmedKey = apiKey.trim()
        val endpoint = if (trimmedKey.startsWith("AIza")) {
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$trimmedKey"
        } else {
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
        }

        val url = URL(endpoint)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 10000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            if (!trimmedKey.startsWith("AIza")) {
                setRequestProperty("x-goog-api-key", trimmedKey)
                setRequestProperty("Authorization", "Bearer $trimmedKey")
            }
        }

        val promptText = "Bu trafik/kamera görüntüsünü analiz et. " +
            "Eğer net bir Türkiye araç plakası varsa sadece plakayı yaz (örn: 34 ABC 123). " +
            "Plaka yoksa ama gerçek bir insan/yaya net görünüyorsa sadece INSAN_VAR yaz. " +
            "Ağaç, gölge, tabela, direk veya araç varsa ama insan yoksa sadece YOK yaz."

        val body = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", promptText))
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", base64Jpeg)
                        }))
                    })
                })
            })
        }

        conn.outputStream.use { os ->
            os.write(body.toString().toByteArray(Charsets.UTF_8))
        }

        val code = conn.responseCode
        if (code !in 200..299) {
            val errText = try {
                conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            } catch (_: Exception) { "" }
            conn.disconnect()
            val shortMsg = errText.replace("\n", " ").take(90)
            lastAiErrorDetail = "HTTP $code: $shortMsg"
            return null
        }

        val responseStr = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()

        val root = JSONObject(responseStr)
        val candidates = root.optJSONArray("candidates") ?: run {
            lastAiErrorDetail = "AI Yanıtında candidates yok"
            return null
        }
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: run {
            lastAiErrorDetail = "AI Yanıtında content yok"
            return null
        }
        val parts = content.optJSONArray("parts") ?: run {
            lastAiErrorDetail = "AI Yanıtında parts yok"
            return null
        }
        return parts.optJSONObject(0)?.optString("text")?.trim()
    }

    private fun onMultiplePlatesDetected(items: List<DetectedPlateItem>) {
        val now = System.currentTimeMillis()
        lastPlateSeenTime = now

        val primary = items.maxByOrNull { it.widthRatio } ?: items.first()
        val city = TurkishCities.getCity(primary.plate)

        val overlayLabel = if (items.size > 1) {
            "${items.size} Araç: ${items.joinToString(", ") { it.plate }}"
        } else {
            if (city.isNotEmpty()) "${primary.plate} ($city)" else primary.plate
        }

        plateOverlay.updateDetection(primary.rect, overlayLabel, primary.isWatchlisted)
        mainHandler.removeCallbacks(clearOverlayRunnable)
        mainHandler.postDelayed(clearOverlayRunnable, 1800)

        val nowStr = timeFormat.format(Date())
        plateCardContainer.visibility = View.VISIBLE
        tvDetectedPlate.text = primary.plate
        tvPlateCity.text = if (items.size > 1) {
            "$city  •  Diğer: ${items.drop(1).joinToString(", ") { it.plate }}"
        } else {
            city.ifEmpty { "TÜRKİYE" }
        }
        tvPlateTime.text = "Son Tespit: $nowStr"

        val closeThreshold = when (prefs.adasSensitivity) {
            0 -> 0.24f
            2 -> 0.15f
            else -> 0.19f
        }
        if (currentSpeedKmh >= 40 && primary.widthRatio > closeThreshold) {
            showAlertBanner("⚠ YAKIN TAKİP MESAFESİ!")
            speak("Takip mesafesine dikkat")
        }

        for (item in items) {
            val prevTime = recentLoggedPlates[item.plate] ?: 0L
            if (now - prevTime < 4000) continue
            recentLoggedPlates[item.plate] = now

            val itemCity = TurkishCities.getCity(item.plate)
            lastPlateText = item.plate
            val line = if (itemCity.isNotEmpty()) "$nowStr • ${item.plate} ($itemCity)" else "$nowStr • ${item.plate}"
            historyList.addFirst(line)
            if (historyList.size > 5) historyList.removeLast()
            tvHistory.visibility = View.VISIBLE
            tvHistory.text = historyList.joinToString("\n")
            appendPlateLog(item.plate, itemCity, currentSpeedKmh)

            if (item.isWatchlisted) {
                showAlertBanner("🚨 TAKİP LİSTESİ: ${item.plate}")
                speak("Takip listesindeki araç tespit edildi")
                if (prefs.autoSnapWatchlist) {
                    captureEvidenceSnapshot(item.plate)
                }
            }
        }
    }

    private fun showAlertBanner(text: String) {
        tvAlertBanner.text = text
        tvAlertBanner.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideBannerRunnable)
        mainHandler.postDelayed(hideBannerRunnable, 2800)
    }

    private fun appendPlateLog(plate: String, city: String, speed: Int) {
        try {
            val file = File(getExternalFilesDir(null), "plaka_log.csv")
            val line = "${fullDateFormat.format(Date())};$plate;$city;${speed} km/s\n"
            file.appendText(line)
        } catch (_: Exception) {}
    }

    private fun captureEvidenceSnapshot(plateTag: String) {
        val rawBmp = previewView.bitmap
        if (rawBmp == null) {
            Toast.makeText(this, "Kamera görüntüsü henüz hazır değil", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val bmp = rawBmp.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(bmp)
            val barPaint = Paint().apply { color = Color.parseColor("#BB000000") }
            val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
            }
            canvas.drawRect(0f, bmp.height - 54f, bmp.width.toFloat(), bmp.height.toFloat(), barPaint)
            val stamp = "${fullDateFormat.format(Date())}  |  HIZ: $currentSpeedKmh km/s  |  PLAKA: $plateTag"
            canvas.drawText(stamp, 18f, bmp.height - 18f, txtPaint)

            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            val safePlate = plateTag.replace(" ", "_")
            val outFile = File(dir, "SNAP_${fileDateFormat.format(Date())}_$safePlate.jpg")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)
            }
            bmp.recycle()
            Toast.makeText(this, "Kanıt fotoğrafı kaydedildi: ${outFile.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Fotoğraf hatası: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLogsDialog() {
        val logFile = File(getExternalFilesDir(null), "plaka_log.csv")
        val snapDir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        val snapCount = snapDir?.listFiles { f -> f.extension == "jpg" }?.size ?: 0

        val lines = if (logFile.exists()) {
            logFile.readLines().reversed().take(40)
        } else {
            emptyList()
        }

        val content = if (lines.isEmpty()) {
            "Henüz kaydedilmiş plaka yok.\n\nKaydedilen Kanıt Fotoğrafı: $snapCount adet"
        } else {
            "Kanıt Fotoğrafı: $snapCount adet\n\n" +
                    lines.joinToString("\n") { it.replace(";", "  |  ") }
        }

        AlertDialog.Builder(this)
            .setTitle("Plaka Geçmişi ve Kanıtlar")
            .setMessage(content)
            .setPositiveButton("Kapat", null)
            .setNeutralButton("Fotoğrafları Gör") { _, _ -> showSnapshotsListDialog() }
            .setNegativeButton("Logu Temizle") { _, _ ->
                if (logFile.exists()) logFile.delete()
                Toast.makeText(this, "Plaka logu temizlendi", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showSnapshotsListDialog() {
        val snapDir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        val files = snapDir?.listFiles { f -> f.extension == "jpg" }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (files.isEmpty()) {
            Toast.makeText(this, "Henüz kanıt fotoğrafı yok", Toast.LENGTH_SHORT).show()
            return
        }

        val names = files.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Kanıt Fotoğrafları (${files.size})")
            .setItems(names) { _, which ->
                val file = files[which]
                val imgView = ImageView(this).apply {
                    setImageBitmap(BitmapFactory.decodeFile(file.absolutePath))
                    adjustViewBounds = true
                }
                AlertDialog.Builder(this)
                    .setTitle(file.name)
                    .setView(imgView)
                    .setPositiveButton("Kapat", null)
                    .setNegativeButton("Sil") { _, _ ->
                        file.delete()
                        Toast.makeText(this, "Silindi", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
            .setPositiveButton("Kapat", null)
            .show()
    }

    private fun showSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 16)
        }

        val aiPrefs = getSharedPreferences("adas_ai_prefs", Context.MODE_PRIVATE)
        val tvApi = TextView(this).apply { text = "Gemini AI API Anahtarı:" }
        val etApi = EditText(this).apply {
            hint = "AQ... veya AIza..."
            setText(getSavedApiKey())
        }

        val tvLim = TextView(this).apply {
            text = "Hız Limiti Uyarısı (km/s):"
            setPadding(0, 14, 0, 0)
        }
        val etLimit = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(prefs.speedLimit.toString())
        }

        val tvSens = TextView(this).apply {
            text = "AI Hassasiyeti:"
            setPadding(0, 14, 0, 0)
        }
        val spSens = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Düşük", "Orta", "Yüksek")
            )
            setSelection(prefs.adasSensitivity)
        }

        val cbTts = CheckBox(this).apply {
            text = "Türkçe Sesli Uyarılar (TTS)"
            isChecked = prefs.ttsEnabled
        }
        val cbAutoStart = CheckBox(this).apply {
            text = "Açılışta Otomatik Başlat"
            isChecked = prefs.autoStart
        }
        val cbAutoSnap = CheckBox(this).apply {
            text = "Takip Listesi Yakalanınca Otomatik Foto Çek"
            isChecked = prefs.autoSnapWatchlist
        }

        val tvWatch = TextView(this).apply {
            text = "Takip Listesi (Virgülle ayırın, örn: 34ABC123, 06XYZ99):"
            setPadding(0, 14, 0, 0)
        }
        val etWatch = EditText(this).apply {
            setText(prefs.getWatchlist().joinToString(", "))
        }

        container.addView(tvApi)
        container.addView(etApi)
        container.addView(tvLim)
        container.addView(etLimit)
        container.addView(tvSens)
        container.addView(spSens)
        container.addView(cbTts)
        container.addView(cbAutoStart)
        container.addView(cbAutoSnap)
        container.addView(tvWatch)
        container.addView(etWatch)

        val scroll = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("Ayarlar")
            .setView(scroll)
            .setPositiveButton("Kaydet") { _, _ ->
                aiPrefs.edit().putString("gemini_api_key", etApi.text.toString().trim()).apply()
                prefs.speedLimit = etLimit.text.toString().toIntOrNull()?.coerceIn(20, 220) ?: 70
                prefs.adasSensitivity = spSens.selectedItemPosition
                prefs.ttsEnabled = cbTts.isChecked
                prefs.autoStart = cbAutoStart.isChecked
                prefs.autoSnapWatchlist = cbAutoSnap.isChecked

                val parsedWatch = etWatch.text.toString()
                    .uppercase()
                    .split(",")
                    .map { it.replace(" ", "").trim() }
                    .filter { it.length >= 6 }
                    .toSet()
                prefs.saveWatchlist(parsedWatch)
                syncInitialAiKeyState()
                applyUiPrefs()
                if (getSavedApiKey().isNotEmpty()) {
                    runCloudAiSceneAnalysis(forceNow = true)
                }
                Toast.makeText(this, "Ayarlar kaydedildi", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun enterPipMode() {
        try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } catch (_: Exception) {
            Toast.makeText(this, "Bu cihazda PiP desteklenmiyor", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        hudContainer.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
    }

    private fun startGpsSpeed() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
        } catch (_: Exception) {}
    }

    override fun onLocationChanged(location: Location) {
        currentSpeedKmh = (location.speed * 3.6f).roundToInt()
        tvSpeed.text = currentSpeedKmh.toString()
        tvGpsBadge.text = "GPS AKTİF • ${zoomLevels[zoomIndex]}x"

        if (currentSpeedKmh > prefs.speedLimit) {
            tvSpeed.setTextColor(Color.parseColor("#FF5252"))
            val now = System.currentTimeMillis()
            if (now - lastSpeedAlertTime > 10000) {
                lastSpeedAlertTime = now
                showAlertBanner("⚠ HIZ LİMİTİ AŞILDI (${prefs.speedLimit} km/s)")
                speak("Hız limitini aştınız")
            }
        } else {
            tvSpeed.setTextColor(Color.WHITE)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        locationManager?.removeUpdates(this)
        cameraExecutor.shutdown()
        recognizer.close()
        objectDetector.close()
        tts?.stop()
        tts?.shutdown()
    }
}
