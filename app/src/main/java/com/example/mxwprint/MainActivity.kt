package com.example.mxwprint

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val state = AppState(applicationContext)
        setContent { AppTheme { Surface(Modifier.fillMaxSize()) { App(state) } } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private val TABS = listOf(
    Triple("🖨", "Принтер", "Printer"),
    Triple("🖼", "Фото", "Photo"),
    Triple("✏️", "Текст", "Text"),
    Triple("📄", "Файлы", "Files"),
    Triple("⚙️", "Опции", "Options"),
)

@Composable
fun App(s: AppState) {
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(s::openImage) }
    val pickDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(s::openDoc) }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { s.connect() }
    val connect = {
        perms.launch(
            if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        )
    }
    val docTypes = remember {
        arrayOf(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.oasis.opendocument.text",
            "text/*", "image/*", "application/octet-stream",
        )
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    TABS.forEachIndexed { i, (icon, ru, en) ->
                        NavigationBarItem(
                            selected = s.tab == i,
                            onClick = { s.tab = i },
                            icon = { Text(icon) },
                            label = { Text(tr(ru, en), maxLines = 1) },
                        )
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (s.tab) {
                    0 -> PrinterScreen(s) { connect() }
                    1 -> PhotoScreen(s) { pickImage.launch("image/*") }
                    2 -> TextScreen(s)
                    3 -> FilesScreen(s) { pickDoc.launch(docTypes) }
                    else -> SettingsScreen(s)
                }
            }
        }
        AnimatedVisibility(s.printing, enter = fadeIn(), exit = fadeOut()) { PrintOverlay(s) }
        ToastHost(s.toast, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun PrintOverlay(s: AppState) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.padding(32.dp)) {
            Column(
                Modifier.padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MorphLoader(size = 110.dp)
                Text(tr("Печать…", "Printing…"), style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.width(200.dp))
            }
        }
    }
}
