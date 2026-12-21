package com.filmcolorlab.ui.editor

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.GLSurfaceView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.filmcolorlab.data.ProfileRepository
import com.filmcolorlab.engine.DepthBokehEngine
import com.filmcolorlab.engine.ExifExporter
import com.filmcolorlab.engine.ImageProcessor
import com.filmcolorlab.model.CameraBrand
import com.filmcolorlab.model.EditParameters
import com.filmcolorlab.model.FilmProfile
import com.filmcolorlab.ui.theme.CameraSurface
import com.filmcolorlab.ui.theme.FujiEmerald
import com.filmcolorlab.ui.theme.KodakAmber
import com.filmcolorlab.ui.theme.ObsidianBg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class EditorTab(val title: String) {
    FILM("Film"),
    LIGHT("Light"),
    COLOR("Color"),
    OPTICS("Optics")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    initialImageUri: Uri? = null,
    onBackToCamera: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { ProfileRepository(context) }
    val bokehEngine = remember { DepthBokehEngine() }
    val processor = remember { ImageProcessor(context, isCameraOesMode = false) }

    var allProfiles by remember { mutableStateOf(repo.loadAllProfiles()) }
    var selectedBrand by remember { mutableStateOf(CameraBrand.KODAK) }
    var activeProfile by remember { mutableStateOf(allProfiles.first { it.brand == CameraBrand.KODAK }) }
    var editParams by remember { mutableStateOf(EditParameters()) }
    var activeTab by remember { mutableStateOf(EditorTab.FILM) }

    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var sourceBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var depthMask by remember { mutableStateOf<Bitmap?>(null) }
    var isHoldingOriginal by remember { mutableStateOf(false) }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(initialImageUri) {
        val uri = initialImageUri ?: return@LaunchedEffect
        sourceUri = uri
        runCatching {
            val bmp = withContext(Dispatchers.IO) {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }
            sourceBitmap = bmp
            val mask = withContext(Dispatchers.Default) { bokehEngine.generateForegroundMask(bmp) }
            depthMask = mask
            processor.setEditorBitmap(bmp, mask)
            glViewRef?.requestRender()
        }
    }

    // Image picker (JPEG / PNG / DNG)
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        sourceUri = uri
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }
            sourceBitmap = bmp
            val mask = withContext(Dispatchers.Default) { bokehEngine.generateForegroundMask(bmp) }
            depthMask = mask
            processor.setEditorBitmap(bmp, mask)
            glViewRef?.requestRender()
        }
    }

    // External .cube 3D LUT importer (Lumix Real-Time LUT & Custom Recipes)
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val imported = repo.importCubeLutFromUri(uri, "custom_${System.currentTimeMillis()}.cube")
        imported.onSuccess { lutFile ->
            activeProfile = activeProfile.copy(customLutUri = lutFile.absolutePath)
            processor.activeProfile = activeProfile
            glViewRef?.requestRender()
            Toast.makeText(context, "Loaded 3D LUT: ${lutFile.name}", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "LUT import failed: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(activeProfile, editParams, isHoldingOriginal) {
        processor.activeProfile = activeProfile
        processor.editParams = editParams
        processor.showOriginal = isHoldingOriginal
        glViewRef?.requestRender()
    }

    DisposableEffect(Unit) {
        onDispose { bokehEngine.close() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top App Bar
        TopAppBar(
            title = { Text("Film Editor", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                IconButton(onClick = onBackToCamera) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                IconButton(onClick = { imagePicker.launch("image/*") }) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Import Photo")
                }
                IconButton(onClick = { lutPicker.launch(arrayOf("*/*")) }) {
                    Icon(Icons.Default.FileUpload, contentDescription = "Import .cube LUT")
                }
                IconButton(onClick = {
                    val custom = activeProfile.copy(
                        id = "custom_${System.currentTimeMillis()}",
                        name = "${activeProfile.name} Custom",
                        toneCurve = activeProfile.toneCurve.copy(
                            contrast = activeProfile.toneCurve.contrast + editParams.contrast
                        ),
                        optics = activeProfile.optics.copy(
                            microContrast = activeProfile.optics.microContrast + editParams.microContrastOffset,
                            bloomStrength = activeProfile.optics.bloomStrength + editParams.bloomOffset,
                            halationStrength = activeProfile.optics.halationStrength + editParams.halationOffset
                        )
                    )
                    repo.saveCustomRecipe(custom)
                    allProfiles = repo.loadAllProfiles()
                    Toast.makeText(context, "Saved recipe: ${custom.name}", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(Icons.Default.Save, contentDescription = "Save Custom Recipe")
                }
                IconButton(
                    enabled = sourceBitmap != null && !isExporting,
                    onClick = {
                        val bmp = sourceBitmap ?: return@IconButton
                        isExporting = true
                        scope.launch {
                            val res = withContext(Dispatchers.Default) {
                                val out = processor.renderFullResolutionOffscreen(bmp, activeProfile, editParams, depthMask)
                                val saved = ExifExporter.saveProcessedBitmap(
                                    context = context,
                                    bitmap = out,
                                    profile = activeProfile,
                                    params = editParams,
                                    format = ExifExporter.ExportFormat.JPEG_100,
                                    sourceExifUri = sourceUri
                                )
                                out.recycle()
                                saved
                            }
                            isExporting = false
                            Toast.makeText(
                                context,
                                if (res.isSuccess) "Exported full-res JPEG + EXIF" else "Export failed",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Export Full Resolution", tint = KodakAmber)
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBg)
        )

        // Photo Preview Canvas (Press-and-hold for Before/After)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            isHoldingOriginal = true
                            tryAwaitRelease()
                            isHoldingOriginal = false
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            if (sourceBitmap == null) {
                Button(onClick = { imagePicker.launch("image/*") }) {
                    Icon(Icons.Default.AddPhotoAlternate, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Import JPEG / PNG / RAW")
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setRenderer(processor)
                            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            glViewRef = this
                        }
                    }
                )
                Text(
                    text = if (isHoldingOriginal) "ORIGINAL" else "${activeProfile.name} • Hold for Before",
                    fontSize = 11.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(10.dp)
                        .background(Color(0xAA0B0B0D), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        // Editor Category Tabs
        TabRow(
            selectedTabIndex = activeTab.ordinal,
            containerColor = ObsidianBg,
            contentColor = KodakAmber
        ) {
            EditorTab.entries.forEach { tab ->
                Tab(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    text = { Text(tab.title, fontSize = 12.sp) }
                )
            }
        }

        // Tab Content Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(235.dp)
                .background(CameraSurface)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (activeTab) {
                EditorTab.FILM -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CameraBrand.entries.forEach { brand ->
                            FilterChip(
                                selected = selectedBrand == brand,
                                onClick = { selectedBrand = brand },
                                label = { Text(brand.displayName, fontSize = 11.sp) }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        allProfiles.filter { it.brand == selectedBrand }.forEach { profile ->
                            val sel = profile.id == activeProfile.id
                            Column(
                                modifier = Modifier
                                    .width(128.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) FujiEmerald.copy(alpha = 0.22f) else ObsidianBg)
                                    .border(1.dp, if (sel) FujiEmerald else Color.DarkGray, RoundedCornerShape(8.dp))
                                    .clickable { activeProfile = profile }
                                    .padding(8.dp)
                            ) {
                                Text(profile.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(profile.subtitle, fontSize = 9.sp, color = Color.Gray, maxLines = 2)
                            }
                        }
                    }
                    EditorSlider("Preset Intensity", editParams.intensity, 0f..1f) {
                        editParams = editParams.copy(intensity = it)
                    }
                }
                EditorTab.LIGHT -> {
                    EditorSlider("Exposure (EV)", editParams.exposureEv, -3f..3f) { editParams = editParams.copy(exposureEv = it) }
                    EditorSlider("Contrast", editParams.contrast, -1f..1f) { editParams = editParams.copy(contrast = it) }
                    EditorSlider("Highlights", editParams.highlights, -1f..1f) { editParams = editParams.copy(highlights = it) }
                    EditorSlider("Shadows", editParams.shadows, -1f..1f) { editParams = editParams.copy(shadows = it) }
                }
                EditorTab.COLOR -> {
                    EditorSlider("Temp (Warmth)", editParams.tempShift, -1f..1f) { editParams = editParams.copy(tempShift = it) }
                    EditorSlider("Tint (G/M)", editParams.tintShift, -1f..1f) { editParams = editParams.copy(tintShift = it) }
                    EditorSlider("Whites", editParams.whites, -1f..1f) { editParams = editParams.copy(whites = it) }
                    EditorSlider("Blacks", editParams.blacks, -1f..1f) { editParams = editParams.copy(blacks = it) }
                }
                EditorTab.OPTICS -> {
                    EditorSlider("Micro-Contrast (3D Pop)", editParams.microContrastOffset, -0.4f..0.8f) {
                        editParams = editParams.copy(microContrastOffset = it)
                    }
                    EditorSlider("Optical Bloom", editParams.bloomOffset, 0f..0.8f) {
                        editParams = editParams.copy(bloomOffset = it)
                    }
                    EditorSlider("Film Halation", editParams.halationOffset, 0f..0.8f) {
                        editParams = editParams.copy(halationOffset = it)
                    }
                    EditorSlider("Grain / Bokeh", editParams.grainOffset, -0.4f..0.8f) {
                        editParams = editParams.copy(grainOffset = it)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 11.sp, color = Color(0xFFD0D2D9), modifier = Modifier.width(126.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f).height(28.dp)
        )
        Text(
            String.format("%.2f", value),
            fontSize = 11.sp,
            color = KodakAmber,
            modifier = Modifier.width(42.dp)
        )
    }
}
