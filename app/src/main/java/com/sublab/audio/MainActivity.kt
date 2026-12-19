package com.sublab.audio

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.sublab.audio.engine.SubAudioEngine
import com.sublab.audio.service.SubLiveService
import com.sublab.audio.ui.screens.ModelsScreen
import com.sublab.audio.ui.screens.PreviewScreen
import com.sublab.audio.ui.screens.SettingsScreen
import com.sublab.audio.ui.theme.SubLabTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private lateinit var engine: SubAudioEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        engine = SubAudioEngine(applicationContext)

        setContent {
            SubLabApp(engine = engine)
        }
    }

    override fun onResume() {
        super.onResume()
        SubLiveService.updatePromotedStatus(applicationContext)
    }

    override fun onDestroy() {
        engine.release()
        super.onDestroy()
    }
}

@Composable
fun SubLabApp(engine: SubAudioEngine) {
    val context = LocalContext.current
    val state by engine.state.collectAsState()
    val liveNotifState by SubLiveService.liveState.collectAsState()

    var themeMode by remember { mutableStateOf(engine.prefs.themeMode) }
    var viewMode by remember { mutableStateOf(engine.prefs.viewMode) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            SubLiveService.startOrUpdate(
                context,
                state.model.code,
                state.trackTitle,
                state.dominantHz.toInt(),
                (state.bassEnergy * 100).toInt(),
                state.estimatedWatts
            )
        }
    }

    val openAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            engine.loadMusicUri(uri)
        }
    }

    LaunchedEffect(liveNotifState.active, state.isPlaying) {
        while (liveNotifState.active) {
            val cur = engine.state.value
            SubLiveService.startOrUpdate(
                context,
                cur.model.code,
                cur.trackTitle,
                cur.dominantHz.toInt(),
                (cur.bassEnergy * 100).toInt().coerceIn(5, 100),
                cur.estimatedWatts
            )
            delay(900L)
        }
    }

    fun toggleAodLive() {
        if (liveNotifState.active) {
            SubLiveService.stop(context)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val ok = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!ok) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    return
                }
            }
            SubLiveService.startOrUpdate(
                context,
                state.model.code,
                state.trackTitle,
                state.dominantHz.toInt(),
                (state.bassEnergy * 100).toInt().coerceIn(5, 100),
                state.estimatedWatts
            )
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        SubLabTheme(themeMode = themeMode) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                if (showSettings) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    ) {
                        SettingsScreen(
                            engine = engine,
                            state = state,
                            themeMode = themeMode,
                            onThemeChange = { newMode ->
                                themeMode = newMode
                                engine.prefs.themeMode = newMode
                            },
                            onBack = { showSettings = false }
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "SUBLAB",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Black,
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 2.sp,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Spacer(Modifier.width(10.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = state.model.code,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Surface(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        engine.haptics.clickFeedback()
                                        showSettings = true
                                    },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.Settings,
                                        contentDescription = "تنظیمات",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        ) {
                            TopTabItem(
                                title = "VISTA PREVIA • نمای سه‌بعدی",
                                selected = selectedTab == 0,
                                onClick = {
                                    engine.haptics.clickFeedback()
                                    selectedTab = 0
                                },
                                modifier = Modifier.weight(1f)
                            )
                            TopTabItem(
                                title = "MODELOS • مدل‌ها",
                                selected = selectedTab == 1,
                                onClick = {
                                    engine.haptics.clickFeedback()
                                    selectedTab = 1
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        when (selectedTab) {
                            0 -> PreviewScreen(
                                engine = engine,
                                state = state,
                                viewMode = viewMode,
                                aodLiveActive = liveNotifState.active,
                                onSelectViewMode = { newView ->
                                    viewMode = newView
                                    engine.prefs.viewMode = newView
                                },
                                onPickMusicFile = { openAudioLauncher.launch(arrayOf("audio/*")) },
                                onToggleAodLive = { toggleAodLive() }
                            )
                            1 -> ModelsScreen(
                                selectedModel = state.model,
                                onSelectModel = { model ->
                                    engine.selectModel(model)
                                    selectedTab = 0
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopTabItem(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Black else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .background(
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                )
        )
    }
}
