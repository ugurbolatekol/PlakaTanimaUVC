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
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener, TextToSpeech.OnInitListener {

    data class DetectedPlateItem(
        val plate: String,
        val rect: RectF,
        val widthRatio: Float,
        val isWatchlisted: Boolean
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
    private val historyList = LinkedList<String>()
    private val recentLoggedPlates = HashMap<String, Long>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val fullDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
    private val mainHandler = Handler(Looper.getMainLooper())

    private val isProcessing = AtomicBoolean(false)
    private var lastAnalyzedTime = 0L
    private var lastPlateText = ""
    private var lastPlateSeenTime = 0L
    private var wasStoppedWithPlate = false
    private var lastAlertSpokenTime = 0L
    private var lastSpeedAlertTime = 0L
    private var lastPedAlertTime = 0L

    private var currentSpeedKmh = 0
    private val zoomLevels = listOf(1.0f, 1.5f, 2.0f)
    private var zoomIndex = 0
    private var prevPedSamples: IntArray? = null

    private val clearOverlayRunnable = Runnable {
        plateOverlay.updateDetection(null, null, false)
    }

    private val hideBannerRunnable = Runnable {
        tvAlertBanner.visibility = View.GONE
        plateOverlay.updatePedestrianZone(currentSpeedKmh <= 15, false)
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

        applyUiPrefs()

        btnZoom.setOnClickListener {
            zoomIndex = (zoomIndex + 1) % zoomLevels.size
            val z = zoomLevels[zoomIndex]
            boundCamera?.cameraControl?.setZoomRatio(z)
            btnZoom.text = "🔍 ${z}x"
            updateBadges()
        }

        findViewById<Button>(R.id.btnSnapshot).setOnClickListener {
            captureEvidenceSnapshot(lastPlateText.ifEmpty { "MANUEL" })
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

    private fun applyUiPrefs() {
        tvSpeedLimitSign.text = prefs.speedLimit.toString()
        nightModeOverlay.visibility = if (prefs.nightMode) View.VISIBLE else View.GONE
        val sensText = when (prefs.adasSensitivity) {
            0 -> "DÜŞÜK"
            2 -> "YÜKSEK"
            else -> "ORTA"
        }
        tvAdasBadge.text = "ADAS: $sensText"
    }

    private fun updateBadges() {
        val gpsText = if (tvGpsBadge.text.contains("AKTİF")) "GPS: AKTİF" else "GPS: ARANIYOR"
        tvGpsBadge.text = "$gpsText | ZOOM: ${zoomLevels[zoomIndex]}x"
    }

    private fun startPhoneCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            tvCameraStatus.text = "● Kamera izni bekleniyor..."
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
                tvCameraStatus.text = "● ARKA KAMERA AKTİF (ÇOKLU PLAKA)"
            } catch (e: Exception) {
                tvCameraStatus.text = "● Kamera hatası: ${e.message}"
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
            checkPedestrianMotionFromPlane(imageProxy)

            val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
            val imgW = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
            val imgH = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

            val roiLeft = (imgW * 0.05f).toInt()
            val roiRight = (imgW * 0.95f).toInt()
            val roiTop = (imgH * 0.15f).toInt()
            val roiBottom = (imgH * 0.92f).toInt()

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
                    } else if (wasStoppedWithPlate && currentSpeedKmh <= 2) {
                        if (System.currentTimeMillis() - lastPlateSeenTime > 2000) {
                            wasStoppedWithPlate = false
                            runOnUiThread {
                                showAlertBanner("🚗 ÖNDEKİ ARAÇ HAREKETLENDİ")
                                speak("Öndeki araç hareketlendi")
                            }
                        }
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

    private fun checkPedestrianMotionFromPlane(imageProxy: ImageProxy) {
        if (currentSpeedKmh > 15) {
            prevPedSamples = null
            runOnUiThread { plateOverlay.updatePedestrianZone(false, false) }
            return
        }

        val yPlane = imageProxy.planes[0]
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val w = imageProxy.width
        val h = imageProxy.height

        val startX = (w * 0.22f).toInt()
        val endX = (w * 0.78f).toInt()
        val startY = (h * 0.56f).toInt()
        val endY = (h * 0.90f).toInt()
        val step = 14

        val cols = (endX - startX) / step
        val rows = (endY - startY) / step
        if (cols <= 0 || rows <= 0) return

        val samples = IntArray(cols * rows)
        var idx = 0
        var y = startY
        while (y < endY && idx < samples.size) {
            var x = startX
            while (x < endX && idx < samples.size) {
                val pos = y * rowStride + x
                if (pos < buffer.limit()) {
                    samples[idx++] = buffer.get(pos).toInt() and 0xFF
                }
                x += step
            }
            y += step
        }

        val prev = prevPedSamples
        prevPedSamples = samples
        if (prev == null || prev.size != samples.size) {
            runOnUiThread { plateOverlay.updatePedestrianZone(true, false) }
            return
        }

        var changed = 0
        for (i in samples.indices) {
            if (abs(samples[i] - prev[i]) > 38) changed++
        }
        val ratio = changed.toFloat() / samples.size.toFloat()
        val threshold = when (prefs.adasSensitivity) {
            0 -> 0.22f
            2 -> 0.10f
            else -> 0.15f
        }

        val now = System.currentTimeMillis()
        if (ratio > threshold && now - lastPedAlertTime > 4000) {
            lastPedAlertTime = now
            runOnUiThread {
                plateOverlay.updatePedestrianZone(true, true)
                showAlertBanner("⚠ DİKKAT: YAYA / HAREKET ALGILANDI")
                speak("Dikkat, ön bölgede hareketlilik var")
            }
        } else {
            runOnUiThread { plateOverlay.updatePedestrianZone(true, false) }
        }
    }

    private fun onMultiplePlatesDetected(items: List<DetectedPlateItem>) {
        val now = System.currentTimeMillis()
        lastPlateSeenTime = now
        if (currentSpeedKmh <= 2) wasStoppedWithPlate = true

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

        val tvLim = TextView(this).apply { text = "Hız Limiti Uyarısı (km/s):" }
        val etLimit = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(prefs.speedLimit.toString())
        }

        val tvSens = TextView(this).apply {
            text = "ADAS / Yaya Hassasiyeti:"
            setPadding(0, 16, 0, 0)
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
            setPadding(0, 16, 0, 0)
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
        tvGpsBadge.text = "GPS: AKTİF | ZOOM: ${zoomLevels[zoomIndex]}x"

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
        tts?.stop()
        tts?.shutdown()
    }
}
