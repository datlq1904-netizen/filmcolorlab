package com.filmcolorlab.ui.camera

import android.opengl.GLSurfaceView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
import com.filmcolorlab.ui.theme.ObsidianBg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(
    onOpenEditor: () -> Unit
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

    val cameraManager = remember { CameraManager(context) }
    val imageProcessor = remember { ImageProcessor(context, isCameraOesMode = true) }
    val horizonRoll by cameraManager.horizonRollDegrees.collectAsState()
    val sceneDr by cameraManager.sceneDr.collectAsState()

    // Direct Camera Real-Time LUT (.cube) Importer (Panasonic Lumix Real-Time LUT Engine)
    val liveLutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        repo.importCubeLutFromUri(uri, "live_${System.currentTimeMillis()}.cube").onSuccess { file ->
            activeProfile = activeProfile.copy(customLutUri = file.absolutePath)
            Toast.makeText(context, "Real-Time LUT active: ${file.name}", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Failed to load .cube LUT", Toast.LENGTH_SHORT).show()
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

    DisposableEffect(Unit) {
        cameraManager.startSensors()
        onDispose { cameraManager.release() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top HUD Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = manualSettings.autoMatchLighting,
                    onClick = { manualSettings = manualSettings.copy(autoMatchLighting = !manualSettings.autoMatchLighting) },
                    label = { Text("DR", fontSize = 11.sp) },
                    leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(13.dp)) }
                )
                FilterChip(
                    selected = manualSettings.aeLocked,
                    onClick = { manualSettings = manualSettings.copy(aeLocked = !manualSettings.aeLocked) },
                    label = { Text("AE-L", fontSize = 11.sp) },
                    leadingIcon = { Icon(Icons.Default.Lock, null, Modifier.size(13.dp)) }
                )
                FilterChip(
                    selected = manualSettings.captureRawDng,
                    onClick = { manualSettings = manualSettings.copy(captureRawDng = !manualSettings.captureRawDng) },
                    label = { Text(if (manualSettings.captureRawDng) "RAW" else "JPG", fontSize = 11.sp) }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { liveLutPicker.launch(arrayOf("*/*")) }) {
                    Icon(Icons.Default.FileUpload, contentDescription = "Real-Time .cube LUT", tint = if (activeProfile.customLutUri != null) FujiEmerald else Color.White)
                }
                IconButton(onClick = {
                    showFujiRecipeDrawer = !showFujiRecipeDrawer
                    if (showFujiRecipeDrawer) showProDrawer = false
                }) {
                    Icon(Icons.Default.ColorLens, contentDescription = "Fuji Recipe Controls", tint = if (showFujiRecipeDrawer) FujiEmerald else Color.White)
                }
                IconButton(onClick = {
                    showProDrawer = !showProDrawer
                    if (showProDrawer) showFujiRecipeDrawer = false
                }) {
                    Icon(Icons.Default.Tune, contentDescription = "Manual Pro Controls", tint = if (showProDrawer) KodakAmber else Color.White)
                }
            }
        }

        // OpenGL ES 3.0 60fps Viewfinder + HUD Overlays
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        setRenderer(imageProcessor)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        imageProcessor.setOnCameraSurfaceReady { st ->
                            cameraManager.bindToOpenGlSurface(lifecycleOwner, st)
                        }
                    }
                }
            )

            LiveRgbHistogram(
                analysis = sceneDr,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .width(104.dp)
                    .height(48.dp)
            )

            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .background(Color(0xAA0B0B0D), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(activeProfile.brand.displayName.uppercase(), fontSize = 10.sp, color = KodakAmber, fontWeight = FontWeight.Bold)
                Text(activeProfile.name, fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                if (activeProfile.customLutUri != null) {
                    Text("REAL-TIME LUT ON", fontSize = 9.sp, color = FujiEmerald, fontWeight = FontWeight.Bold)
                }
            }

            HorizonLevelIndicator(
                rollDegrees = horizonRoll,
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(160.dp)
                    .height(24.dp)
            )
        }

        // Fujifilm-style Recipe Customization Drawer (H-Tone, S-Tone, Color Chrome, FX Blue, Grain Size, WB Shift R/B)
        if (showFujiRecipeDrawer) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CameraSurface)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                        label = "WB SHIFT R",
                        value = editParams.fujiWbRed.toFloat(),
                        range = -9f..9f,
                        step = 1f,
                        valueFormatter = { "R${if (it >= 0) "+" else ""}${it.toInt()}" },
                        onValueChange = { editParams = editParams.copy(fujiWbRed = it.toInt()) },
                        modifier = Modifier.weight(1f)
                    )
                    TactileCameraDial(
                        label = "WB SHIFT B",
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
                    FilterChip(
                        selected = editParams.fujiColorChromeOffset > 0f,
                        onClick = {
                            val next = when {
                                editParams.fujiColorChromeOffset == 0f -> 0.35f
                                editParams.fujiColorChromeOffset < 0.6f -> 0.75f
                                else -> 0f
                            }
                            editParams = editParams.copy(fujiColorChromeOffset = next)
                        },
                        label = {
                            val lbl = when {
                                editParams.fujiColorChromeOffset == 0f -> "Chrome: OFF"
                                editParams.fujiColorChromeOffset < 0.6f -> "Chrome: WEAK"
                                else -> "Chrome: STRONG"
                            }
                            Text(lbl, fontSize = 10.sp)
                        }
                    )
                    FilterChip(
                        selected = editParams.fujiColorChromeBlueOffset > 0f,
                        onClick = {
                            val next = when {
                                editParams.fujiColorChromeBlueOffset == 0f -> 0.35f
                                editParams.fujiColorChromeBlueOffset < 0.6f -> 0.75f
                                else -> 0f
                            }
                            editParams = editParams.copy(fujiColorChromeBlueOffset = next)
                        },
                        label = {
                            val lbl = when {
                                editParams.fujiColorChromeBlueOffset == 0f -> "FX Blue: OFF"
                                editParams.fujiColorChromeBlueOffset < 0.6f -> "FX Blue: WEAK"
                                else -> "FX Blue: STRONG"
                            }
                            Text(lbl, fontSize = 10.sp)
                        }
                    )
                    FilterChip(
                        selected = editParams.grainSizeScale > 1.1f,
                        onClick = {
                            val nextSize = if (editParams.grainSizeScale > 1.1f) 0.95f else 1.55f
                            editParams = editParams.copy(grainSizeScale = nextSize)
                        },
                        label = {
                            Text(if (editParams.grainSizeScale > 1.1f) "Grain: LARGE" else "Grain: SMALL", fontSize = 10.sp)
                        }
                    )
                }
            }
        }

        // Pro Manual Controls Drawer (ISO, Kelvin)
        if (showProDrawer) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                    label = "WB (K)",
                    value = manualSettings.kelvin.toFloat(),
                    range = 2500f..8500f,
                    step = 100f,
                    valueFormatter = { "${it.toInt()}K" },
                    onValueChange = { manualSettings = manualSettings.copy(kelvin = it.toInt()) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Hardware-Inspired Dials (EV & Grain)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TactileCameraDial(
                label = "EV COMP",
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
                label = "GRAIN",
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

        // Brand Selector Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CameraBrand.entries.forEach { brand ->
                val selected = brand == selectedBrand
                Text(
                    text = brand.displayName,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) ObsidianBg else Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (selected) KodakAmber else CameraSurface)
                        .clickable {
                            selectedBrand = brand
                            allProfiles.firstOrNull { it.brand == brand }?.let { activeProfile = it }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Film Profile Strip (All 26 Profiles grouped by Brand)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            brandProfiles.forEach { profile ->
                val isSelected = profile.id == activeProfile.id
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) FujiEmerald.copy(alpha = 0.22f) else CameraSurface)
                        .border(1.dp, if (isSelected) FujiEmerald else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { activeProfile = profile }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(profile.name, fontSize = 12.sp, color = Color.White)
                }
            }
        }

        // Bottom Shutter Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onOpenEditor,
                modifier = Modifier
                    .size(48.dp)
                    .background(CameraSurface, CircleShape)
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = "Open Photo Editor", tint = Color.White)
            }

            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .border(3.dp, Color.White, CircleShape)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(if (isCapturing) LeicaRed else Color.White)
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
                                        val saved = ExifExporter.saveProcessedBitmap(
                                            context = context,
                                            bitmap = processed,
                                            profile = activeProfile,
                                            params = editParams
                                        )
                                        processed.recycle()
                                        saved
                                    }
                                    isCapturing = false
                                    Toast.makeText(
                                        context,
                                        if (result.isSuccess) "Saved ${activeProfile.name}" else "Save failed",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onError = {
                                isCapturing = false
                                Toast.makeText(context, "Capture error: ${it.message}", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
            )

            TextButton(onClick = { editParams = EditParameters() }) {
                Text("RESET", fontSize = 11.sp, color = Color(0xFF9EA0A8))
            }
        }
    }
}
