package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val BelgeLightColorScheme = lightColorScheme(
    primary = TerracottaPrimary,
    onPrimary = Color.White,
    primaryContainer = TerracottaContainer,
    onPrimaryContainer = OnTerracottaContainer,
    secondary = SlateNavySecondary,
    onSecondary = Color.White,
    secondaryContainer = SlateNavyContainer,
    onSecondaryContainer = OnSlateNavyContainer,
    tertiary = EmeraldTertiary,
    onTertiary = Color.White,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = OnEmeraldContainer,
    background = PaperBackground,
    onBackground = InkPrimary,
    surface = PaperSurface,
    onSurface = InkPrimary,
    surfaceVariant = PaperSurfaceVariant,
    onSurfaceVariant = InkSecondary,
    surfaceContainer = PaperSurfaceContainer,
    surfaceContainerLow = PaperSurface,
    surfaceContainerHigh = PaperSurfaceVariant,
    outline = PaperOutline,
    outlineVariant = PaperOutlineVariant
)

private val BelgeDarkColorScheme = darkColorScheme(
    primary = DarkTerracottaPrimary,
    onPrimary = Color(0xFF3E0905),
    primaryContainer = DarkTerracottaContainer,
    onPrimaryContainer = DarkOnTerracottaContainer,
    secondary = DarkSlateSecondary,
    onSecondary = Color(0xFF101D36),
    secondaryContainer = DarkSlateContainer,
    onSecondaryContainer = DarkOnSlateContainer,
    tertiary = DarkEmeraldTertiary,
    onTertiary = Color(0xFF06311D),
    tertiaryContainer = DarkEmeraldContainer,
    onTertiaryContainer = DarkOnEmeraldContainer,
    background = DarkPaperBackground,
    onBackground = DarkInkPrimary,
    surface = DarkPaperSurface,
    onSurface = DarkInkPrimary,
    surfaceVariant = DarkPaperSurfaceVariant,
    onSurfaceVariant = DarkInkSecondary,
    surfaceContainer = DarkPaperSurfaceContainer,
    surfaceContainerLow = DarkPaperSurface,
    surfaceContainerHigh = DarkPaperSurfaceVariant,
    outline = DarkPaperOutline,
    outlineVariant = DarkPaperOutlineVariant
)

private val BelgeShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun BelgeProTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) BelgeDarkColorScheme else BelgeLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = BelgeShapes,
        content = content
    )
}
