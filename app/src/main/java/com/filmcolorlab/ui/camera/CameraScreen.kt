package com.filmcolorlab.ui.camera

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLSurfaceView
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.filmcolorlab.camera.CameraManager
import com.filmcolorlab.data.ProfileRepository
import com.filmcolorlab.engine.ExifExporter
import com.filmcolorlab.engine.ImageProcessor
import com.filmcolorlab.model.CameraBrand
import com.filmcolorlab.model.CameraManualSettings
import com.filmcolorlab.model.EditParameters
import com.filmcolorlab.ui.components.HorizonLevelIndicator
import com.filmcolorlab.ui.components.LiveRgbHistogram
import com.filmcolorlab.ui.components.TactileCameraDial
import com.filmcolorlab.ui.theme.CameraSurface
import com.filmcolorlab.ui.theme.FujiEmerald
import com.filmcolorlab.ui.theme.KodakAmber
import com.filmcolorlab.ui.theme.LeicaRed
import com.filmcolorlab.ui.theme.MutedSlate
import com.filmcolorlab.ui.theme.ObsidianBg
import com.filmcolorlab.ui.theme.VintageBorder
import com.filmcolorlab.ui.theme.WarmWhite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(
    onOpenEditor: (Uri?) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val repo = remember { ProfileRepository(context) }
    val allProfiles = remember { repo.loadAllProfiles() }
    var selectedBrand by remember { mutableStateOf(CameraBrand.FUJIFILM) }
    val brandProfiles = remember(selectedBrand, allProfiles) {
        allProfiles.filter { it.brand == selectedBrand }
    }
    var activeProfile by remember { mutableStateOf(allProfiles.first()) }
    var editParams by remember { mutableStateOf(EditParameters()) }
    var manualSettings by remember { mutableStateOf(CameraManualSettings()) }
    var showProDrawer by remember { mutableStateOf(false) }
    var showFujiRecipeDrawer by remember { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var frameCount by remember { mutableIntStateOf(1) }
    var glSurfaceViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var focusIndicator by remember { mutableStateOf<Offset?>(null) }
    var lastCapturedThumb by remember { mutableStateOf<Bitmap?>(null) }
    var lastCapturedUri by remember { mutableStateOf<Uri?>(null) }
    var lastCapturedLabel by remember { mutableStateOf("") }
    var showLightbox by remember { mutableStateOf(false) }

    val cameraManager = remember { CameraManager(context) }
    val imageProcessor = remember { ImageProcessor(context, isCameraOesMode = true) }
    val horizonRoll by cameraManager.horizonRollDegrees.collectAsState()
    val isPhoneFlat by cameraManager.isPhoneFlat.collectAsState()
    val rawUiRotation by cameraManager.uiRotationDegrees.collectAsState()
    val uiRotation by animateFloatAsState(
        targetValue = rawUiRotation,
        animationSpec = tween(durationMillis = 260),
        label = "cameraUiRotation"
    )
    val sceneDr by cameraManager.sceneDr.collectAsState()

    val liveLutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        repo.importCubeLutFromUri(uri, "live_${System.currentTimeMillis()}.cube").onSuccess { file ->
            activeProfile = activeProfile.copy(customLutUri = file.absolutePath)
            Toast.makeText(context, "Real-Time LUT: ${file.name}", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Không nạp được file .cube", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(activeProfile, editParams, sceneDr, manualSettings.autoMatchLighting, manualSettings.iso) {
        imageProcessor.activeProfile = activeProfile
        imageProcessor.editParams = editParams
        imageProcessor.currentIso = manualSettings.iso
        imageProcessor.autoMatchDr = if (manualSettings.autoMatchLighting) sceneDr else null
    }

    LaunchedEffect(manualSettings) {
        cameraManager.applyManualSettings(manualSettings)
    }

    DisposableEffect(lifecycleOwner) {
        cameraManager.startSensors()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glSurfaceViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> glSurfaceViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cameraManager.release()
        }
    }

    LaunchedEffect(focusIndicator) {
        if (focusIndicator != null) {
            delay(1100)
            focusIndicator = null
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(ObsidianBg)) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // === VINTAGE TOP PLATE (Analog Film Counter & Engraved Brass Switches) ===
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CameraSurface)
                .border(0.8.dp, VintageBorder)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Classic Film Frame Counter Window
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .graphicsLayer { rotationZ = uiRotation }
                        .background(ObsidianBg, RoundedCornerShape(3.dp))
                        .border(1.dp, KodakAmber.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = String.format("EXP %02d", frameCount),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = KodakAmber
                    )
                }
                VintageSwitchButton(
                    label = "DR",
                    rotationDegrees = uiRotation,
                    active = manualSettings.autoMatchLighting,
                    onClick = { manualSettings = manualSettings.copy(autoMatchLighting = !manualSettings.autoMatchLighting) }
                )
                VintageSwitchButton(
                    label = "AE-L",
                    rotationDegrees = uiRotation,
                    active = manualSettings.aeLocked,
                    activeColor = LeicaRed,
                    onClick = { manualSettings = manualSettings.copy(aeLocked = !manualSettings.aeLocked) }
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VintageSwitchButton(
                    label = "EDIT",
                    rotationDegrees = uiRotation,
                    active = false,
                    activeColor = KodakAmber,
                    onClick = { onOpenEditor(null) }
                )
                VintageSwitchButton(
                    label = "LUT",
                    rotationDegrees = uiRotation,
                    active = activeProfile.customLutUri != null,
                    activeColor = FujiEmerald,
                    onClick = { liveLutPicker.launch(arrayOf("*/*")) }
                )
                VintageSwitchButton(
                    label = "RECIPE",
                    rotationDegrees = uiRotation,
                    active = showFujiRecipeDrawer,
                    activeColor = FujiEmerald,
                    onClick = {
                        showFujiRecipeDrawer = !showFujiRecipeDrawer
                        if (showFujiRecipeDrawer) showProDrawer = false
                    }
                )
                VintageSwitchButton(
                    label = "M-PRO",
                    rotationDegrees = uiRotation,
                    active = showProDrawer,
                    onClick = {
                        showProDrawer = !showProDrawer
                        if (showProDrawer) showFujiRecipeDrawer = false
                    }
                )
            }
        }

        // === OPTICAL RANGEFINDER VIEWFINDER (True 3:4 Sensor Ratio + Tap-to-Focus) ===
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(3f / 4f, matchHeightConstraintsFirst = true)
                    .clip(RoundedCornerShape(6.dp))
                    .border(1.dp, VintageBorder, RoundedCornerShape(6.dp))
                    .background(Color.Black)
                    .pointerInput(manualSettings.afLocked) {
                        detectTapGestures { offset ->
                            val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            focusIndicator = offset
                            cameraManager.tapToFocus(nx, ny, manualSettings.afLocked)
                        }
                    }
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setRenderer(imageProcessor)
                            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                            glSurfaceViewRef = this
                            imageProcessor.setOnCameraSurfaceReady { st ->
                                cameraManager.bindToOpenGlSurface(lifecycleOwner, st)
                            }
                        }
                    }
                )

                // Vintage Brass Tap-to-Focus Reticle
                focusIndicator?.let { pt ->
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = 24.dp.toPx()
                        drawRect(
                            color = KodakAmber,
                            topLeft = Offset(pt.x - r, pt.y - r),
                            size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.8f)
                        )
                        drawCircle(KodakAmber, radius = 2.5f, center = pt)
                    }
                }

            // Classic Rangefinder Brightline Frame Corners
            Canvas(modifier = Modifier.fillMaxSize().padding(18.dp)) {
                val corner = 18.dp.toPx()
                val stroke = 1.4f
                val c = WarmWhite.copy(alpha = 0.35f)
                // Top-left
                drawLine(c, Offset(0f, 0f), Offset(corner, 0f), stroke)
                drawLine(c, Offset(0f, 0f), Offset(0f, corner), stroke)
                // Top-right
                drawLine(c, Offset(size.width, 0f), Offset(size.width - corner, 0f), stroke)
                drawLine(c, Offset(size.width, 0f), Offset(size.width, corner), stroke)
                // Bottom-left
                drawLine(c, Offset(0f, size.height), Offset(corner, size.height), stroke)
                drawLine(c, Offset(0f, size.height), Offset(0f, size.height - corner), stroke)
                // Bottom-right
                drawLine(c, Offset(size.width, size.height), Offset(size.width - corner, size.height), stroke)
                drawLine(c, Offset(size.width, size.height), Offset(size.width, size.height - corner), stroke)
            }

            // Engraved Brass Film Stock Nameplate (Top Left, rotates smoothly in landscape)
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .graphicsLayer { rotationZ = uiRotation }
                    .background(Color(0xBF11100F), RoundedCornerShape(4.dp))
                    .border(0.8.dp, KodakAmber.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text(
                    text = activeProfile.brand.displayName.uppercase(),
                    fontSize = 9.sp,
                    letterSpacing = 1.6.sp,
                    fontFamily = FontFamily.Monospace,
                    color = KodakAmber,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = activeProfile.name,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Serif,
                    color = WarmWhite,
                    fontWeight = FontWeight.SemiBold
                )
                if (activeProfile.customLutUri != null) {
                    Text(
                        text = "3D LUT ACTIVE",
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace,
                        color = FujiEmerald,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Live RGB Histogram (Top Right, rotates smoothly in landscape)
            LiveRgbHistogram(
                analysis = sceneDr,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .graphicsLayer { rotationZ = uiRotation }
                    .width(96.dp)
                    .height(44.dp)
            )

            // Calibrated Rangefinder Horizon Level (Center)
            HorizonLevelIndicator(
                rollDegrees = horizonRoll,
                isPhoneFlat = isPhoneFlat,
                uiRotationDegrees = uiRotation,
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(170.dp)
            )
            }
        }

        // === FUJIFILM RECIPE DRAWER (H-Tone, S-Tone, WB Shift R/B, Color Chrome, Grain Size) ===
        if (showFujiRecipeDrawer) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CameraSurface)
                    .border(0.8.dp, VintageBorder)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TactileCameraDial(
                        label = "H-TONE",
                        value = editParams.fujiHighlightTone,
                        range = -2f..4f,
                        step = 0.5f,
                        valueFormatter = { String.format("%+.1f", it) },
                        onValueChange = { editParams = editParams.copy(fujiHighlightTone = it) },
                        modifier = Modifier.weight(1f)
                    )
                    TactileCameraDial(
                        label = "S-TONE",
                        value = editParams.fujiShadowTone,
                        range = -2f..4f,
                        step = 0.5f,
                        valueFormatter = { String.format("%+.1f", it) },
                        onValueChange = { editParams = editParams.copy(fujiShadowTone = it) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TactileCameraDial(
                        label = "WB R",
                        value = editParams.fujiWbRed.toFloat(),
                        range = -9f..9f,
                        step = 1f,
                        valueFormatter = { "R${if (it >= 0) "+" else ""}${it.toInt()}" },
                        onValueChange = { editParams = editParams.copy(fujiWbRed = it.toInt()) },
                        modifier = Modifier.weight(1f)
                    )
                    TactileCameraDial(
                        label = "WB B",
                        value = editParams.fujiWbBlue.toFloat(),
                        range = -9f..9f,
                        step = 1f,
                        valueFormatter = { "B${if (it >= 0) "+" else ""}${it.toInt()}" },
                        onValueChange = { editParams = editParams.copy(fujiWbBlue = it.toInt()) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VintageSwitchButton(
                        label = when {
                            editParams.fujiColorChromeOffset == 0f -> "CHROME: OFF"
                            editParams.fujiColorChromeOffset < 0.6f -> "CHROME: WEAK"
                            else -> "CHROME: STRONG"
                        },
                        active = editParams.fujiColorChromeOffset > 0f,
                        activeColor = KodakAmber,
                        onClick = {
                            val next = when {
                                editParams.fujiColorChromeOffset == 0f -> 0.35f
                                editParams.fujiColorChromeOffset < 0.6f -> 0.75f
                                else -> 0f
                            }
                            editParams = editParams.copy(fujiColorChromeOffset = next)
                        }
                    )
                    VintageSwitchButton(
                        label = when {
                            editParams.fujiColorChromeBlueOffset == 0f -> "FX BLUE: OFF"
                            editParams.fujiColorChromeBlueOffset < 0.6f -> "FX BLUE: WEAK"
                            else -> "FX BLUE: STRONG"
                        },
                        active = editParams.fujiColorChromeBlueOffset > 0f,
                        activeColor = FujiEmerald,
                        onClick = {
                            val next = when {
                                editParams.fujiColorChromeBlueOffset == 0f -> 0.35f
                                editParams.fujiColorChromeBlueOffset < 0.6f -> 0.75f
                                else -> 0f
                            }
                            editParams = editParams.copy(fujiColorChromeBlueOffset = next)
                        }
                    )
                    VintageSwitchButton(
                        label = if (editParams.grainSizeScale > 1.1f) "GRAIN: LARGE" else "GRAIN: SMALL",
                        active = editParams.grainSizeScale > 1.1f,
                        onClick = {
                            val nextSize = if (editParams.grainSizeScale > 1.1f) 0.95f else 1.55f
                            editParams = editParams.copy(grainSizeScale = nextSize)
                        }
                    )
                }
            }
        }

        // === MANUAL PRO DRAWER (ISO & Kelvin) ===
        if (showProDrawer) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CameraSurface)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TactileCameraDial(
                    label = "ISO",
                    value = manualSettings.iso.toFloat(),
                    range = 100f..6400f,
                    step = 100f,
                    valueFormatter = { "${it.toInt()}" },
                    onValueChange = { manualSettings = manualSettings.copy(isManualMode = true, iso = it.toInt()) },
                    modifier = Modifier.weight(1f)
                )
                TactileCameraDial(
                    label = "KELVIN",
                    value = manualSettings.kelvin.toFloat(),
                    range = 2500f..8500f,
                    step = 100f,
                    valueFormatter = { "${it.toInt()}K" },
                    onValueChange = { manualSettings = manualSettings.copy(kelvin = it.toInt()) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // === MECHANICAL EXPOSURE & GRAIN DIALS ===
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TactileCameraDial(
                label = "EV DIAL",
                value = manualSettings.evCompensation,
                range = -3.0f..3.0f,
                step = 0.3f,
                valueFormatter = { String.format("%+.1f", it) },
                onValueChange = {
                    manualSettings = manualSettings.copy(isManualMode = false, evCompensation = it)
                    editParams = editParams.copy(exposureEv = it * 0.25f)
                },
                modifier = Modifier.weight(1f)
            )
            TactileCameraDial(
                label = "FILM GRAIN",
                value = (activeProfile.grain.amount + editParams.grainOffset).coerceIn(0f, 1f),
                range = 0f..1f,
                step = 0.05f,
                valueFormatter = { "${(it * 100).toInt()}%" },
                onValueChange = { target ->
                    editParams = editParams.copy(grainOffset = target - activeProfile.grain.amount)
                },
                modifier = Modifier.weight(1f)
            )
        }

        // === VINTAGE BRAND BADGES ===
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CameraBrand.entries.forEach { brand ->
                val selected = brand == selectedBrand
                val accent = brandAccentColor(brand)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (selected) accent else CameraSurface)
                        .border(1.dp, if (selected) accent else VintageBorder, RoundedCornerShape(4.dp))
                        .clickable {
                            selectedBrand = brand
                            allProfiles.firstOrNull { it.brand == brand }?.let { activeProfile = it }
                        }
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = brand.displayName.uppercase(),
                        fontSize = 10.sp,
                        letterSpacing = 1.1.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) ObsidianBg else WarmWhite
                    )
                }
            }
        }

        // === 35MM FILM ROLL / CANISTER STRIP ===
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            brandProfiles.forEach { profile ->
                val isSelected = profile.id == activeProfile.id
                val accent = brandAccentColor(profile.brand)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (isSelected) Color(0xFF28241E) else CameraSurface)
                        .border(1.dp, if (isSelected) accent else VintageBorder, RoundedCornerShape(4.dp))
                        .clickable { activeProfile = profile }
                        .padding(end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Color-coded 35mm canister stripe
                    Box(
                        modifier = Modifier
                            .width(5.dp)
                            .height(28.dp)
                            .background(if (isSelected) accent else accent.copy(alpha = 0.4f))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = profile.name,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Serif,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) WarmWhite else MutedSlate
                    )
                }
            }
        }

        // === MECHANICAL SHUTTER DECK ===
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Last Captured Photo Thumbnail (Rotates upright in landscape)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .graphicsLayer { rotationZ = uiRotation }
                    .clip(CircleShape)
                    .background(CameraSurface)
                    .border(1.5.dp, if (lastCapturedThumb != null) KodakAmber else VintageBorder, CircleShape)
                    .clickable {
                        if (lastCapturedThumb != null) {
                            showLightbox = true
                        } else {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                                context.startActivity(intent)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val thumb = lastCapturedThumb
                if (thumb != null) {
                    Image(
                        bitmap = thumb.asImageBitmap(),
                        contentDescription = "Xem ảnh vừa chụp",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = "Xem ảnh đã chụp", tint = WarmWhite, modifier = Modifier.size(20.dp))
                }
            }

            // Iconic Mechanical Threaded Shutter Release Button
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2B2722))
                    .border(2.5.dp, KodakAmber, CircleShape)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(if (isCapturing) LeicaRed else WarmWhite)
                    .clickable(enabled = !isCapturing) {
                        isCapturing = true
                        cameraManager.captureHighResBitmap(
                            onCaptured = { rawBitmap ->
                                scope.launch {
                                    val result = withContext(Dispatchers.Default) {
                                        val processed = imageProcessor.renderFullResolutionOffscreen(
                                            source = rawBitmap,
                                            profile = activeProfile,
                                            params = editParams
                                        )
                                        rawBitmap.recycle()
                                        val previewCopy = Bitmap.createScaledBitmap(
                                            processed,
                                            (processed.width / 3).coerceIn(320, 1080),
                                            (processed.height / 3).coerceIn(320, 1440),
                                            true
                                        )
                                        val saved = ExifExporter.saveProcessedBitmap(
                                            context = context,
                                            bitmap = processed,
                                            profile = activeProfile,
                                            params = editParams
                                        )
                                        processed.recycle()
                                        Pair(saved, previewCopy)
                                    }
                                    val (savedRes, previewBmp) = result
                                    isCapturing = false
                                    savedRes.onSuccess { savedUri ->
                                        frameCount++
                                        lastCapturedThumb?.recycle()
                                        lastCapturedThumb = previewBmp
                                        lastCapturedUri = savedUri
                                        lastCapturedLabel = "${activeProfile.brand.displayName} • ${activeProfile.name}"
                                        Toast.makeText(
                                            context,
                                            "Đã lưu ${activeProfile.name}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }.onFailure { err ->
                                        previewBmp.recycle()
                                        Toast.makeText(
                                            context,
                                            "Lỗi lưu ảnh: ${err.localizedMessage ?: err.javaClass.simpleName}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            },
                            onError = { err ->
                                scope.launch {
                                    isCapturing = false
                                    Toast.makeText(context, "Lỗi chụp: ${err.localizedMessage ?: err.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                // Classic red cable-release center thread dot
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (isCapturing) WarmWhite else LeicaRed)
                )
            }

            // Engraved Reset Button (Rotates upright in landscape)
            Box(
                modifier = Modifier
                    .graphicsLayer { rotationZ = uiRotation }
                    .clip(RoundedCornerShape(4.dp))
                    .background(CameraSurface)
                    .border(1.dp, VintageBorder, RoundedCornerShape(4.dp))
                    .clickable { editParams = EditParameters() }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "RESET",
                    fontSize = 10.sp,
                    letterSpacing = 1.2.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MutedSlate
                )
            }
        }
    }

        // === FULL-SCREEN VINTAGE PHOTO VIEWER (Xem ảnh vừa chụp) ===
        if (showLightbox && lastCapturedThumb != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF50B0A09))
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("FILM REVIEW", fontSize = 9.sp, letterSpacing = 1.6.sp, fontFamily = FontFamily.Monospace, color = KodakAmber)
                            Text(lastCapturedLabel, fontSize = 14.sp, fontFamily = FontFamily.Serif, color = WarmWhite, fontWeight = FontWeight.SemiBold)
                        }
                        VintageSwitchButton(label = "ĐÓNG", active = true, onClick = { showLightbox = false })
                    }

                    Image(
                        bitmap = lastCapturedThumb!!.asImageBitmap(),
                        contentDescription = "Ảnh vừa chụp",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, VintageBorder, RoundedCornerShape(6.dp))
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val targetUri = lastCapturedUri
                                if (targetUri != null) {
                                    scope.launch {
                                        val deleted = withContext(Dispatchers.IO) {
                                            runCatching {
                                                context.contentResolver.delete(targetUri, null, null) > 0
                                            }.getOrDefault(false)
                                        }
                                        if (deleted) {
                                            lastCapturedThumb?.recycle()
                                            lastCapturedThumb = null
                                            lastCapturedUri = null
                                            lastCapturedLabel = ""
                                            showLightbox = false
                                            Toast.makeText(context, "Đã xóa ảnh", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "Không thể xóa ảnh", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            border = androidx.compose.foundation.BorderStroke(1.dp, LeicaRed),
                            modifier = Modifier.weight(0.9f)
                        ) {
                            Text("Xóa ảnh", fontSize = 12.sp, color = LeicaRed, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = {
                                lastCapturedUri?.let { uri ->
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, "image/*")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(intent)
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Thư viện", fontSize = 12.sp, color = WarmWhite)
                        }
                        Button(
                            onClick = {
                                showLightbox = false
                                onOpenEditor(lastCapturedUri)
                            },
                            modifier = Modifier.weight(1.1f)
                        ) {
                            Text("Chỉnh màu", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VintageSwitchButton(
    label: String,
    active: Boolean,
    activeColor: Color = KodakAmber,
    rotationDegrees: Float = 0f,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .graphicsLayer { rotationZ = rotationDegrees }
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) activeColor.copy(alpha = 0.2f) else ObsidianBg)
            .border(1.dp, if (active) activeColor else VintageBorder, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            fontSize = 9.sp,
            letterSpacing = 0.9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = if (active) activeColor else MutedSlate
        )
    }
}

private fun brandAccentColor(brand: CameraBrand): Color = when (brand) {
    CameraBrand.FUJIFILM -> FujiEmerald
    CameraBrand.LEICA -> LeicaRed
    CameraBrand.RICOH -> Color(0xFFB8B0A0)
    CameraBrand.LUMIX -> Color(0xFFCC8B3C)
    CameraBrand.KODAK -> KodakAmber
    CameraBrand.HASSELBLAD -> Color(0xFFE86A24)
}
