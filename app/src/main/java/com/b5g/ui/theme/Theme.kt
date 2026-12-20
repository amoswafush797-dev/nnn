package com.b5g.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

private val B5gDarkColorScheme =
  darkColorScheme(
    primary = PrimaryGreen,
    onPrimary = DarkBackground,
    primaryContainer = PrimaryGreenVariant,
    onPrimaryContainer = TextPrimary,
    secondary = AccentTeal,
    onSecondary = DarkBackground,
    background = DarkBackground,
    onBackground = TextPrimary,
    surface = DarkSurface,
    onSurface = TextPrimary,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    error = StatusRed,
    onError = TextPrimary,
  )

@Composable
fun B5gTheme(
  appFont: String = "System",
  content: @Composable () -> Unit
) {
  val typography = remember(appFont) {
    createAppTypography(resolveAppFontFamily(appFont))
  }
  MaterialTheme(
    colorScheme = B5gDarkColorScheme,
    typography = typography,
    content = content,
  )
}
