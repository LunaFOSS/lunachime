package com.lunachime.app.ui

import android.os.Build
import android.text.format.DateFormat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

private val LocalSystem24Hour = compositionLocalOf { false }

@Composable
internal fun use24Hour(preferences: Map<String, String>): Boolean =
    preferences["clock24"]?.toBooleanStrictOrNull() ?: LocalSystem24Hour.current

@Composable
internal fun chimeAccent(accent: String, dark: Boolean): Color {
    if (accent == "SYSTEM" && Build.VERSION.SDK_INT >= 31) {
        val context = LocalContext.current
        return (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
    }
    return Color(when (accent) {
        "INDIGO" -> if (dark) 0xFFB7C3FF else 0xFF4E5D94
        "VIOLET" -> if (dark) 0xFFCFBCFF else 0xFF6A538F
        "ROSE" -> if (dark) 0xFFFFB2BC else 0xFF8E4A55
        "AMBER" -> if (dark) 0xFFE6C264 else 0xFF7A5900
        "GRAPHITE" -> if (dark) 0xFFB7C6CE else 0xFF4F5B62
        else -> if (dark) 0xFF93CFC4 else 0xFF2F6F66
    })
}

@Composable
fun LunaChimeTheme(preferences: Map<String, String> = emptyMap(), content: @Composable () -> Unit) {
    val dark = when (preferences["theme"]) { "LIGHT" -> false; "DARK" -> true; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    var system24Hour by remember(context) { mutableStateOf(DateFormat.is24HourFormat(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { system24Hour = DateFormat.is24HourFormat(context) }
    val accent = preferences["accent"] ?: "SYSTEM"
    val dynamic = if (accent == "SYSTEM" && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else null
    val color = dynamic?.primary ?: chimeAccent(accent, dark)
    val scheme = dynamic ?: if (dark) darkColorScheme(
        primary = color, onPrimary = Color(0xFF102C27),
        primaryContainer = color.copy(alpha = 0.18f).compositeOver(Color(0xFF14181B)),
        onPrimaryContainer = color, secondary = color, onSecondary = Color(0xFF102C27),
        secondaryContainer = color.copy(alpha = 0.16f).compositeOver(Color(0xFF14181B)),
        onSecondaryContainer = color, tertiary = color,
        background = Color(0xFF14181B), onBackground = Color(0xFFD9E0E3),
        surface = Color(0xFF14181B), onSurface = Color(0xFFD9E0E3),
        surfaceContainerLowest = Color(0xFF0E1114), surfaceContainerLow = Color(0xFF191E21),
        surfaceContainer = Color(0xFF1D2327), surfaceContainerHigh = Color(0xFF262C31),
        surfaceContainerHighest = Color(0xFF31383D), surfaceVariant = Color(0xFF262C31),
        onSurfaceVariant = Color(0xFFAFB8BD), outline = Color(0xFF7E888E),
        outlineVariant = Color(0xFF343B40), error = Color(0xFFE8A9A5)
    ) else lightColorScheme(
        primary = color, onPrimary = Color.White,
        primaryContainer = color.copy(alpha = 0.12f).compositeOver(Color(0xFFF4F6F4)),
        onPrimaryContainer = color, secondary = color, onSecondary = Color.White,
        secondaryContainer = color.copy(alpha = 0.12f).compositeOver(Color(0xFFF4F6F4)),
        onSecondaryContainer = color, tertiary = color,
        background = Color(0xFFF4F6F4), onBackground = Color(0xFF232A2E),
        surface = Color(0xFFF4F6F4), onSurface = Color(0xFF232A2E),
        surfaceContainerLowest = Color(0xFFFCFDFB), surfaceContainerLow = Color(0xFFEFF1EE),
        surfaceContainer = Color(0xFFE9ECE8), surfaceContainerHigh = Color(0xFFE3E7E2),
        surfaceContainerHighest = Color(0xFFDDE1DC), surfaceVariant = Color(0xFFE4E8E3),
        onSurfaceVariant = Color(0xFF565F65), outlineVariant = Color(0xFFD1D7D2)
    )
    val density = LocalDensity.current
    val scale = preferences["uiScale"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(.8f, 1.4f) ?: 1f
    CompositionLocalProvider(
        LocalDensity provides Density(density.density * scale, density.fontScale),
        LocalSystem24Hour provides system24Hour,
    ) {
        MaterialTheme(colorScheme = scheme, typography = Typography(
            titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
            titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
            bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp)
        ), content = content)
    }
}
