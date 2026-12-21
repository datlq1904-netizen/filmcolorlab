package com.filmcolorlab

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.filmcolorlab.ui.camera.CameraScreen
import com.filmcolorlab.ui.editor.EditorScreen
import com.filmcolorlab.ui.theme.FilmColorLabTheme
import com.filmcolorlab.ui.theme.ObsidianBg

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FilmColorLabTheme {
                FilmColorLabApp()
            }
        }
    }
}

@Composable
private fun FilmColorLabApp() {
    val context = LocalContext.current
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCameraPerm = it
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPerm) permLauncher.launch(Manifest.permission.CAMERA)
    }

    if (!hasCameraPerm) {
        Box(
            modifier = Modifier.fillMaxSize().background(ObsidianBg),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("FilmColorLab cần quyền Camera để chụp ảnh", color = Color.White)
                Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) {
                    Text("Cấp quyền Camera")
                }
            }
        }
        return
    }

    val navController = rememberNavController()
    var pendingEditorUri by remember { mutableStateOf<Uri?>(null) }

    NavHost(navController = navController, startDestination = "camera") {
        composable("camera") {
            CameraScreen(
                onOpenEditor = { uri ->
                    pendingEditorUri = uri
                    navController.navigate("editor")
                }
            )
        }
        composable("editor") {
            EditorScreen(
                initialImageUri = pendingEditorUri,
                onBackToCamera = {
                    pendingEditorUri = null
                    navController.popBackStack()
                }
            )
        }
    }
}
