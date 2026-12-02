package com.pococam

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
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
    private lateinit var modePhoto: TextView
    private lateinit var modeVideo: TextView
    private lateinit var recTime: TextView

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lens = CameraSelector.LENS_FACING_BACK
    private var videoMode = false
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
        buildUi()
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (need.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) startCamera()
        else permLauncher.launch(need)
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

        focusRing = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), accent); setColor(Color.TRANSPARENT) }
            visibility = View.GONE
        }
        root.addView(focusRing, FrameLayout.LayoutParams(dp(72), dp(72)))

        // Bar atas
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(36), dp(16), dp(8)) }
        val flashBtn = label("⚡︎ Off", 15f); val timerBtn = label("⏱ Off", 15f); val ratioBtn = label("4:3", 15f); val setBtn = label("⚙︎", 20f)
        listOf(flashBtn, timerBtn, ratioBtn, setBtn).forEach { top.addView(it, LinearLayout.LayoutParams(0, dp(40), 1f)) }
        root.addView(top, lp(-1, -2, Gravity.TOP))
        flashBtn.setOnClickListener {
            flash = when (flash) { ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO; ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON; else -> ImageCapture.FLASH_MODE_OFF }
            flashBtn.text = "⚡︎ " + when (flash) { ImageCapture.FLASH_MODE_AUTO -> "Auto"; ImageCapture.FLASH_MODE_ON -> "On"; else -> "Off" }
            flashBtn.setTextColor(if (flash == 0 + ImageCapture.FLASH_MODE_OFF) Color.WHITE else accent)
            imageCapture?.flashMode = flash
        }
        timerBtn.setOnClickListener {
            timerSec = when (timerSec) { 0 -> 3; 3 -> 10; else -> 0 }
            timerBtn.text = "⏱ " + if (timerSec == 0) "Off" else "${timerSec}s"
            timerBtn.setTextColor(if (timerSec == 0) Color.WHITE else accent)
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
        chip("Mirror selfie: On") { mirror = !mirror; it.text = "Mirror selfie: " + if (mirror) "On" else "Off" }
        root.addView(settingsPanel, lp(dp(230), -2, Gravity.TOP or Gravity.END, 0, 90, 12, 0))

        recTime = label("", 15f).apply { background = round(Color.RED, 8); setPadding(dp(10), dp(3), dp(10), dp(3)); visibility = View.GONE }
        root.addView(recTime, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 90))
        timerText = label("", 96f).apply { visibility = View.GONE }
        root.addView(timerText, lp(-2, -2, Gravity.CENTER))

        // Kontrol bawah
        evBar = SeekBar(this).apply { progressTintList = android.content.res.ColorStateList.valueOf(accent); thumbTintList = progressTintList; visibility = View.INVISIBLE }
        root.addView(evBar, lp(-1, dp(32), Gravity.BOTTOM, 40, 0, 40, 250))

        zoomLabel = label("1.0×", 13f, accent).apply { background = round(Color.parseColor("#66000000"), 14); setPadding(dp(10), dp(3), dp(10), dp(3)) }
        root.addView(zoomLabel, lp(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 215))
        zoomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; background = round(Color.parseColor("#66000000"), 24); setPadding(dp(6), dp(4), dp(6), dp(4)) }
        root.addView(zoomRow, lp(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 160))

        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        modePhoto = label("FOTO", 14f, accent).apply { setPadding(dp(18), dp(6), dp(18), dp(6)) }
        modeVideo = label("VIDEO", 14f, Color.WHITE).apply { setPadding(dp(18), dp(6), dp(18), dp(6)) }
        modes.addView(modePhoto); modes.addView(modeVideo)
        root.addView(modes, lp(-1, -2, Gravity.BOTTOM, 0, 0, 0, 112))
        modePhoto.setOnClickListener { setMode(false) }; modeVideo.setOnClickListener { setMode(true) }

        shutter = FrameLayout(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(4), Color.WHITE); setColor(Color.TRANSPARENT) } }
        shutterInner = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) } }
        shutter.addView(shutterInner, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        root.addView(shutter, lp(dp(76), dp(76), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 24))
        shutter.setOnClickListener { onShutter() }

        thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = round(Color.DKGRAY, 10); clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND }
        root.addView(thumb, lp(dp(52), dp(52), Gravity.BOTTOM or Gravity.START, 36, 0, 0, 36))
        val flip = label("⟲", 28f).apply { background = round(Color.parseColor("#55FFFFFF"), 26) }
        root.addView(flip, lp(dp(52), dp(52), Gravity.BOTTOM or Gravity.END, 0, 0, 36, 36))
        flip.setOnClickListener {
            lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK; bindUseCases()
        }
        setContentView(root)
        setupGestures()
    }

    private fun setMode(video: Boolean) {
        videoMode = video
        modePhoto.setTextColor(if (video) Color.WHITE else accent); modeVideo.setTextColor(if (video) accent else Color.WHITE)
        (shutterInner.background as GradientDrawable).setColor(if (video) Color.RED else Color.WHITE)
        bindUseCases()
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

    // ---------- Kamera ----------
    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bindUseCases() }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases() {
        val p = provider ?: return
        p.unbindAll()
        val sel = CameraSelector.Builder().requireLensFacing(lens).build()
        val rs = androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
            .setAspectRatioStrategy(androidx.camera.core.resolutionselector.AspectRatioStrategy(ratio, androidx.camera.core.resolutionselector.AspectRatioStrategy.FALLBACK_RULE_AUTO))
            .setResolutionStrategy(androidx.camera.core.resolutionselector.ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()
        val prev = Preview.Builder().setResolutionSelector(rs).build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        imageCapture = ImageCapture.Builder().setCaptureMode(quality).setResolutionSelector(rs).setFlashMode(flash).build()
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(vq, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))).build()
        videoCapture = VideoCapture.withOutput(recorder)
        try {
            camera = if (videoMode) p.bindToLifecycle(this, sel, prev, videoCapture) else p.bindToLifecycle(this, sel, prev, imageCapture)
        } catch (e: Exception) {
            camera = p.bindToLifecycle(this, sel, prev, imageCapture)
        }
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
        if (videoMode) { toggleRecording(); return }
        if (timerSec == 0) { takePhoto(); return }
        object : android.os.CountDownTimer(timerSec * 1000L, 1000) {
            override fun onTick(ms: Long) { timerText.visibility = View.VISIBLE; timerText.text = ((ms + 999) / 1000).toString() }
            override fun onFinish() { timerText.visibility = View.GONE; takePhoto() }
        }.start()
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
        root.foreground = android.graphics.drawable.ColorDrawable(Color.BLACK)
        root.postDelayed({ root.foreground = null }, 80)
        ic.takePicture(out, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { thumb.setImageURI(r.savedUri) }
            override fun onError(e: ImageCaptureException) { Toast.makeText(this@MainActivity, "Gagal: ${e.message}", Toast.LENGTH_SHORT).show() }
        })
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
