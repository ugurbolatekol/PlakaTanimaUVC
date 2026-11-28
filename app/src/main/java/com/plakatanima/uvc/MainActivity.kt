package com.plakatanima.uvc

import android.Manifest
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.*
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Rational
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.serenegiant.usb.IFrameCallback
import com.serenegiant.usb.UVCCamera
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener, TextToSpeech.OnInitListener {

    private lateinit var surfaceView: SurfaceView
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

    private lateinit var prefs: AppPrefs
    private var cameraHelper: ICameraHelper? = null
    private var locationManager: LocationManager? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val historyList = LinkedList<String>()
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
    private var previewWidth = 1280
    private var previewHeight = 720

    @Volatile
    private var latestNv21Frame: ByteArray? = null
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
        initUvcCamera()
        startGpsSpeed()
        scanAndSelectAttachedUsbCamera()
    }

    private val uvcStateCallback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            if (!isVideoUsbDevice(device)) return
            runOnUiThread {
                tvCameraStatus.text = "● USB kamera algılandı (${device.productName ?: "UVC"})..."
            }
            cameraHelper?.selectDevice(device)
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            runOnUiThread { tvCameraStatus.text = "● USB cihaz açılıyor..." }
            cameraHelper?.openCamera()
            mainHandler.postDelayed({
                try {
                    cameraHelper?.startPreview()
                    surfaceView.holder.surface?.let {
                        if (it.isValid) cameraHelper?.addSurface(it, false)
                    }
                } catch (_: Exception) {}
            }, 600)
        }

        override fun onCameraOpen(device: UsbDevice) {
            val size = cameraHelper?.previewSize
            if (size != null) {
                previewWidth = size.width
                previewHeight = size.height
            }
            cameraHelper?.startPreview()
            surfaceView.holder.surface?.let {
                if (it.isValid) cameraHelper?.addSurface(it, false)
            }
            cameraHelper?.setFrameCallback(IFrameCallback { frame ->
                handleUvcFrame(frame, previewWidth, previewHeight)
            }, UVCCamera.PIXEL_FORMAT_NV21)

            runOnUiThread {
                tvCameraStatus.text = "● USB AKTİF (${previewWidth}x${previewHeight})"
            }
        }

        override fun onCameraClose(device: UsbDevice) {
            runOnUiThread { tvCameraStatus.text = "● USB kamera kapatıldı" }
        }

        override fun onDeviceClose(device: UsbDevice) {}

        override fun onDetach(device: UsbDevice) {
            if (isVideoUsbDevice(device)) {
                runOnUiThread { tvCameraStatus.text = "● USB kamera çıkarıldı" }
            }
        }

        override fun onCancel(device: UsbDevice) {
            runOnUiThread { tvCameraStatus.text = "● USB izni reddedildi" }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = AppPrefs(this)
        tts = TextToSpeech(this, this)

        surfaceView = findViewById(R.id.surfaceView)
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

        applyUiPrefs()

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

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                try {
                    cameraHelper?.addSurface(holder.surface, false)
                } catch (_: Exception) {}
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                try {
                    cameraHelper?.removeSurface(holder.surface)
                } catch (_: Exception) {}
            }
        })

        initUvcCamera()

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startGpsSpeed()
            scanAndSelectAttachedUsbCamera()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    override fun onResume() {
        super.onResume()
        initUvcCamera()
        cameraHelper?.setStateCallback(uvcStateCallback)
        scanAndSelectAttachedUsbCamera()
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            cameraHelper?.closeCamera()
        } catch (_: Exception) {}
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
        tvAdasBadge.text = "HAFİF ADAS: $sensText"
    }

    private fun initUvcCamera() {
        if (cameraHelper != null) return
        cameraHelper = CameraHelper().apply {
            setStateCallback(uvcStateCallback)
        }
    }

    private fun isVideoUsbDevice(dev: UsbDevice): Boolean {
        val nameLower = (dev.productName ?: "").lowercase(Locale.ROOT)
        if (nameLower.contains("audio") || nameLower.contains("mic") || nameLower.contains("sound")) {
            return false
        }
        if (dev.deviceClass == UsbConstants.USB_CLASS_VIDEO) return true
        for (i in 0 until dev.interfaceCount) {
            val cls = dev.getInterface(i).interfaceClass
            if (cls == UsbConstants.USB_CLASS_VIDEO) return true
        }
        return nameLower.contains("cam") || nameLower.contains("uvc") || nameLower.contains("dvr") || nameLower.contains("fvision")
    }

    private fun scanAndSelectAttachedUsbCamera() {
        val helper = cameraHelper ?: return
        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val devices = usbManager.deviceList?.values?.toList().orEmpty()
        val videoDevice = devices.firstOrNull { isVideoUsbDevice(it) }

        if (videoDevice != null) {
            runOnUiThread {
                tvCameraStatus.text = "● USB kamera bulundu (${videoDevice.productName ?: "UVC"}), bağlanıyor..."
            }
            helper.selectDevice(videoDevice)
        } else {
            val summary = devices.joinToString(", ") { it.productName ?: "USB#${it.deviceId}" }
            runOnUiThread {
                tvCameraStatus.text = if (summary.isEmpty()) {
                    "● USB kamera bekleniyor..."
                } else {
                    "● Video USB bulunamadı ($summary)"
                }
            }
        }
    }

    private fun handleUvcFrame(frame: ByteBuffer, width: Int, height: Int) {
        val now = System.currentTimeMillis()
        if (now - lastAnalyzedTime < 420 || !isProcessing.compareAndSet(false, true)) {
            return
        }
        lastAnalyzedTime = now

        try {
            val bytes = ByteArray(frame.remaining())
            frame.get(bytes)
            latestNv21Frame = bytes

            checkLowSpeedPedestrianMotion(bytes, width, height)

            val image = InputImage.fromByteArray(bytes, width, height, 0, InputImage.IMAGE_FORMAT_NV21)
            val roiLeft = (width * 0.15f).toInt()
            val roiRight = (width * 0.85f).toInt()
            val roiTop = (height * 0.22f).toInt()
            val roiBottom = (height * 0.86f).toInt()

            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    var foundAnyPlate = false
                    for (block in visionText.textBlocks) {
                        val box = block.boundingBox ?: continue
                        val cx = box.centerX()
                        val cy = box.centerY()
                        if (cx !in roiLeft..roiRight || cy !in roiTop..roiBottom) continue

                        val plate = TurkishPlateParser.parse(block.text)
                        if (plate != null) {
                            foundAnyPlate = true
                            val scaleX = plateOverlay.width.toFloat() / width.toFloat()
                            val scaleY = plateOverlay.height.toFloat() / height.toFloat()
                            val mappedRect = RectF(
                                box.left * scaleX - 10f,
                                box.top * scaleY - 6f,
                                box.right * scaleX + 10f,
                                box.bottom * scaleY + 6f
                            )
                            val plateWidthRatio = box.width().toFloat() / width.toFloat()
                            runOnUiThread { onPlateDetected(plate, mappedRect, plateWidthRatio) }
                            break
                        }
                    }

                    if (!foundAnyPlate && wasStoppedWithPlate && currentSpeedKmh <= 2) {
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
                }
        } catch (_: Exception) {
            isProcessing.set(false)
        }
    }

    private fun checkLowSpeedPedestrianMotion(nv21: ByteArray, w: Int, h: Int) {
        if (currentSpeedKmh > 15) {
            prevPedSamples = null
            runOnUiThread { plateOverlay.updatePedestrianZone(false, false) }
            return
        }

        val startX = (w * 0.22f).toInt()
        val endX = (w * 0.78f).toInt()
        val startY = (h * 0.56f).toInt()
        val endY = (h * 0.90f).toInt()
        val step = 12

        val cols = (endX - startX) / step
        val rows = (endY - startY) / step
        if (cols <= 0 || rows <= 0 || nv21.size < w * h) return

        val samples = IntArray(cols * rows)
        var idx = 0
        var y = startY
        while (y < endY && idx < samples.size) {
            var x = startX
            while (x < endX && idx < samples.size) {
                samples[idx++] = nv21[y * w + x].toInt() and 0xFF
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

    private fun onPlateDetected(plate: String, rect: RectF, plateWidthRatio: Float) {
        val now = System.currentTimeMillis()
        lastPlateSeenTime = now
        if (currentSpeedKmh <= 2) wasStoppedWithPlate = true

        val city = TurkishCities.getCity(plate)
        val watchlist = prefs.getWatchlist()
        val isWatchlisted = watchlist.contains(plate.replace(" ", "")) || watchlist.contains(plate)

        plateOverlay.updateDetection(rect, if (city.isNotEmpty()) "$plate ($city)" else plate, isWatchlisted)
        mainHandler.removeCallbacks(clearOverlayRunnable)
        mainHandler.postDelayed(clearOverlayRunnable, 1800)

        val nowStr = timeFormat.format(Date())
        plateCardContainer.visibility = View.VISIBLE
        tvDetectedPlate.text = plate
        tvPlateCity.text = city.ifEmpty { "TÜRKİYE" }
        tvPlateTime.text = "Son Tespit: $nowStr"

        val closeThreshold = when (prefs.adasSensitivity) {
            0 -> 0.24f
            2 -> 0.15f
            else -> 0.19f
        }
        if (currentSpeedKmh >= 40 && plateWidthRatio > closeThreshold) {
            showAlertBanner("⚠ YAKIN TAKİP MESAFESİ!")
            speak("Takip mesafesine dikkat")
        }

        if (plate != lastPlateText) {
            lastPlateText = plate
            val line = if (city.isNotEmpty()) "$nowStr • $plate ($city)" else "$nowStr • $plate"
            historyList.addFirst(line)
            if (historyList.size > 5) historyList.removeLast()
            tvHistory.text = historyList.joinToString("\n")
            appendPlateLog(plate, city, currentSpeedKmh)

            if (isWatchlisted) {
                showAlertBanner("🚨 TAKİP LİSTESİ: $plate")
                speak("Takip listesindeki araç tespit edildi")
                if (prefs.autoSnapWatchlist) {
                    captureEvidenceSnapshot(plate)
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
        val nv21 = latestNv21Frame
        if (nv21 == null) {
            Toast.makeText(this, "Kamera görüntüsü henüz hazır değil", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, previewWidth, previewHeight, null)
            val baos = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, previewWidth, previewHeight), 85, baos)
            val jpegBytes = baos.toByteArray()
            val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
                .copy(Bitmap.Config.ARGB_8888, true)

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
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos)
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
            "Kanıt Fotoğrafı: $snapCount adet\nKlasör: Android/data/com.plakatanima.uvc/files/Pictures\n\n" +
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
            text = "TS10 Açılışında Otomatik Başlat"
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
            != PackageManager.PERMISSION_GRANTED) return
        try {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
        } catch (_: Exception) {}
    }

    override fun onLocationChanged(location: Location) {
        currentSpeedKmh = (location.speed * 3.6f).roundToInt()
        tvSpeed.text = currentSpeedKmh.toString()
        tvGpsBadge.text = "GPS: AKTİF | SD DVR: OTO"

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
        cameraHelper?.release()
        cameraHelper = null
        recognizer.close()
        tts?.stop()
        tts?.shutdown()
    }
}
