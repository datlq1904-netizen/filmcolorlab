package com.filmcolorlab.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.RggbChannelVector
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.LifecycleOwner
import com.filmcolorlab.engine.ImageProcessor
import com.filmcolorlab.model.CameraManualSettings
import com.filmcolorlab.model.SceneDrAnalysis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

class CameraManager(private val context: Context) : SensorEventListener {

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null

    private val _horizonRollDegrees = MutableStateFlow(0f)
    val horizonRollDegrees: StateFlow<Float> = _horizonRollDegrees

    private val _isPhoneFlat = MutableStateFlow(false)
    val isPhoneFlat: StateFlow<Boolean> = _isPhoneFlat

    // Smooth UI rotation angle (0f, 90f, -90f, 180f) so camera icons, labels & horizon stay upright in landscape
    private val _uiRotationDegrees = MutableStateFlow(0f)
    val uiRotationDegrees: StateFlow<Float> = _uiRotationDegrees

    private val _sceneDr = MutableStateFlow(SceneDrAnalysis())
    val sceneDr: StateFlow<SceneDrAnalysis> = _sceneDr

    private var filteredAx = 0f
    private var filteredAy = 9.8f
    private var filteredAz = 0f
    private var frameThrottle = 0
    @Volatile private var currentTargetRotation: Int = Surface.ROTATION_0

