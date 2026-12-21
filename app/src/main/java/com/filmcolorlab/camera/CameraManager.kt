package com.filmcolorlab.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.RggbChannelVector
import android.util.Range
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
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.filmcolorlab.engine.ImageProcessor
import com.filmcolorlab.model.CameraManualSettings
import com.filmcolorlab.model.SceneDrAnalysis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import kotlin.math.atan2

/**
 * Bridges CameraX with Camera2 Interop for pro manual photography:
 * - OpenGL SurfaceTexture binding for 60fps Live Film Simulation
 * - AE Lock, AF Lock, EV Compensation (-3..+3), Manual ISO, Shutter Speed, WB Kelvin
 * - Live RGB Histogram & Auto-Match Lighting DR Analyzer
 * - Hardware Horizon Level Sensor
 */
class CameraManager(private val context: Context) : SensorEventListener {

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null

    private val _horizonRollDegrees = MutableStateFlow(0f)
    val horizonRollDegrees: StateFlow<Float> = _horizonRollDegrees

    private val _sceneDr = MutableStateFlow(SceneDrAnalysis())
    val sceneDr: StateFlow<SceneDrAnalysis> = _sceneDr

    private var frameThrottle = 0

    fun startSensors() {
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stopSensors() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val ax = event.values[0]
            val ay = event.values[1]
            val angleDeg = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
            _horizonRollDegrees.value = angleDeg
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun bindToOpenGlSurface(
        lifecycleOwner: LifecycleOwner,
        surfaceTexture: SurfaceTexture,
        lensFacing: Int = CameraSelector.LENS_FACING_BACK
    ) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider

            val preview = Preview.Builder().build().also { p ->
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
            camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture, analysis)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            frameThrottle++
            if (frameThrottle % 6 != 0) return // ~5-10Hz histogram updates for smooth battery life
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

        // 1. Exposure Compensation (EV -3..+3 mapped to hardware steps)
        val expState = cam.cameraInfo.exposureState
        if (expState.isExposureCompensationSupported && !settings.isManualMode) {
            val step = expState.exposureCompensationStep.toFloat().coerceAtLeast(0.01f)
            val index = (settings.evCompensation / step).toInt()
                .coerceIn(expState.exposureCompensationRange.lower, expState.exposureCompensationRange.upper)
            cam.cameraControl.setExposureCompensationIndex(index)
        }

        // 2. Camera2 Interop for AE/AF Lock, Manual ISO/Shutter, and Kelvin White Balance
        val builder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, settings.aeLocked)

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
        if (lockAf) {
            actionBuilder.disableAutoCancel()
        }
        cam.cameraControl.startFocusAndMetering(actionBuilder.build())
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun captureHighResBitmap(onCaptured: (Bitmap) -> Unit, onError: (Throwable) -> Unit) {
        val cap = imageCapture ?: return onError(IllegalStateException("Camera not bound"))
        cap.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val bmp = image.toBitmap()
                    onCaptured(bmp)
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
