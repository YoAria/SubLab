package com.sublab.audio.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

enum class SubThemeMode(val titleFa: String, val descFa: String) {
    MATERIAL_YOU_AUTO(
        "متریال یو خودکار سیستم (پیش‌فرض)",
        "هماهنگ کامل با والپیپر و تم روشن یا تاریک گوشی بدون سیاهی آمولد"
    ),
    CONSTRUCTOR_GOLD(
        "طلایی تیره (سبک تیک‌تاک)",
        "گرافیت مات صنعتی با کنتراست طلایی و کهربایی"
    ),
    AMOLED_DYNAMIC(
        "متریال یو + مشکی خالص AMOLED",
        "رنگ پویا از والپیپر روی پس‌زمینه کاملاً مشکی"
    )
}

private val ConstructorGoldScheme = darkColorScheme(
    primary = Color(0xFFD9A441),
    onPrimary = Color(0xFF141108),
    primaryContainer = Color(0xFF332812),
    onPrimaryContainer = Color(0xFFFFE1A6),
    secondary = Color(0xFFFF4D5A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF42151B),
    onSecondaryContainer = Color(0xFFFFD9DC),
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF001E2B),
    background = Color(0xFF121418),
    onBackground = Color(0xFFF2F4F8),
    surface = Color(0xFF181B21),
    onSurface = Color(0xFFF2F4F8),
    surfaceVariant = Color(0xFF22262E),
    onSurfaceVariant = Color(0xFF9EA4B0),
    outline = Color(0xFF343944),
    surfaceContainerLowest = Color(0xFF0C0E12),
    surfaceContainerLow = Color(0xFF16191F),
    surfaceContainer = Color(0xFF1D2129),
    surfaceContainerHigh = Color(0xFF252A34),
    surfaceContainerHighest = Color(0xFF2E3440)
)

private val FallbackLight = lightColorScheme(
    primary = Color(0xFF8C6214),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE1A6),
    onPrimaryContainer = Color(0xFF281900),
    background = Color(0xFFF6F7F9),
    onBackground = Color(0xFF14161B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14161B)
)

@Composable
fun SubLabTheme(
    themeMode: SubThemeMode,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val colorScheme = when (themeMode) {
        SubThemeMode.MATERIAL_YOU_AUTO -> {
            if (supportsDynamic) {
                if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                if (systemDark) ConstructorGoldScheme else FallbackLight
            }
        }
        SubThemeMode.CONSTRUCTOR_GOLD -> ConstructorGoldScheme
        SubThemeMode.AMOLED_DYNAMIC -> {
            val base = if (supportsDynamic) dynamicDarkColorScheme(context) else ConstructorGoldScheme
            base.copy(
                background = Color(0xFF040507),
                surface = Color(0xFF0D0F13),
                surfaceContainerLowest = Color(0xFF040507),
                surfaceContainerLow = Color(0xFF0B0D11),
                surfaceContainer = Color(0xFF12151B),
                surfaceContainerHigh = Color(0xFF191D26),
                surfaceContainerHighest = Color(0xFF222733)
            )
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
