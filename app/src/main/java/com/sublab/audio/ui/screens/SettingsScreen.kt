package com.sublab.audio.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sublab.audio.engine.HapticEngineMode
import com.sublab.audio.engine.SubAudioEngine
import com.sublab.audio.engine.SubTelemetryState
import com.sublab.audio.service.SubLiveService
import com.sublab.audio.ui.components.PredictiveBackContainer
import com.sublab.audio.ui.theme.SubThemeMode

@Composable
fun SettingsScreen(
    engine: SubAudioEngine,
    state: SubTelemetryState,
    themeMode: SubThemeMode,
    onThemeChange: (SubThemeMode) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val canPostPromoted = SubLiveService.canPostPromoted(context)
    val caps = engine.haptics.capabilities
    var hapticGain by remember { mutableFloatStateOf(engine.haptics.strength) }

    PredictiveBackContainer(
        enabled = true,
        haptics = engine.haptics,
        onBack = onBack
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    IconButton(onClick = {
                        engine.haptics.clickFeedback()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "بازگشت")
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "تنظیمات SubLab v2.0",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "تمام تغییرات بلافاصله و به‌صورت دائمی ذخیره می‌شوند ✅",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("پوسته و رنگ پویا (Material You)", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    SubThemeMode.entries.forEach { mode ->
                        val selected = mode == themeMode
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable {
                                    engine.haptics.clickFeedback()
                                    onThemeChange(mode)
                                },
                            shape = RoundedCornerShape(18.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(
                                if (selected) 1.5.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    mode.titleFa,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    mode.descFa,
                                    fontSize = 11.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("موتور هپتیک واقعی ساب‌ووفر (LRA)", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                            Text(
                                "PWLE اندروید ۱۶: ${if (caps.supportsPwleEnvelopes) "✅" else "❌"} • HapticGen: ${if (caps.supportsAudioHapticGenerator) "✅" else "❌"} • ${caps.minHardwareHz.toInt()}-${caps.resonantHz.toInt()}Hz",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Switch(
                            checked = state.hapticSyncEnabled,
                            onCheckedChange = { engine.setHapticSync(it) }
                        )
                    }

                    HapticEngineMode.entries.forEach { hMode ->
                        val selected = hMode == state.hapticMode
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { engine.setHapticMode(hMode) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(
                                if (selected) 1.5.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    hMode.titleFa,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    hMode.descFa,
                                    fontSize = 11.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Text("قدرت موج هپتیک ساب: ${(hapticGain * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Slider(
                        value = hapticGain,
                        onValueChange = {
                            hapticGain = it
                            engine.setHapticStrength(it)
                        },
                        valueRange = 0.2f..1.0f
                    )
                }
            }

            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("افکت شاتر دوربین و موج فوم سه‌بعدی", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                        Text(
                            "ایجاد تارشدگی دوقله‌ای واقعی دوربین و موج لرزش روی فوم ساب (سبک تیک‌تاک)",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.shutterBlurEnabled,
                        onCheckedChange = { engine.setShutterBlur(it) }
                    )
                }
            }

            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("لایو آپدیت نوتیفیکیشن اندروید ۱۶ (AOD)", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    Text(
                        text = if (canPostPromoted) "مجوز Promoted Ongoing فعال است ✅" else "برای نمایش چیپ زنده هرتز روی AOD و نوار وضعیت، مجوز Live Updates را فعال کن.",
                        fontSize = 12.sp,
                        color = if (canPostPromoted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            engine.haptics.clickFeedback()
                            try {
                                val intent = Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS").apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                context.startActivity(fallback)
                            }
                        },
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("تنظیمات مجوز Live Updates گوشی", fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(60.dp))
        }
    }
}
