package com.example.pococam

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.pococam.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var torchOn = false
    private var videoMode = false
    private var isScaling = false

    // Fitur tambahan
    private var look = Look.NATURAL
    private var frameOn = false
    private var timerSeconds = 0
    private var gridOn = false
    private var levelOn = false
    private var videoQualityIndex = 1 // 0 = 4K, 1 = FHD, 2 = HD

    private val handler = Handler(Looper.getMainLooper())
    private var countdown: Runnable? = null
    private val worker = Executors.newSingleThreadExecutor()

    // Mode Pro
    private var evLower = 0
    private var evStep = 0f
    private var isoRange: Range<Int>? = null
    private var shutterRange: Range<Long>? = null
    private var manualOn = false
    private var isoValue = 400
    private var shutterNs = 16_666_667L
    private var wbIndex = 0

    private val sensorManager by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private val levelListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val ax = event.values[0].toDouble()
            val ay = event.values[1].toDouble()
            val az = event.values[2]
            val angle = Math.toDegrees(atan2(-ax, ay)).toFloat()
            binding.levelView.setAngle(angle, abs(az) < 7f)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val requiredPermissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // TextureView dibutuhkan agar filter bisa terlihat langsung di preview.
        binding.viewFinder.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        binding.viewFinder.previewStreamState.observe(this) { state ->
            if (state == PreviewView.StreamState.STREAMING) applyPreviewFilter()
        }

        binding.btnShutter.setOnClickListener { onShutterClicked() }
        binding.btnSwitch.setOnClickListener { switchCamera() }
        binding.btnFlash.setOnClickListener { toggleTorch() }
        binding.btnModePhoto.setOnClickListener { setMode(video = false) }
        binding.btnModeVideo.setOnClickListener { setMode(video = true) }

        setupOptionButtons()
        setupProPanel()
        setMode(video = false)
        updateOptionLabels()

        if (hasCameraPermission()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, requiredPermissions, REQUEST_CODE_PERMISSIONS)
        }
    }

    // ---------- Izin ----------

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (hasCameraPermission()) {
                startCamera()
            } else {
                Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    // ---------- Kamera ----------

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            cameraProvider = providerFuture.get()
            bindUseCases()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases() {
        val provider = cameraProvider ?: return

        val preview = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3).build().also {
            it.setSurfaceProvider(binding.viewFinder.surfaceProvider)
        }

        imageCapture = ImageCapture.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()

        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(
                    VIDEO_QUALITIES[videoQualityIndex],
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                )
            )
            .build()
        videoCapture = VideoCapture.withOutput(recorder)

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, selector, preview, imageCapture, videoCapture
            )
            setupGestures()
            observeZoom()
            val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
            if (!hasFlash) torchOn = false
            camera?.cameraControl?.enableTorch(torchOn)
            binding.btnFlash.visibility = if (hasFlash) View.VISIBLE else View.GONE
            updateFlashIcon()
        } catch (e: Exception) {
            if (videoQualityIndex == 0) {
                // 4K tidak didukung bersama preview + foto: kembali ke FHD.
                videoQualityIndex = 1
                updateOptionLabels()
                Toast.makeText(this, "4K tidak didukung, kembali ke FHD", Toast.LENGTH_SHORT).show()
                bindUseCases()
            } else {
                Toast.makeText(this, "Gagal membuka kamera: ${e.message}", Toast.LENGTH_LONG).show()
            }
            return
        }

        try {
            refreshProRanges()
        } catch (e: Exception) {
            // Perangkat tidak menyediakan data Pro: kontrol manual dinonaktifkan.
            isoRange = null
            shutterRange = null
            binding.seekIso.isEnabled = false
            binding.seekShutter.isEnabled = false
        }
        applyProOptions()
    }

    private fun switchCamera() {
        if (activeRecording != null) return
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        bindUseCases()
    }

    private fun toggleTorch() {
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        if (!hasFlash) return
        torchOn = !torchOn
        camera?.cameraControl?.enableTorch(torchOn)
        updateFlashIcon()
    }

    private fun updateFlashIcon() {
        binding.btnFlash.setImageResource(if (torchOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
        binding.btnFlash.imageTintList = ContextCompat.getColorStateList(
            this, if (torchOn) R.color.accent else R.color.white
        )
    }

    private fun setMode(video: Boolean) {
        if (activeRecording != null) return
        videoMode = video
        binding.btnModePhoto.setTextColor(
            ContextCompat.getColor(this, if (video) R.color.white_dim else R.color.accent)
        )
        binding.btnModeVideo.setTextColor(
            ContextCompat.getColor(this, if (video) R.color.accent else R.color.white_dim)
        )
        binding.btnShutter.backgroundTintList = ContextCompat.getColorStateList(
            this, if (video) R.color.record_red else R.color.white
        )
    }

    // ---------- Tombol opsi (filter, bingkai, timer, grid, level, kualitas video) ----------

    private fun setupOptionButtons() {
        binding.btnFilter.setOnClickListener {
            val all = Look.values()
            look = all[(look.ordinal + 1) % all.size]
            applyPreviewFilter()
            updateOptionLabels()
        }
        binding.btnFrame.setOnClickListener {
            frameOn = !frameOn
            updateOptionLabels()
        }
        binding.btnTimer.setOnClickListener {
            timerSeconds = when (timerSeconds) {
                0 -> 3
                3 -> 10
                else -> 0
            }
            updateOptionLabels()
        }
        binding.btnGrid.setOnClickListener {
            gridOn = !gridOn
            binding.gridOverlay.visibility = if (gridOn) View.VISIBLE else View.GONE
            updateOptionLabels()
        }
        binding.btnLevel.setOnClickListener {
            levelOn = !levelOn
            binding.levelView.visibility = if (levelOn) View.VISIBLE else View.GONE
            if (levelOn) registerLevelSensor() else unregisterLevelSensor()
            updateOptionLabels()
        }
        binding.btnQuality.setOnClickListener {
            if (activeRecording != null) return@setOnClickListener
            videoQualityIndex = (videoQualityIndex + 1) % VIDEO_QUALITIES.size
            updateOptionLabels()
            bindUseCases()
        }
        binding.btnPro.setOnClickListener {
            val show = binding.proPanel.visibility != View.VISIBLE
            binding.proPanel.visibility = if (show) View.VISIBLE else View.GONE
            styleChip(binding.btnPro, show)
        }
    }

    private fun updateOptionLabels() {
        binding.btnFilter.text = "Filter: ${look.label}"
        binding.btnFrame.text = "Bingkai: ${if (frameOn) "ON" else "OFF"}"
        binding.btnTimer.text = "Timer: ${if (timerSeconds == 0) "OFF" else "${timerSeconds}s"}"
        binding.btnGrid.text = "Grid: ${if (gridOn) "ON" else "OFF"}"
        binding.btnLevel.text = "Level: ${if (levelOn) "ON" else "OFF"}"
        binding.btnQuality.text = "Video: ${VIDEO_QUALITY_LABELS[videoQualityIndex]}"

        styleChip(binding.btnFilter, look != Look.NATURAL)
        styleChip(binding.btnFrame, frameOn)
        styleChip(binding.btnTimer, timerSeconds > 0)
        styleChip(binding.btnGrid, gridOn)
        styleChip(binding.btnLevel, levelOn)
        styleChip(binding.btnQuality, videoQualityIndex == 0)
    }

    /** Chip aktif berwarna aksen kuning, nonaktif putih. */
    private fun styleChip(view: TextView, active: Boolean) {
        view.setTextColor(ContextCompat.getColor(this, if (active) R.color.accent else R.color.white))
    }

    private fun applyPreviewFilter() {
        val textureView = findTextureView(binding.viewFinder) ?: return
        val matrix = look.colorMatrix()
        if (matrix == null) {
            textureView.setLayerPaint(null)
        } else {
            val paint = Paint()
            paint.colorFilter = ColorMatrixColorFilter(matrix)
            textureView.setLayerPaint(paint)
        }
    }

    private fun findTextureView(view: View): TextureView? {
        if (view is TextureView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findTextureView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    // ---------- Level (sensor) ----------

    private fun registerLevelSensor() {
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager.registerListener(levelListener, accel, SensorManager.SENSOR_DELAY_UI)
    }

    private fun unregisterLevelSensor() {
        sensorManager.unregisterListener(levelListener)
    }

    override fun onResume() {
        super.onResume()
        if (levelOn) registerLevelSensor()
    }

    override fun onPause() {
        super.onPause()
        unregisterLevelSensor()
    }

    // ---------- Mode Pro ----------

    private fun setupProPanel() {
        binding.seekEv.setOnSeekBarChangeListener(seekListener { progress ->
            val index = evLower + progress
            camera?.cameraControl?.setExposureCompensationIndex(index)
            binding.tvEv.text = String.format(Locale.US, "EV %+.1f", index * evStep)
        })

        binding.seekIso.setOnSeekBarChangeListener(seekListener { progress ->
            isoValue = isoFromProgress(progress)
            binding.tvIso.text = "ISO $isoValue"
            applyProOptions()
        })

        binding.seekShutter.setOnSeekBarChangeListener(seekListener { progress ->
            shutterNs = shutterFromProgress(progress)
            binding.tvShutter.text = shutterLabel(shutterNs)
            applyProOptions()
        })

        binding.btnManual.setOnClickListener {
            manualOn = !manualOn
            binding.btnManual.text = "Manual: ${if (manualOn) "ON" else "OFF"}"
            styleChip(binding.btnManual, manualOn)
            binding.seekIso.isEnabled = manualOn && isoRange != null
            binding.seekShutter.isEnabled = manualOn && shutterRange != null
            if (manualOn) syncManualSeekbars()
            applyProOptions()
        }

        binding.btnWb.setOnClickListener {
            wbIndex = (wbIndex + 1) % WB_MODES.size
            binding.btnWb.text = "WB: ${WB_MODES[wbIndex].first}"
            styleChip(binding.btnWb, wbIndex != 0)
            applyProOptions()
        }
    }

    private fun seekListener(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
    }

    /** Baca rentang EV / ISO / rana dari kamera yang sedang aktif. */
    private fun refreshProRanges() {
        val info = camera?.cameraInfo ?: return

        val state = info.exposureState
        if (state.isExposureCompensationSupported) {
            val range = state.exposureCompensationRange
            evLower = range.lower
            evStep = state.exposureCompensationStep.toFloat()
            binding.seekEv.isEnabled = true
            binding.seekEv.max = range.upper - range.lower
            binding.seekEv.progress = state.exposureCompensationIndex - range.lower
            binding.tvEv.text = String.format(Locale.US, "EV %+.1f", state.exposureCompensationIndex * evStep)
        } else {
            binding.seekEv.isEnabled = false
        }

        val c2 = Camera2CameraInfo.from(info)
        isoRange = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        shutterRange = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)

        binding.seekIso.isEnabled = manualOn && isoRange != null
        binding.seekShutter.isEnabled = manualOn && shutterRange != null
        syncManualSeekbars()
    }

    private fun isoBounds(): Pair<Int, Int>? {
        val r = isoRange ?: return null
        val lo = r.lower
        val hi = minOf(r.upper, 3200)
        return if (lo < hi) Pair(lo, hi) else null
    }

    private fun isoFromProgress(progress: Int): Int {
        val (lo, hi) = isoBounds() ?: return isoValue
        val ratio = hi.toDouble() / lo.toDouble()
        return (lo * ratio.pow(progress / 100.0)).roundToInt()
    }

    private fun progressFromIso(iso: Int): Int {
        val (lo, hi) = isoBounds() ?: return 0
        val clamped = iso.coerceIn(lo, hi)
        val ratio = hi.toDouble() / lo.toDouble()
        return (Math.log(clamped.toDouble() / lo.toDouble()) / Math.log(ratio) * 100.0).roundToInt()
    }

    private fun shutterBounds(): Pair<Long, Long>? {
        val r = shutterRange ?: return null
        val lo = maxOf(r.lower, 125_000L)          // paling cepat 1/8000
        val hi = minOf(r.upper, 500_000_000L)       // paling lambat 1/2 detik (handheld)
        return if (lo < hi) Pair(lo, hi) else null
    }

    private fun shutterFromProgress(progress: Int): Long {
        val (lo, hi) = shutterBounds() ?: return shutterNs
        val ratio = hi.toDouble() / lo.toDouble()
        return (lo * ratio.pow(progress / 100.0)).toLong()
    }

    private fun progressFromShutter(ns: Long): Int {
        val (lo, hi) = shutterBounds() ?: return 0
        val clamped = ns.coerceIn(lo, hi)
        val ratio = hi.toDouble() / lo.toDouble()
        return (Math.log(clamped.toDouble() / lo.toDouble()) / Math.log(ratio) * 100.0).roundToInt()
    }

    private fun syncManualSeekbars() {
        isoBounds()?.let { (lo, hi) ->
            isoValue = isoValue.coerceIn(lo, hi)
            binding.seekIso.progress = progressFromIso(isoValue)
        }
        shutterBounds()?.let { (lo, hi) ->
            shutterNs = shutterNs.coerceIn(lo, hi)
            binding.seekShutter.progress = progressFromShutter(shutterNs)
        }
        binding.tvIso.text = if (isoBounds() != null) "ISO $isoValue" else "ISO -"
        binding.tvShutter.text = if (shutterBounds() != null) shutterLabel(shutterNs) else "Rana -"
    }

    private fun shutterLabel(ns: Long): String =
        if (ns >= 500_000_000L) {
            String.format(Locale.US, "%.1fs", ns / 1e9)
        } else {
            "1/" + (1e9 / ns).roundToInt()
        }

    /** Terapkan white balance dan (bila Manual ON) ISO + kecepatan rana lewat Camera2. */
    private fun applyProOptions() {
        val cam = camera ?: return
        try {
            val builder = CaptureRequestOptions.Builder()
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, WB_MODES[wbIndex].second)
            if (manualOn) {
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF
                )
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isoValue)
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
            }
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(builder.build())
        } catch (e: Exception) {
            Toast.makeText(this, "Mode Pro tidak didukung: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Zoom & tap fokus ----------

    private fun setupGestures() {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isScaling = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val zoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                    camera?.cameraControl?.setZoomRatio(zoom * detector.scaleFactor)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    isScaling = false
                }
            }
        )

        binding.viewFinder.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !isScaling &&
                event.pointerCount == 1 && event.eventTime - event.downTime < 300
            ) {
                focusAt(event.x, event.y)
                view.performClick()
            }
            true
        }
    }

    private fun observeZoom() {
        camera?.cameraInfo?.zoomState?.observe(this) { state ->
            binding.tvZoom.text = String.format(Locale.US, "%.1fx", state.zoomRatio)
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val point = binding.viewFinder.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        camera?.cameraControl?.startFocusAndMetering(action)

        val ring = binding.focusRing
        ring.x = x - ring.width / 2f
        ring.y = y - ring.height / 2f
        ring.visibility = View.VISIBLE
        ring.alpha = 1f
        ring.animate().alpha(0f).setDuration(800).withEndAction {
            ring.visibility = View.INVISIBLE
        }.start()
    }

    // ---------- Shutter, timer, tombol volume ----------

    private fun onShutterClicked() {
        // Ketuk lagi saat hitung mundur = batal.
        if (countdown != null) {
            cancelCountdown()
            return
        }
        val stoppingVideo = videoMode && activeRecording != null
        if (timerSeconds > 0 && !stoppingVideo) {
            startCountdown(timerSeconds) { performCapture() }
        } else {
            performCapture()
        }
    }

    private fun performCapture() {
        if (videoMode) toggleRecording() else takePhoto()
    }

    private fun startCountdown(seconds: Int, onDone: () -> Unit) {
        var left = seconds
        binding.tvTimer.visibility = View.VISIBLE
        val tick = object : Runnable {
            override fun run() {
                if (left <= 0) {
                    binding.tvTimer.visibility = View.GONE
                    countdown = null
                    onDone()
                    return
                }
                binding.tvTimer.text = left.toString()
                left--
                handler.postDelayed(this, 1000)
            }
        }
        countdown = tick
        handler.post(tick)
    }

    private fun cancelCountdown() {
        countdown?.let { handler.removeCallbacks(it) }
        countdown = null
        binding.tvTimer.visibility = View.GONE
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.repeatCount == 0) binding.btnShutter.performClick()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------- Foto ----------

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = SimpleDateFormat(FILENAME_FORMAT, Locale.US)
            .format(System.currentTimeMillis())

        val needsProcessing = look != Look.NATURAL || frameOn
        if (!needsProcessing) {
            savePhotoDirect(capture, name)
            return
        }

        val chosenLook = look
        val chosenFrame = frameOn
        val temp = File.createTempFile("cap_", ".jpg", cacheDir)
        val options = ImageCapture.OutputFileOptions.Builder(temp).build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    worker.execute {
                        val ok = try {
                            PhotoProcessor.process(
                                this@MainActivity, temp, chosenLook, chosenFrame, "IMG_$name"
                            )
                        } catch (t: Throwable) {
                            false
                        }
                        temp.delete()
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                if (ok) R.string.photo_saved else R.string.photo_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    temp.delete()
                    Toast.makeText(this@MainActivity, R.string.photo_failed, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun savePhotoDirect(capture: ImageCapture, name: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PocoCam")
        }

        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, R.string.photo_saved, Toast.LENGTH_SHORT).show()
                }

                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, R.string.photo_failed, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    // ---------- Video ----------

    private fun toggleRecording() {
        val capture = videoCapture ?: return

        val current = activeRecording
        if (current != null) {
            current.stop()
            activeRecording = null
            return
        }

        val name = SimpleDateFormat(FILENAME_FORMAT, Locale.US)
            .format(System.currentTimeMillis())

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/PocoCam")
        }

        val options = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        var pending = capture.output.prepareRecording(this, options)
        if (hasAudioPermission()) pending = pending.withAudioEnabled()

        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    binding.btnShutter.animate().scaleX(0.55f).scaleY(0.55f).setDuration(150).start()
                }
                is VideoRecordEvent.Finalize -> {
                    activeRecording = null
                    binding.btnShutter.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                    if (event.hasError()) {
                        Toast.makeText(this, R.string.video_failed, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, R.string.video_saved, Toast.LENGTH_SHORT).show()
                    }
                }
                else -> Unit
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelCountdown()
        activeRecording?.stop()
        activeRecording = null
        worker.shutdown()
    }

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 10
        private const val FILENAME_FORMAT = "yyyyMMdd_HHmmss"

        private val VIDEO_QUALITIES = listOf(Quality.UHD, Quality.FHD, Quality.HD)
        private val VIDEO_QUALITY_LABELS = listOf("4K", "FHD", "HD")

        private val WB_MODES = listOf(
            "Auto" to CaptureRequest.CONTROL_AWB_MODE_AUTO,
            "Siang" to CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
            "Mendung" to CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
            "Lampu" to CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
            "TL" to CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
        )
    }
}
