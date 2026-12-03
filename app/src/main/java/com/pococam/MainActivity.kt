package com.pococam

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.util.Size
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var preview: PreviewView
    private lateinit var gridView: GridView
    private lateinit var zoomLabel: TextView
    private lateinit var zoomRow: LinearLayout
    private lateinit var shutter: FrameLayout
    private lateinit var shutterInner: View
    private lateinit var timerText: TextView
    private lateinit var focusRing: View
    private lateinit var evBar: SeekBar
    private lateinit var thumb: ImageView
    private lateinit var settingsPanel: LinearLayout
    private lateinit var recTime: TextView
    private lateinit var flashBtn: IconView
    private lateinit var timerBtn: IconView
    private lateinit var histView: HistogramView
    private lateinit var levelView: LevelView
    private lateinit var busyLabel: TextView
    private val modeLabels = mutableMapOf<Mode, TextView>()

    private enum class Mode { NIGHT, PORTRAIT, PHOTO, VIDEO }
    private var mode = Mode.PHOTO
    @Volatile private var busy = false
    private var showHist = true
    private var showLevel = true
    private var analysisBound = false
    private var frameCount = 0

    private val io = Executors.newSingleThreadExecutor()
    private val work = Executors.newSingleThreadExecutor()
    private val analysisExec = Executors.newSingleThreadExecutor()
    private val segmenter by lazy {
        Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
    }
    private lateinit var sensors: SensorManager
    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) { if (showLevel) levelView.update(e.values[0], e.values[1], e.values[2]) }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lens = CameraSelector.LENS_FACING_BACK
    private var flash = ImageCapture.FLASH_MODE_OFF
    private var timerSec = 0
    private var ratio = AspectRatio.RATIO_4_3
    private var showGrid = true
    private var quality = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
    private var vq = Quality.FHD
    private var mirror = true
    private var zoomAnim: ValueAnimator? = null
    private val accent = Color.parseColor("#FFD60A")

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.CAMERA] == true) startCamera() else finish()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.statusBarColor = Color.TRANSPARENT
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        buildUi()
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (need.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) startCamera()
        else permLauncher.launch(need)
    }

    override fun onResume() {
        super.onResume()
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() { sensors.unregisterListener(sensorListener); super.onPause() }

    override fun onDestroy() {
        io.shutdown(); work.shutdown(); analysisExec.shutdown()
        try { segmenter.close() } catch (ignored: Throwable) {}
        super.onDestroy()
    }

    // ---------- UI (gaya iOS) ----------
    private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
    private fun label(t: String, size: Float = 14f, c: Int = Color.WHITE) = TextView(this).apply {
        text = t; textSize = size; setTextColor(c); gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun lp(w: Int, h: Int, g: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        FrameLayout.LayoutParams(w, h, g).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        root.addView(preview, lp(-1, -1, Gravity.CENTER))
        gridView = GridView(this); root.addView(gridView, lp(-1, -1, Gravity.CENTER))
        levelView = LevelView(this); root.addView(levelView, lp(-1, -1, Gravity.CENTER))
        histView = HistogramView(this)
        root.addView(histView, lp(dp(96), dp(44), Gravity.TOP or Gravity.START, 16, 92, 0, 0))

        focusRing = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), accent); setColor(Color.TRANSPARENT) }
            visibility = View.GONE
        }
        root.addView(focusRing, FrameLayout.LayoutParams(dp(72), dp(72)))

        // Bar atas
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(36), dp(16), dp(8)) }
        flashBtn = IconView(this).apply { show(IconView.Icon.FLASH_OFF) }
        timerBtn = IconView(this).apply { show(IconView.Icon.TIMER) }
        val ratioBtn = label("4:3", 15f)
        val setBtn = IconView(this).apply { show(IconView.Icon.GEAR) }
        listOf<View>(flashBtn, timerBtn, ratioBtn, setBtn).forEach { top.addView(it, LinearLayout.LayoutParams(0, dp(40), 1f)) }
        root.addView(top, lp(-1, -2, Gravity.TOP))
        flashBtn.setOnClickListener {
            flash = when (flash) { ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO; ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON; else -> ImageCapture.FLASH_MODE_OFF }
            flashBtn.show(
                when (flash) { ImageCapture.FLASH_MODE_AUTO -> IconView.Icon.FLASH_AUTO; ImageCapture.FLASH_MODE_ON -> IconView.Icon.FLASH_ON; else -> IconView.Icon.FLASH_OFF },
                if (flash == ImageCapture.FLASH_MODE_OFF) Color.WHITE else accent
            )
            if (mode != Mode.NIGHT) imageCapture?.flashMode = flash
        }
        timerBtn.setOnClickListener {
            timerSec = when (timerSec) { 0 -> 3; 3 -> 10; else -> 0 }
            timerBtn.show(IconView.Icon.TIMER, if (timerSec == 0) Color.WHITE else accent, if (timerSec == 0) null else timerSec.toString())
        }
        ratioBtn.setOnClickListener {
            ratio = if (ratio == AspectRatio.RATIO_4_3) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
            ratioBtn.text = if (ratio == AspectRatio.RATIO_4_3) "4:3" else "16:9"; bindUseCases()
        }
        setBtn.setOnClickListener { settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

        // Panel pengaturan
        settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; background = round(Color.parseColor("#E61C1C1E"), 18); setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun chip(text: String, onTap: (TextView) -> Unit) = label(text, 15f).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12)); setOnClickListener { onTap(this) }; settingsPanel.addView(this)
        }
        chip("Grid: On") { showGrid = !showGrid; gridView.visibility = if (showGrid) View.VISIBLE else View.INVISIBLE; it.text = "Grid: " + if (showGrid) "On" else "Off" }
        chip("Kualitas foto: Maksimal") {
            quality = if (quality == ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            it.text = "Kualitas foto: " + if (quality == ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY) "Maksimal" else "Cepat"; bindUseCases()
        }
        chip("Video: 1080p") {
            vq = when (vq) { Quality.FHD -> Quality.UHD; Quality.UHD -> Quality.HD; else -> Quality.FHD }
            it.text = "Video: " + when (vq) { Quality.UHD -> "4K"; Quality.HD -> "720p"; else -> "1080p" }; bindUseCases()
        }
        chip("Histogram: On") {
            showHist = !showHist; it.text = "Histogram: " + if (showHist) "On" else "Off"
            histView.visibility = if (showHist && analysisBound) View.VISIBLE else View.GONE
        }
        chip("Level: On") {
            showLevel = !showLevel; it.text = "Level: " + if (showLevel) "On" else "Off"
            levelView.visibility = if (showLevel) View.VISIBLE else View.GONE
        }
        chip("Mirror selfie: On") { mirror = !mirror; it.text = "Mirror selfie: " + if (mirror) "On" else "Off" }
        root.addView(settingsPanel, lp(dp(230), -2, Gravity.TOP or Gravity.END, 0, 90, 12, 0))

        recTime = label("", 15f).apply { background = round(Color.RED, 8); setPadding(dp(10), dp(3), dp(10), dp(3)); visibility = View.GONE }
        root.addView(recTime, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 90))
        timerText = label("", 96f).apply { visibility = View.GONE }
        root.addView(timerText, lp(-2, -2, Gravity.CENTER))
        busyLabel = label("", 15f).apply { background = round(Color.parseColor("#AA000000"), 16); setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE }
        root.addView(busyLabel, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 150))

        // Kontrol bawah
        evBar = SeekBar(this).apply { progressTintList = android.content.res.ColorStateList.valueOf(accent); thumbTintList = progressTintList; visibility = View.INVISIBLE }
        root.addView(evBar, lp(-1, dp(32), Gravity.BOTTOM, 40, 0, 40, 250))

        zoomLabel = label("1.0×", 13f, accent).apply { background = round(Color.parseColor("#66000000"), 14); setPadding(dp(10), dp(3), dp(10), dp(3)) }
        root.addView(zoomLabel, lp(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 215))
        zoomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; background = round(Color.parseColor("#66000000"), 24); setPadding(dp(6), dp(4), dp(6), dp(4)) }
        root.addView(zoomRow, lp(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 160))

        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf(Mode.NIGHT to "MALAM", Mode.PORTRAIT to "POTRET", Mode.PHOTO to "FOTO", Mode.VIDEO to "VIDEO").forEach { (m, t) ->
            val tv = label(t, 13f, Color.WHITE).apply { setPadding(dp(12), dp(6), dp(12), dp(6)) }
            tv.setOnClickListener { setMode(m) }
            modeLabels[m] = tv; modes.addView(tv)
        }
        root.addView(modes, lp(-1, -2, Gravity.BOTTOM, 0, 0, 0, 112))

        shutter = FrameLayout(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(4), Color.WHITE); setColor(Color.TRANSPARENT) } }
        shutterInner = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) } }
        shutter.addView(shutterInner, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        root.addView(shutter, lp(dp(76), dp(76), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 24))
        shutter.setOnClickListener { onShutter() }

        thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = round(Color.DKGRAY, 10); clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND }
        root.addView(thumb, lp(dp(52), dp(52), Gravity.BOTTOM or Gravity.START, 36, 0, 0, 36))
        val flip = IconView(this).apply { show(IconView.Icon.FLIP); background = round(Color.parseColor("#55FFFFFF"), 26) }
        root.addView(flip, lp(dp(52), dp(52), Gravity.BOTTOM or Gravity.END, 0, 0, 36, 36))
        flip.setOnClickListener {
            lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK; bindUseCases()
        }
        setContentView(root)
        updateModeUi()
        setupGestures()
    }

    private fun setMode(m: Mode) {
        if (busy || recording != null) return
        mode = m
        updateModeUi()
        when (m) {
            Mode.PORTRAIT -> Toast.makeText(this, "Potret: arahkan ke orang", Toast.LENGTH_SHORT).show()
            Mode.NIGHT -> Toast.makeText(this, "Malam: tahan ponsel stabil ±3 detik", Toast.LENGTH_SHORT).show()
            else -> {}
        }
        bindUseCases()
    }

    private fun updateModeUi() {
        modeLabels.forEach { (k, v) -> v.setTextColor(if (k == mode) accent else Color.WHITE) }
        (shutterInner.background as GradientDrawable).setColor(if (mode == Mode.VIDEO) Color.RED else Color.WHITE)
    }

    // ---------- Gestur: pinch zoom + tap fokus ----------
    private fun setupGestures() {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomAnim?.cancel()
                val z = camera?.cameraInfo?.zoomState?.value ?: return true
                camera?.cameraControl?.setZoomRatio((z.zoomRatio * d.scaleFactor).coerceIn(z.minZoomRatio, z.maxZoomRatio)); return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean { settingsPanel.visibility = View.GONE; focusAt(e.x, e.y); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val z = camera?.cameraInfo?.zoomState?.value ?: return true
                animateZoom(if (z.zoomRatio < 1.9f) 2f else 1f); return true
            }
        })
        preview.setOnTouchListener { _, e -> scale.onTouchEvent(e); if (!scale.isInProgress) tap.onTouchEvent(e); true }
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val pt = preview.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).setAutoCancelDuration(5, TimeUnit.SECONDS).build())
        focusRing.x = x - dp(36); focusRing.y = y - dp(36); focusRing.visibility = View.VISIBLE
        focusRing.scaleX = 1.4f; focusRing.scaleY = 1.4f; focusRing.alpha = 1f
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(200).withEndAction { focusRing.animate().alpha(0f).setStartDelay(900).setDuration(300).start() }.start()
        val r = cam.cameraInfo.exposureState.exposureCompensationRange
        if (r.upper != 0) {
            evBar.visibility = View.VISIBLE; evBar.max = r.upper - r.lower; evBar.progress = -r.lower
            evBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, u: Boolean) { cam.cameraControl.setExposureCompensationIndex(p + r.lower) }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
    }

    private fun animateZoom(target: Float) {
        val z = camera?.cameraInfo?.zoomState?.value ?: return
        val to = target.coerceIn(z.minZoomRatio, z.maxZoomRatio)
        zoomAnim?.cancel()
        zoomAnim = ValueAnimator.ofFloat(z.zoomRatio, to).apply {
            duration = 450; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { camera?.cameraControl?.setZoomRatio(it.animatedValue as Float) }; start()
        }
    }

    private val histogramAnalyzer = ImageAnalysis.Analyzer { img ->
        try {
            if (showHist && (++frameCount % 3 == 0)) {
                val plane = img.planes[0]
                val buf = plane.buffer
                val rs = plane.rowStride; val ps = plane.pixelStride
                val bins = IntArray(64)
                var y = 0
                while (y < img.height) {
                    var x = 0
                    while (x < img.width) { bins[(buf.get(y * rs + x * ps).toInt() and 0xFF) shr 2]++; x += 3 }
                    y += 3
                }
                histView.post { histView.setBins(bins) }
            }
        } finally { img.close() }
    }

    // ---------- Kamera ----------
    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bindUseCases() }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases() {
        val p = provider ?: return
        p.unbindAll()
        val sel = CameraSelector.Builder().requireLensFacing(lens).build()
        val aspect = AspectRatioStrategy(ratio, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        val rs = ResolutionSelector.Builder().setAspectRatioStrategy(aspect)
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()
        // Mode Malam/Potret cukup ~12MP: lebih cepat dan hemat memori
        val rsProc = ResolutionSelector.Builder().setAspectRatioStrategy(aspect)
            .setResolutionStrategy(ResolutionStrategy(Size(4032, 3024), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
        val proc = mode == Mode.NIGHT || mode == Mode.PORTRAIT
        val prev = Preview.Builder().setResolutionSelector(rs).build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        val ic = ImageCapture.Builder()
            .setCaptureMode(if (mode == Mode.NIGHT) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else quality)
            .setResolutionSelector(if (proc) rsProc else rs)
            .setFlashMode(if (mode == Mode.NIGHT) ImageCapture.FLASH_MODE_OFF else flash).build()
        imageCapture = ic
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(vq, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))).build()
        val vc = VideoCapture.withOutput(recorder)
        videoCapture = vc
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(480, 360), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build().also { it.setAnalyzer(analysisExec, histogramAnalyzer) }
        val main: UseCase = if (mode == Mode.VIDEO) vc else ic
        analysisBound = true
        camera = try {
            p.bindToLifecycle(this, sel, prev, main, analysis)
        } catch (e: Exception) {
            analysisBound = false
            try { p.unbindAll(); p.bindToLifecycle(this, sel, prev, main) }
            catch (e2: Exception) { p.unbindAll(); p.bindToLifecycle(this, sel, prev, ic) }
        }
        histView.visibility = if (showHist && analysisBound) View.VISIBLE else View.GONE
        camera?.cameraInfo?.zoomState?.observe(this) { z ->
            zoomLabel.text = String.format("%.1f×", z.zoomRatio); rebuildZoomPills(z.minZoomRatio, z.maxZoomRatio, z.zoomRatio)
        }
        evBar.visibility = View.INVISIBLE
    }

    private var pillsKey = ""
    private fun rebuildZoomPills(min: Float, max: Float, cur: Float) {
        val steps = listOf(min.coerceAtLeast(0.5f), 1f, 2f, 5f, 10f).filter { it in min..max }.distinct()
        val key = steps.joinToString()
        if (key != pillsKey) {
            pillsKey = key; zoomRow.removeAllViews()
            steps.forEach { s ->
                zoomRow.addView(label(if (s % 1f == 0f) "${s.toInt()}" else "$s", 13f).apply {
                    tag = s; setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { animateZoom(s) }
                })
            }
        }
        for (i in 0 until zoomRow.childCount) {
            val v = zoomRow.getChildAt(i) as TextView; val s = v.tag as Float
            val sel = Math.abs(cur - s) < 0.15f
            v.setTextColor(if (sel) accent else Color.WHITE); v.background = if (sel) round(Color.parseColor("#88000000"), 18) else null
        }
    }

    // ---------- Ambil foto / video ----------
    private fun onShutter() {
        if (busy) return
        if (mode == Mode.VIDEO) { toggleRecording(); return }
        if (timerSec == 0) { capture(); return }
        busy = true
        object : android.os.CountDownTimer(timerSec * 1000L, 1000) {
            override fun onTick(ms: Long) { timerText.visibility = View.VISIBLE; timerText.text = ((ms + 999) / 1000).toString() }
            override fun onFinish() { timerText.visibility = View.GONE; busy = false; capture() }
        }.start()
    }

    private fun capture() {
        when (mode) {
            Mode.PHOTO -> takePhoto()
            Mode.PORTRAIT -> takePortrait()
            Mode.NIGHT -> takeNight()
            Mode.VIDEO -> {}
        }
    }

    private fun flashEffect() {
        root.foreground = android.graphics.drawable.ColorDrawable(Color.BLACK)
        root.postDelayed({ root.foreground = null }, 80)
    }

    private fun setBusy(text: String?) {
        busy = text != null
        runOnUiThread { busyLabel.text = text ?: ""; busyLabel.visibility = if (text != null) View.VISIBLE else View.GONE }
    }

    private fun done(uri: Uri?, msg: String) = runOnUiThread {
        setBusy(null)
        if (uri != null) thumb.setImageURI(uri)
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun fail(msg: String) = runOnUiThread {
        setBusy(null)
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun saveBitmap(bmp: Bitmap, prefix: String): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, prefix + System.currentTimeMillis())
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/PocoCam")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return uri
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "POCO_" + System.currentTimeMillis())
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/PocoCam")
        }
        val meta = ImageCapture.Metadata().apply { isReversedHorizontal = mirror && lens == CameraSelector.LENS_FACING_FRONT }
        val out = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv).setMetadata(meta).build()
        flashEffect()
        ic.takePicture(out, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { thumb.setImageURI(r.savedUri) }
            override fun onError(e: ImageCaptureException) { Toast.makeText(this@MainActivity, "Gagal: ${e.message}", Toast.LENGTH_SHORT).show() }
        })
    }

    // ---------- Mode Potret ----------
    private fun takePortrait() {
        val ic = imageCapture ?: return
        setBusy("Potret · memproses…")
        flashEffect()
        val flip = mirror && lens == CameraSelector.LENS_FACING_FRONT
        ic.takePicture(io, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val frame = try { Effects.grab(image) } catch (t: Throwable) { null } finally { image.close() }
                if (frame == null) { fail("Gagal mengambil foto"); return }
                work.execute { processPortrait(frame, flip) }
            }
            override fun onError(e: ImageCaptureException) { fail("Gagal: ${e.message}") }
        })
    }

    private fun processPortrait(frame: Frame, flip: Boolean) {
        try {
            val src = Effects.decode(frame, 2560, flip)
            val input = InputImage.fromBitmap(Effects.smallForSegmentation(src), 0)
            segmenter.process(input)
                .addOnSuccessListener { mask ->
                    val mw = mask.width; val mh = mask.height
                    val buf = mask.buffer
                    buf.rewind()
                    val conf = FloatArray(mw * mh) { buf.getFloat() }
                    work.execute { finishPortrait(src, conf, mw, mh) }
                }
                .addOnFailureListener { e -> work.execute { savePlain(src, "Segmentasi gagal (${e.message}), disimpan tanpa blur") } }
        } catch (t: Throwable) { fail("Gagal: ${t.message}") }
    }

    private fun finishPortrait(src: Bitmap, conf: FloatArray, mw: Int, mh: Int) {
        try {
            val res = Effects.portrait(src, conf, mw, mh)
            if (res == null) { savePlain(src, "Tidak ada orang terdeteksi, disimpan tanpa blur"); return }
            val uri = saveBitmap(res, "POCO_PORTRAIT_")
            res.recycle(); src.recycle()
            done(uri, "Potret tersimpan")
        } catch (t: Throwable) { fail("Gagal: ${t.message}") }
    }

    private fun savePlain(src: Bitmap, msg: String) {
        try { val uri = saveBitmap(src, "POCO_"); src.recycle(); done(uri, msg) }
        catch (t: Throwable) { fail("Gagal: ${t.message}") }
    }

    // ---------- Mode Malam ----------
    private fun takeNight() {
        val ic = imageCapture ?: return
        val cam = camera ?: return
        val total = 6
        val flip = mirror && lens == CameraSelector.LENS_FACING_FRONT
        val es = cam.cameraInfo.exposureState
        val oldEv = es.exposureCompensationIndex
        val step = es.exposureCompensationStep.toFloat()
        if (es.isExposureCompensationSupported && step > 0f) {
            val r = es.exposureCompensationRange
            cam.cameraControl.setExposureCompensationIndex(Math.round(1.5f / step).coerceIn(r.lower, r.upper).coerceAtLeast(oldEv))
        }
        val frames = ArrayList<Frame>()
        setBusy("Malam 1/$total · tahan stabil")
        fun restoreEv() { cam.cameraControl.setExposureCompensationIndex(oldEv) }
        fun next() {
            if (frames.size >= total) {
                restoreEv()
                setBusy("Malam · menggabungkan…")
                work.execute { processNight(frames, flip) }
                return
            }
            ic.takePicture(io, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val f = try { Effects.grab(image) } catch (t: Throwable) { null } finally { image.close() }
                    runOnUiThread {
                        if (f == null) { restoreEv(); fail("Gagal mengambil foto"); return@runOnUiThread }
                        frames.add(f)
                        if (frames.size < total) setBusy("Malam ${frames.size + 1}/$total · tahan stabil")
                        next()
                    }
                }
                override fun onError(e: ImageCaptureException) { runOnUiThread { restoreEv(); fail("Gagal: ${e.message}") } }
            })
        }
        root.postDelayed({ next() }, 700) // beri waktu AE menyesuaikan
    }

    private fun processNight(frames: List<Frame>, flip: Boolean) {
        try {
            val merger = Effects.NightMerger()
            var used = 0
            for (f in frames) {
                val b = Effects.decode(f, 2048, flip)
                if (merger.add(b)) used++
                b.recycle()
            }
            val out = merger.finish()
            if (out == null) { fail("Gagal menggabungkan frame"); return }
            val uri = saveBitmap(out, "POCO_NIGHT_")
            out.recycle()
            done(uri, "Malam tersimpan ($used frame digabung)")
        } catch (t: Throwable) { fail("Gagal: ${t.message}") }
    }

    private fun toggleRecording() {
        val cur = recording
        if (cur != null) { cur.stop(); recording = null; return }
        val vc = videoCapture ?: return
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "POCO_" + System.currentTimeMillis())
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/PocoCam")
        }
        val opts = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
        var pending = vc.output.prepareRecording(this, opts)
        if (PermissionChecker.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PermissionChecker.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> { recTime.visibility = View.VISIBLE; (shutterInner.layoutParams as FrameLayout.LayoutParams).apply { width = dp(30); height = dp(30) }; shutterInner.requestLayout() }
                is VideoRecordEvent.Status -> { val s = ev.recordingStats.recordedDurationNanos / 1_000_000_000; recTime.text = String.format("● %02d:%02d", s / 60, s % 60) }
                is VideoRecordEvent.Finalize -> {
                    recTime.visibility = View.GONE; (shutterInner.layoutParams as FrameLayout.LayoutParams).apply { width = dp(60); height = dp(60) }; shutterInner.requestLayout()
                    if (!ev.hasError()) thumb.setImageURI(ev.outputResults.outputUri)
                }
            }
        }
    }

    inner class GridView(c: android.content.Context) : View(c) {
        private val p = Paint().apply { color = Color.argb(110, 255, 255, 255); strokeWidth = 2f }
        override fun onDraw(c: Canvas) {
            for (i in 1..2) { c.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), p); c.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, p) }
        }
    }
}