    private val orientationListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            val rotation = when (orientation) {
                in 45..134 -> Surface.ROTATION_270   // Landscape right
                in 135..224 -> Surface.ROTATION_180  // Portrait upside down
                in 225..314 -> Surface.ROTATION_90   // Landscape left
                else -> Surface.ROTATION_0           // Portrait
            }
            if (rotation != currentTargetRotation) {
                currentTargetRotation = rotation
                _uiRotationDegrees.value = when (rotation) {
                    Surface.ROTATION_90 -> 90f    // Landscape left (top of phone on left)
                    Surface.ROTATION_270 -> -90f  // Landscape right (top of phone on right)
                    Surface.ROTATION_180 -> 180f  // Upside-down portrait
                    else -> 0f                    // Portrait upright
                }
            }
        }
    }

    fun startSensors() {
        val gravity = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gravity?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
    }

    fun stopSensors() {
        sensorManager.unregisterListener(this)
        orientationListener.disable()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GRAVITY || event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val alpha = 0.16f
            filteredAx += alpha * (event.values[0] - filteredAx)
            filteredAy += alpha * (event.values[1] - filteredAy)
            filteredAz += alpha * (event.values[2] - filteredAz)

            val flat = abs(filteredAz) > 8.8f
            _isPhoneFlat.value = flat
            if (!flat) {
                val rawDeg = Math.toDegrees(atan2(filteredAx.toDouble(), filteredAy.toDouble())).toFloat()
                // Snap to nearest 90° cardinal axis (0, ±90, ±180) so level is 0.0° in BOTH portrait and landscape!
                val nearestCardinal = (rawDeg / 90f).roundToInt() * 90f
                var relativeRoll = rawDeg - nearestCardinal
                if (relativeRoll > 180f) relativeRoll -= 360f
                if (relativeRoll < -180f) relativeRoll += 360f
                _horizonRollDegrees.value = relativeRoll.coerceIn(-45f, 45f)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @OptIn(ExperimentalCamera2Interop::class)
    fun bindToOpenGlSurface(
        lifecycleOwner: LifecycleOwner,
        surfaceTexture: SurfaceTexture,
        lensFacing: Int = CameraSelector.LENS_FACING_BACK
    ) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider

            // High-resolution 4:3 selector for crisp live viewfinder
            val previewResSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                )
                .build()

            // Full-resolution 4:3 selector for razor-sharp photo capture
            val captureResSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()

            val preview = Preview.Builder()
                .setResolutionSelector(previewResSelector)
                .build().also { p ->
                    p.setSurfaceProvider(ContextCompat.getMainExecutor(context)) { request ->
                        val res = request.resolution
                        surfaceTexture.setDefaultBufferSize(res.width, res.height)
                        val surface = Surface(surfaceTexture)
                        request.provideSurface(surface, cameraExecutor) {
                            surface.release()
                        }
                    }
                }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(98)
                .setResolutionSelector(captureResSelector)
                .build()

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build().also { ia ->
                    ia.setAnalyzer(cameraExecutor) { proxy ->
                        analyzeFrame(proxy)
                    }
                }

            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            provider.unbindAll()
            val boundCam = provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture, analysis)
            camera = boundCam

            // Enable OEM ISP high-quality sharpening, denoising, and continuous autofocus
            val c2Control = Camera2CameraControl.from(boundCam.cameraControl)
            c2Control.setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                    .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    .build()
            )
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            frameThrottle++
            if (frameThrottle % 8 != 0) return
            val bmp = proxy.toBitmap()
            _sceneDr.value = ImageProcessor.analyzeSceneDynamicRange(bmp)
            bmp.recycle()
        } catch (_: Exception) {
        } finally {
            proxy.close()
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun applyManualSettings(settings: CameraManualSettings) {
        val cam = camera ?: return
        val c2Control = Camera2CameraControl.from(cam.cameraControl)

        val expState = cam.cameraInfo.exposureState
        if (expState.isExposureCompensationSupported && !settings.isManualMode) {
            val step = expState.exposureCompensationStep.toFloat().coerceAtLeast(0.01f)
            val index = (settings.evCompensation / step).toInt()
                .coerceIn(expState.exposureCompensationRange.lower, expState.exposureCompensationRange.upper)
            cam.cameraControl.setExposureCompensationIndex(index)
        }

        val builder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, settings.aeLocked)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
            .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)

        if (settings.isManualMode) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, settings.iso.coerceIn(50, 12800))
            builder.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, settings.shutterSpeedNs.coerceIn(100_000L, 1_000_000_000L))
        } else {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }

        if (settings.kelvin != 5500) {
            val gains = kelvinToRggb(settings.kelvin)
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_GAINS, gains)
        } else {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        }

        c2Control.setCaptureRequestOptions(builder.build())
    }

    fun tapToFocus(normX: Float, normY: Float, lockAf: Boolean) {
        val cam = camera ?: return
        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
        val point = factory.createPoint(normX, normY)
        val actionBuilder = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
        if (lockAf) actionBuilder.disableAutoCancel()
        cam.cameraControl.startFocusAndMetering(actionBuilder.build())
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun captureHighResBitmap(onCaptured: (Bitmap) -> Unit, onError: (Throwable) -> Unit) {
        val cap = imageCapture ?: return onError(IllegalStateException("Camera not bound"))
        val shotOrientation = currentTargetRotation
        cap.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    // Step 1: Decode raw pixels & extract authoritative sensor-to-portrait rotation
                    val (rawBmp, sensorToPortraitDeg) = if (image.format == ImageFormat.JPEG) {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val exifDeg = runCatching {
                            val exif = ExifInterface(ByteArrayInputStream(bytes))
                            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                                else -> image.imageInfo.rotationDegrees
                            }
                        }.getOrDefault(image.imageInfo.rotationDegrees)
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?: error("JPEG decode returned null")
                        Pair(bmp, exifDeg)
                    } else {
                        Pair(image.toBitmap(), image.imageInfo.rotationDegrees)
                    }

                    // Step 2: Add physical hold-angle delta so photo is ALWAYS upright in 0/90/180/270
                    val physicalDeltaDeg = when (shotOrientation) {
                        Surface.ROTATION_90 -> -90   // Held landscape left (top of phone on left)
                        Surface.ROTATION_270 -> 90   // Held landscape right (top of phone on right)
                        Surface.ROTATION_180 -> 180  // Held upside down
                        else -> 0                    // Held portrait upright
                    }
                    val totalRotation = ((sensorToPortraitDeg + physicalDeltaDeg) % 360 + 360) % 360

                    val oriented = orientAndScaleForGpu(rawBmp, totalRotation, maxLongEdge = 3840)
                    if (oriented !== rawBmp) rawBmp.recycle()
                    onCaptured(oriented)
                } catch (e: Exception) {
                    onError(e)
                } finally {
                    image.close()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                onError(exception)
            }
        })
    }

    private fun orientAndScaleForGpu(src: Bitmap, rotationDeg: Int, maxLongEdge: Int): Bitmap {
        val longEdge = max(src.width, src.height)
        val scale = if (longEdge > maxLongEdge) maxLongEdge.toFloat() / longEdge else 1f
        if (rotationDeg == 0 && scale >= 0.999f) return src
        val matrix = Matrix().apply {
            if (scale < 0.999f) postScale(scale, scale)
            if (rotationDeg != 0) postRotate(rotationDeg.toFloat())
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun supportsRawDng(): Boolean {
        val cam = camera ?: return false
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        val caps = info.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        return caps?.contains(android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
    }

    private fun kelvinToRggb(kelvin: Int): RggbChannelVector {
        val t = (kelvin.coerceIn(2200, 9500) - 5500f) / 4000f
        val r = (1.6f + t * 0.7f).coerceIn(0.8f, 3.0f)
        val b = (1.6f - t * 0.7f).coerceIn(0.8f, 3.0f)
        return RggbChannelVector(r, 1.0f, 1.0f, b)
    }

    fun release() {
        stopSensors()
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
    }
}
