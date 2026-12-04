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
import java.io.File
import java.io.FileOutputStream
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
        val isWatchlisted: Boolean,
        val color: Int
    )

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
    private var lastAnalyzedTime = 0L
    private var lastPlateText = ""
    private var lastAlertSpokenTime = 0L
    private var lastSpeedAlertTime = 0L
    private var lastPedestrianAlertTime = 0L
    private var lastClosingAlertTime = 0L
    private var prevClosestVehicleWidthRatio = 0f
    private var prevVehicleSampleTime = 0L

    private var currentSpeedKmh = 0
    private val zoomLevels = listOf(1.0f, 1.5f, 2.0f)
    private var zoomIndex = 0
    private var detectedVehicleCount = 0
    private var detectedPersonCount = 0

    private val clearOverlayRunnable = Runnable {
        plateOverlay.updateBoxes(emptyList())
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
        applyUiPrefs()

        btnZoom.setOnClickListener {
            zoomIndex = (zoomIndex + 1) % zoomLevels.size
            val z = zoomLevels[zoomIndex]
            boundCamera?.cameraControl?.setZoomRatio(z)
            btnZoom.text = "${z}x"
            updateBadges()
        }

        findViewById<Button>(R.id.btnSnapshot).setOnClickListener {
            captureEvidenceSnapshot(lastPlateText.ifEmpty { "KANIT" })
            val statusMsg = if (detectedPersonCount > 0) {
                "Yaya/İnsan tespit edildi ($detectedPersonCount) • Fotoğraf kaydedildi"
            } else {
                "Cihaz içi tarama aktif • Araç: $detectedVehicleCount • Fotoğraf kaydedildi"
            }
            Toast.makeText(this, statusMsg, Toast.LENGTH_SHORT).show()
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

    private fun estimateDistanceMeters(widthRatio: Float): Int {
        val safeRatio = widthRatio.coerceIn(0.04f, 0.85f)
        // Yaklaşık görsel mesafe tahmini (kalibrasyon amaçlı)
        val approx = 8.5f / safeRatio
        return approx.roundToInt().coerceIn(4, 95)
    }

    private fun proximityColorForRatio(widthRatio: Float, isWatchlisted: Boolean): Int {
        if (isWatchlisted) return Color.parseColor("#FF1744")
        return when {
            widthRatio >= 0.24f -> Color.parseColor("#FF1744") // Çok yakın (Kırmızı)
            widthRatio >= 0.13f -> Color.parseColor("#FFD600") // Orta / yaklaşan (Sarı)
            else -> Color.parseColor("#00E676")                // Uzak / güvenli (Yeşil)
        }
    }

    private fun applyUiPrefs() {
        tvSpeedLimitSign.text = prefs.speedLimit.toString()
        nightModeOverlay.visibility = if (prefs.nightMode) View.VISIBLE else View.GONE

        if (detectedPersonCount > 0) {
            tvAdasBadge.text = "✦ YAYA:$detectedPersonCount • A:$detectedVehicleCount"
            tvAdasBadge.setTextColor(Color.parseColor("#FFD600"))
            tvAdasBadge.setBackgroundColor(Color.parseColor("#CC332200"))
        } else {
            tvAdasBadge.text = "✦ ML KİT: YAYA/PLAKA AKTİF • A:$detectedVehicleCount"
            tvAdasBadge.setTextColor(Color.parseColor("#00E676"))
            tvAdasBadge.setBackgroundColor(Color.parseColor("#CC072A18"))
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

            val minPersonConfidence = when (prefs.adasSensitivity) {
                0 -> 0.80f
                2 -> 0.62f
                else -> 0.70f
            }
            val minPersonAreaRatio = when (prefs.adasSensitivity) {
                0 -> 0.03f
                2 -> 0.012f
                else -> 0.02f
            }

            objectDetector.process(inputImage)
                .addOnSuccessListener { objects ->
                    var vehicles = 0
                    var realPersonCount = 0
                    var maxVehicleRatio = 0f
                    val overlayItems = ArrayList<PlateOverlayView.TrackedOverlayBox>()
                    val scaleX = if (imgW > 0) plateOverlay.width.toFloat() / imgW.toFloat() else 1f
                    val scaleY = if (imgH > 0) plateOverlay.height.toFloat() / imgH.toFloat() else 1f

                    for (obj in objects) {
                        val box = obj.boundingBox
                        val widthRatio = box.width().toFloat() / imgW.toFloat()
                        val areaRatio = (box.width().toFloat() * box.height().toFloat()) /
                            (imgW.toFloat() * imgH.toFloat())

                        var matchedVehicle = false
                        var matchedPerson = false

                        for (label in obj.labels) {
                            val text = label.text.lowercase(Locale.ROOT)
                            if ((text.contains("vehicle") || text.contains("car") || text.contains("truck")) &&
                                label.confidence >= 0.45f
                            ) {
                                matchedVehicle = true
                            } else if (text.contains("person") &&
                                label.confidence >= minPersonConfidence &&
                                areaRatio >= minPersonAreaRatio
                            ) {
                                matchedPerson = true
                            }
                        }

                        val mappedRect = RectF(
                            box.left * scaleX,
                            box.top * scaleY,
                            box.right * scaleX,
                            box.bottom * scaleY
                        )

                        if (matchedVehicle) {
                            vehicles++
                            if (widthRatio > maxVehicleRatio) maxVehicleRatio = widthRatio
                            val distM = estimateDistanceMeters(widthRatio)
                            val vColor = proximityColorForRatio(widthRatio, false)
                            val tag = if (widthRatio >= 0.24f) {
                                "YAKIN ARAÇ • ~${distM}m"
                            } else {
                                "ARAÇ • ~${distM}m"
                            }
                            overlayItems.add(
                                PlateOverlayView.TrackedOverlayBox(
                                    rect = mappedRect,
                                    label = tag,
                                    color = vColor,
                                    isCritical = widthRatio >= 0.24f
                                )
                            )
                        } else if (matchedPerson) {
                            realPersonCount++
                            val pDist = estimateDistanceMeters(widthRatio)
                            overlayItems.add(
                                PlateOverlayView.TrackedOverlayBox(
                                    rect = mappedRect,
                                    label = "YAYA • ~${pDist}m",
                                    color = Color.parseColor("#FFD600"),
                                    isCritical = true
                                )
                            )
                        }
                    }

                    // Hızlı yaklaşma (mesafe hızla kapanma) kontrolü
                    var rapidClosing = false
                    if (maxVehicleRatio > 0f && prevClosestVehicleWidthRatio > 0f && prevVehicleSampleTime > 0L) {
                        val dtSec = ((now - prevVehicleSampleTime).coerceAtLeast(100L)) / 1000f
                        val growthRate = (maxVehicleRatio - prevClosestVehicleWidthRatio) / dtSec
                        if (growthRate > 0.14f && maxVehicleRatio > 0.14f) {
                            rapidClosing = true
                        }
                    }
                    if (maxVehicleRatio > 0f) {
                        prevClosestVehicleWidthRatio = maxVehicleRatio
                        prevVehicleSampleTime = now
                    } else if (now - prevVehicleSampleTime > 1500) {
                        prevClosestVehicleWidthRatio = 0f
                    }

                    runOnUiThread {
                        detectedVehicleCount = vehicles
                        detectedPersonCount = realPersonCount
                        applyUiPrefs()

                        if (overlayItems.isNotEmpty()) {
                            plateOverlay.updateBoxes(overlayItems)
                            mainHandler.removeCallbacks(clearOverlayRunnable)
                            mainHandler.postDelayed(clearOverlayRunnable, 1200)
                        }

                        if (realPersonCount > 0 && currentSpeedKmh <= 35) {
                            plateOverlay.updatePedestrianZone(true, true)
                            showAlertBanner("👤 YAYA / İNSAN TESPİT EDİLDİ ($realPersonCount)")
                            if (now - lastPedestrianAlertTime > 4000) {
                                lastPedestrianAlertTime = now
                                speak("Ön bölgede yaya tespit edildi")
                            }
                        } else if (rapidClosing && now - lastClosingAlertTime > 3500) {
                            lastClosingAlertTime = now
                            showAlertBanner("⚠ ÖNDEKİ ARACA HIZLI YAKLAŞMA!")
                            speak("Öndeki araca dikkat")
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
                        val watch = prefs.getWatchlist()
                        val items = candidates.indices.map { idx ->
                            val p = candidates[idx]
                            val wRatio = widths[idx]
                            val isWatch = watch.contains(p.replace(" ", "")) || watch.contains(p)
                            val c = proximityColorForRatio(wRatio * 1.8f, isWatch)
                            DetectedPlateItem(p, boxes[idx], wRatio, isWatch, c)
                        }
                        runOnUiThread { onMultiplePlatesDetected(items) }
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

    private fun onMultiplePlatesDetected(items: List<DetectedPlateItem>) {
        val now = System.currentTimeMillis()
        val primary = items.maxByOrNull { it.widthRatio } ?: items.first()
        val city = TurkishCities.getCity(primary.plate)

        val overlayLabel = if (items.size > 1) {
            "${items.size} Araç: ${items.joinToString(", ") { it.plate }}"
        } else {
            if (city.isNotEmpty()) "${primary.plate} ($city)" else primary.plate
        }

        plateOverlay.updateDetection(primary.rect, overlayLabel, primary.isWatchlisted, primary.color)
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

        val tvLim = TextView(this).apply {
            text = "Hız Limiti Uyarısı (km/s):"
        }
        val etLimit = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(prefs.speedLimit.toString())
        }

        val tvSens = TextView(this).apply {
            text = "Yaya / Mesafe Hassasiyeti:"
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
                applyUiPrefs()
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
