package com.akvalentine.bigalarm.phone.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.akvalentine.bigalarm.core.Brand
import com.akvalentine.bigalarm.phone.PhoneSettings
import com.akvalentine.bigalarm.phone.logic.PhoneSettingsRules

/** The names' yellow, the watch's own (#F5F540). */
val Yellow = Color(Brand.YELLOW_ARGB)

/** Yellow on black, as on the watch: high contrast and easy on tired eyes. */
private val YellowOnBlack = darkColorScheme(
    primary = Yellow,
    onPrimary = Color(0xFF1A1A00),
    primaryContainer = Color(0xFF50500A),
    onPrimaryContainer = Yellow,
    secondary = Color(0xFFE6D08A),
    onSecondary = Color(0xFF1F1A00),
    secondaryContainer = Color(0xFF4A4120),
    onSecondaryContainer = Color(0xFFFFEDB8),
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF2A2A2A),
    onSurfaceVariant = Color(0xFFE0E0E0),
    surfaceContainer = Color(0xFF1C1C1C),
    surfaceContainerHigh = Color(0xFF262626),
    surfaceContainerHighest = Color(0xFF303030),
    surfaceContainerLow = Color(0xFF141414),
    surfaceContainerLowest = Color.Black,
    outline = Color(0xFFB0B0B0),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0000),
)

/** The user's multiplier for alarm-name text (Settings), on top of the system font size. */
val LocalTextScale = compositionLocalOf { PhoneSettingsRules.DEFAULT_TEXT_SCALE }

/** Whether alarm names are shown in capitals (Settings). */
val LocalUppercaseNames = compositionLocalOf { true }

/** The phone's 12/24-hour system setting, read again each time the app comes to the front. */
val LocalIs24Hour = staticCompositionLocalOf { false }

@Composable
fun PhoneTheme(settings: PhoneSettings, is24h: Boolean, content: @Composable () -> Unit) {
    val scale by settings.textScale.collectAsState()
    val uppercase by settings.uppercaseNames.collectAsState()
    CompositionLocalProvider(
        LocalTextScale provides scale,
        LocalUppercaseNames provides uppercase,
        LocalIs24Hour provides is24h,
    ) {
        MaterialTheme(colorScheme = YellowOnBlack, content = content)
    }
}

/** Font sizes of alarm names. In sp, so they follow the system font size too. */
object NameText {
    val listBase = 24.sp

    /** The ringing screen's name, before the owner's multiplier: 60 sp at the default 1.5x. */
    val ringBase = 40.sp

    @Composable
    fun size(): TextUnit = listBase * LocalTextScale.current

    @Composable
    fun ringSize(): TextUnit = ringBase * LocalTextScale.current
}
