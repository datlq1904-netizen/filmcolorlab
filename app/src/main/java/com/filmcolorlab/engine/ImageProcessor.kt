package com.filmcolorlab.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.filmcolorlab.model.EditParameters
import com.filmcolorlab.model.FilmProfile
import com.filmcolorlab.model.SceneDrAnalysis
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig as KhronosEglConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Multi-pass OpenGL ES 3.0 Color Science & Optics Pipeline.
 * Supports:
 * 1) 60fps Live Camera Preview (via OES SurfaceTexture)
 * 2) Interactive Photo Editor Preview (via 2D Bitmap Texture)
 * 3) Full-Resolution Offscreen EGL Pbuffer Export (16-bit Linear FBOs)
 */
class ImageProcessor(
    private val context: Context,
    private val isCameraOesMode: Boolean = true
) : GLSurfaceView.Renderer {

    @Volatile var activeProfile: FilmProfile? = null
    @Volatile var editParams: EditParameters = EditParameters()
    @Volatile var showOriginal: Boolean = false
    @Volatile var autoMatchDr: SceneDrAnalysis? = null
    @Volatile var currentIso: Int = 400

    private var onSurfaceTextureReady: ((SurfaceTexture) -> Unit)? = null
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var oesTextureId: Int = 0
    private var input2dTextureId: Int = 0
    private var depthMaskTextureId: Int = 0
    private var pendingBitmap: Bitmap? = null
    private var pendingDepthMask: Bitmap? = null

    private var loadedLutKey: String? = null
    private var lutTextureId: Int = 0
    private var lutSize: Float = 0f

    private var progPass1Color: Int = 0
    private var progPass2Optics: Int = 0
    private var progPass3Extract: Int = 0
    private var progPass4Blur: Int = 0
    private var progPass5Composite: Int = 0

    private var fboColor: FboTarget? = null
    private var fboOptics: FboTarget? = null
    private var fboBloomA: FboTarget? = null
    private var fboBloomB: FboTarget? = null

    private var viewportWidth = 1080
    private var viewportHeight = 1440
    private var frameCounter = 0

    private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val identityMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply {
            // x, y, u, v
            put(floatArrayOf(
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
            ))
            position(0)
        }

    fun setOnCameraSurfaceReady(callback: (SurfaceTexture) -> Unit) {
        onSurfaceTextureReady = callback
        cameraSurfaceTexture?.let(callback)
    }

    fun setEditorBitmap(bitmap: Bitmap, depthMask: Bitmap? = null) {
        pendingBitmap = bitmap
        pendingDepthMask = depthMask
    }

    override fun onSurfaceCreated(gl: GL10?, config: KhronosEglConfig?) {
        initGlPrograms()
        if (isCameraOesMode) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            oesTextureId = ids[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            cameraSurfaceTexture = SurfaceTexture(oesTextureId).also { st ->
                onSurfaceTextureReady?.invoke(st)
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        allocateFbos(viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (isCameraOesMode) {
            cameraSurfaceTexture?.let { st ->
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                }
            }
        } else {
            uploadPendingBitmapsIfNeeded()
        }

        val profile = activeProfile ?: return
        ensureLutLoaded(profile)
        renderPipeline(
            profile = profile,
            params = editParams,
            width = viewportWidth,
            height = viewportHeight,
            inputTexId = if (isCameraOesMode) oesTextureId else input2dTextureId,
            inputTexMatrix = if (isCameraOesMode) texMatrix else identityMatrix,
            isOes = isCameraOesMode
        )
        frameCounter++
    }

    private fun initGlPrograms() {
        val vs = GlShaderUtils.loadAssetText(context, "shaders/vertex_quad.glsl")
        val fsPass1Raw = GlShaderUtils.loadAssetText(context, "shaders/pass1_color_science.glsl")
        val fsPass1 = if (isCameraOesMode) {
            fsPass1Raw.replace("#version 300 es", "#version 300 es\n#define USE_OES_TEXTURE")
        } else {
            fsPass1Raw
        }
        progPass1Color = GlShaderUtils.compileProgram(vs, fsPass1)
        progPass2Optics = GlShaderUtils.compileProgram(vs, GlShaderUtils.loadAssetText(context, "shaders/pass2_optics_microcontrast.glsl"))
        progPass3Extract = GlShaderUtils.compileProgram(vs, GlShaderUtils.loadAssetText(context, "shaders/pass3_halation_bloom_extract.glsl"))
        progPass4Blur = GlShaderUtils.compileProgram(vs, GlShaderUtils.loadAssetText(context, "shaders/pass4_gaussian_blur.glsl"))
        progPass5Composite = GlShaderUtils.compileProgram(vs, GlShaderUtils.loadAssetText(context, "shaders/pass5_composite_grain_vignette.glsl"))
    }

    private fun allocateFbos(width: Int, height: Int) {
        GlShaderUtils.releaseFbo(fboColor)
        GlShaderUtils.releaseFbo(fboOptics)
        GlShaderUtils.releaseFbo(fboBloomA)
        GlShaderUtils.releaseFbo(fboBloomB)

        fboColor = GlShaderUtils.createFloatFbo(width, height)
        fboOptics = GlShaderUtils.createFloatFbo(width, height)
        // Quarter-resolution FBOs for smooth multi-tap Bloom & Halation
        val bw = (width / 4).coerceAtLeast(64)
        val bh = (height / 4).coerceAtLeast(64)
        fboBloomA = GlShaderUtils.createFloatFbo(bw, bh)
        fboBloomB = GlShaderUtils.createFloatFbo(bw, bh)
    }

    private fun uploadPendingBitmapsIfNeeded() {
        pendingBitmap?.let { bmp ->
            if (input2dTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                input2dTextureId = ids[0]
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input2dTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            pendingBitmap = null
        }

        pendingDepthMask?.let { mask ->
            if (depthMaskTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                depthMaskTextureId = ids[0]
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthMaskTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, mask, 0)
            pendingDepthMask = null
        }
    }

    private fun ensureLutLoaded(profile: FilmProfile) {
        val key = profile.customLutUri ?: profile.lutAssetPath
        if (key == loadedLutKey) return
        if (lutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
            lutTextureId = 0
            lutSize = 0f
        }
        loadedLutKey = key
        if (key == null) return

        runCatching {
            val lutData = if (profile.customLutUri != null) {
                CubeLutParser.parseFromFile(File(profile.customLutUri))
            } else {
                CubeLutParser.parseFromAssets(context, profile.lutAssetPath!!)
            }
            lutTextureId = CubeLutParser.uploadToGlTexture3D(lutData)
            lutSize = lutData.size.toFloat()
        }
    }

    private fun renderPipeline(
        profile: FilmProfile,
        params: EditParameters,
        width: Int,
        height: Int,
        inputTexId: Int,
        inputTexMatrix: FloatArray,
        isOes: Boolean
    ) {
        val colorTarget = fboColor ?: return
        val opticsTarget = fboOptics ?: return
        val bloomA = fboBloomA ?: return
        val bloomB = fboBloomB ?: return

        val drBoost = autoMatchDr
        val effectiveHighlights = params.highlights + (drBoost?.recommendedHighlightAdj ?: 0f)
        val effectiveShadows = params.shadows + (drBoost?.recommendedShadowAdj ?: 0f)

        // --- PASS 1: Brand Color Science + 3D LUT + Filmic Tone Curve ---
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, colorTarget.fboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(progPass1Color)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPass1Color, "uTexMatrix"), 1, false, inputTexMatrix, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (isOes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, inputTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass1Color, "uInputTex"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass1Color, "uLutTex"), 1)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass1Color, "uHasLut"), if (lutTextureId != 0) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uLutSize"), lutSize)

        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uIntensity"), params.intensity)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uExposureEv"), params.exposureEv)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uContrast"), profile.toneCurve.contrast + params.contrast)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uHighlights"), effectiveHighlights)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uShadows"), effectiveShadows)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uWhites"), params.whites)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uBlacks"), params.blacks)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uTempShift"), profile.wbShift.tempShift + params.tempShift)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uTintShift"), profile.wbShift.tintShift + params.tintShift)
        GLES30.glUniform2f(
            GLES30.glGetUniformLocation(progPass1Color, "uFujiWbShift"),
            (profile.wbShift.fujiRed + params.fujiWbRed).toFloat(),
            (profile.wbShift.fujiBlue + params.fujiWbBlue).toFloat()
        )

        val mat3 = profile.colorMatrix3x3.toFloatArray()
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(progPass1Color, "uColorMatrix"), 1, true, mat3, 0)

        val hslFlat = FloatArray(24)
        for (i in 0 until 8) {
            val b = profile.hslBands.getOrNull(i)
            hslFlat[i * 3] = (b?.hueShift ?: 0f) / 360f
            hslFlat[i * 3 + 1] = b?.satShift ?: 0f
            hslFlat[i * 3 + 2] = b?.lumShift ?: 0f
        }
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(progPass1Color, "uHslBands"), 8, hslFlat, 0)

        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uHighlightTone"), profile.toneCurve.highlightTone + params.fujiHighlightTone)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uShadowTone"), profile.toneCurve.shadowTone + params.fujiShadowTone)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uBlacksLift"), profile.toneCurve.blacksLift)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uFilmicShoulder"), profile.toneCurve.filmicShoulder)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uFilmicToe"), profile.toneCurve.filmicToe)
        val st = profile.toneCurve.shadowTint
        val ht = profile.toneCurve.highlightTint
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPass1Color, "uShadowTint"), st.getOrElse(0) { 0f }, st.getOrElse(1) { 0f }, st.getOrElse(2) { 0f })
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPass1Color, "uHighlightTint"), ht.getOrElse(0) { 0f }, ht.getOrElse(1) { 0f }, ht.getOrElse(2) { 0f })
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uDynamicRange"), profile.optics.dynamicRange)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uColorDensity"), profile.optics.colorDensity)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uColorChrome"), (profile.optics.colorChrome + params.fujiColorChromeOffset).coerceIn(0f, 1.2f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass1Color, "uColorChromeBlue"), (profile.optics.colorChromeBlue + params.fujiColorChromeBlueOffset).coerceIn(0f, 1.2f))
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass1Color, "uIsMonochrome"), if (profile.isMonochrome) 1 else 0)
        GLES30.glUniform3f(
            GLES30.glGetUniformLocation(progPass1Color, "uMonoChannelMix"),
            profile.monoChannelMix[0], profile.monoChannelMix[1], profile.monoChannelMix[2]
        )
        drawQuad()

        // --- PASS 2: Micro-Contrast (Leica 3D Pop) + Portrait Bokeh ---
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, opticsTarget.fboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(progPass2Optics)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPass2Optics, "uTexMatrix"), 1, false, identityMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colorTarget.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass2Optics, "uColorTex"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthMaskTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass2Optics, "uDepthMaskTex"), 1)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass2Optics, "uHasDepthMask"), if (depthMaskTextureId != 0) 1 else 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(progPass2Optics, "uTexelSize"), 1f / width, 1f / height)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass2Optics, "uMicroContrast"), profile.optics.microContrast + params.microContrastOffset)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass2Optics, "uClarityRadius"), profile.optics.clarityRadius)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass2Optics, "uBokehStrength"), params.bokehStrength)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass2Optics, "uOpticalDepthFalloff"), profile.optics.opticalDepthFalloff)
        drawQuad()

        // --- PASS 3: Extract Highlights (> 0.85) ---
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bloomA.fboId)
        GLES30.glViewport(0, 0, bloomA.width, bloomA.height)
        GLES30.glUseProgram(progPass3Extract)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPass3Extract, "uTexMatrix"), 1, false, identityMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, opticsTarget.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass3Extract, "uColorTex"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass3Extract, "uThreshold"), 0.92f)
        drawQuad()

        // --- PASS 4: Separable Multi-Pass Gaussian Blur (H + V x2) ---
        GLES30.glUseProgram(progPass4Blur)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPass4Blur, "uTexMatrix"), 1, false, identityMatrix, 0)
        repeat(2) {
            // Horizontal
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bloomB.fboId)
            GLES30.glViewport(0, 0, bloomB.width, bloomB.height)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomA.textureId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass4Blur, "uInputTex"), 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progPass4Blur, "uDirection"), 1f / bloomA.width, 0f)
            drawQuad()

            // Vertical
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bloomA.fboId)
            GLES30.glViewport(0, 0, bloomA.width, bloomA.height)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomB.textureId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass4Blur, "uInputTex"), 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(progPass4Blur, "uDirection"), 0f, 1f / bloomB.height)
            drawQuad()
        }

        // --- PASS 5: Composite Bloom + Halation + Luminance Grain + Vignette to Screen/Target ---
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(progPass5Composite)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPass5Composite, "uTexMatrix"), 1, false, identityMatrix, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, opticsTarget.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass5Composite, "uBaseTex"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomA.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass5Composite, "uBloomTex"), 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (!isOes) inputTexId else colorTarget.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass5Composite, "uOriginalTex"), 2)

        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uBloomStrength"), (profile.optics.bloomStrength + params.bloomOffset).coerceAtLeast(0f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uHalationStrength"), (profile.optics.halationStrength + params.halationOffset).coerceAtLeast(0f))
        val isoBoost = if (profile.grain.isoSensitivity > 0f) ((currentIso / 800f).coerceIn(0.4f, 2.2f) - 1f) * 0.22f * profile.grain.isoSensitivity else 0f
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uGrainAmount"), (profile.grain.amount + params.grainOffset + isoBoost).coerceIn(0f, 1.2f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uGrainSize"), (profile.grain.size * params.grainSizeScale).coerceAtLeast(0.8f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uGrainSeed"), (frameCounter % 1000).toFloat() * 0.13f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uVignetteStrength"), (profile.optics.vignetteStrength + params.vignetteOffset).coerceAtLeast(0f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPass5Composite, "uVignetteFeather"), profile.optics.vignetteFeather)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(progPass5Composite, "uResolution"), width.toFloat(), height.toFloat())
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progPass5Composite, "uShowOriginal"), if (showOriginal) 1 else 0)
        drawQuad()
    }

    private fun releaseGlResources() {
        GlShaderUtils.releaseFbo(fboColor); fboColor = null
        GlShaderUtils.releaseFbo(fboOptics); fboOptics = null
        GlShaderUtils.releaseFbo(fboBloomA); fboBloomA = null
        GlShaderUtils.releaseFbo(fboBloomB); fboBloomB = null
        if (input2dTextureId != 0) { GLES30.glDeleteTextures(1, intArrayOf(input2dTextureId), 0); input2dTextureId = 0 }
        if (depthMaskTextureId != 0) { GLES30.glDeleteTextures(1, intArrayOf(depthMaskTextureId), 0); depthMaskTextureId = 0 }
        if (lutTextureId != 0) { GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0); lutTextureId = 0 }
        intArrayOf(progPass1Color, progPass2Optics, progPass3Extract, progPass4Blur, progPass5Composite).forEach { prog ->
            if (prog != 0) GLES30.glDeleteProgram(prog)
        }
    }

    private fun drawQuad() {
        quadVertices.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadVertices)

        quadVertices.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadVertices)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /**
     * Renders a full-resolution Bitmap offscreen through the exact same 5-pass GPU pipeline.
     * Safe to invoke from Dispatchers.Default for high-resolution JPEG/PNG export.
     */
    fun renderFullResolutionOffscreen(
        source: Bitmap,
        profile: FilmProfile,
        params: EditParameters,
        depthMask: Bitmap? = null
    ): Bitmap {
        val safeSource = if (source.config != Bitmap.Config.ARGB_8888) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            source
        }
        val w = safeSource.width
        val h = safeSource.height

        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                error("eglInitialize failed")
            }

            // EGL_OPENGL_ES2_BIT (0x0004) works universally across Adreno/Mali/PowerVR while still allowing ES 3.0 context
            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            val chosenConfig = configs[0] ?: error("No compatible EGLConfig found")

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(display, chosenConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) error("eglCreateContext failed")

            val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreatePbufferSurface(display, chosenConfig, pbufferAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) error("eglCreatePbufferSurface failed")

            if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) {
                error("eglMakeCurrent failed")
            }

            val offscreen = ImageProcessor(context, isCameraOesMode = false)
            offscreen.initGlPrograms()
            offscreen.allocateFbos(w, h)
            offscreen.setEditorBitmap(safeSource, depthMask)
            offscreen.uploadPendingBitmapsIfNeeded()
            offscreen.ensureLutLoaded(profile)
            offscreen.renderPipeline(
                profile = profile,
                params = params,
                width = w,
                height = h,
                inputTexId = offscreen.input2dTextureId,
                inputTexMatrix = offscreen.identityMatrix,
                isOes = false
            )
            GLES30.glFinish()

            val pixelBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
            pixelBuf.rewind()
            val glBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            glBmp.copyPixelsFromBuffer(pixelBuf)

            // OpenGL origin is bottom-left; flip vertically so saved photo is right-side up
            val flipMatrix = android.graphics.Matrix().apply { postScale(1f, -1f, w / 2f, h / 2f) }
            val upright = Bitmap.createBitmap(glBmp, 0, 0, w, h, flipMatrix, false)
            glBmp.recycle()
            offscreen.releaseGlResources()
            upright
        } catch (_: Throwable) {
            // Safe fallback so shutter press never loses the user's photo
            safeSource.copy(Bitmap.Config.ARGB_8888, false)
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglTerminate(display)
            }
            if (safeSource !== source) safeSource.recycle()
        }
    }

    companion object {
        /**
         * Computes a 64-bin RGB histogram and Dynamic Range scene recommendations for Auto-Match Lighting.
         */
        fun analyzeSceneDynamicRange(bitmap: Bitmap): SceneDrAnalysis {
            val binsR = FloatArray(64)
            val binsG = FloatArray(64)
            val binsB = FloatArray(64)
            val w = bitmap.width
            val h = bitmap.height
            val step = ((w * h) / 16_000).coerceAtLeast(1)
            var count = 0
            var lumaSum = 0f
            var clipped = 0
            var crushed = 0

            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            var i = 0
            while (i < pixels.size) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                binsR[r shr 2] += 1f
                binsG[g shr 2] += 1f
                binsB[b shr 2] += 1f

                val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                lumaSum += luma
                if (luma > 0.94f) clipped++
                if (luma < 0.06f) crushed++
                count++
                i += step
            }

            val maxBin = maxOf(binsR.maxOrNull() ?: 1f, binsG.maxOrNull() ?: 1f, binsB.maxOrNull() ?: 1f).coerceAtLeast(1f)
            for (b in 0 until 64) {
                binsR[b] /= maxBin
                binsG[b] /= maxBin
                binsB[b] /= maxBin
            }

            val clipRatio = clipped.toFloat() / count.coerceAtLeast(1)
            val crushRatio = crushed.toFloat() / count.coerceAtLeast(1)
            return SceneDrAnalysis(
                meanLuma = lumaSum / count.coerceAtLeast(1),
                clippedHighlightsRatio = clipRatio,
                crushedShadowsRatio = crushRatio,
                recommendedHighlightAdj = if (clipRatio > 0.08f) -0.28f else 0f,
                recommendedShadowAdj = if (crushRatio > 0.14f) 0.24f else 0f,
                histogramR = binsR,
                histogramG = binsG,
                histogramB = binsB
            )
        }
    }
}
