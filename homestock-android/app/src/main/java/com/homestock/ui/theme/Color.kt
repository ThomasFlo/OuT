package com.homestock.ui.theme

import androidx.compose.ui.graphics.Color

// Fallback palettes, used when Material You (dynamic colour) is off or the
// phone is older than Android 12. Generated with the Material 3 tonal
// algorithm (HCT) from the brand colours: steel blue #4A90D9 (primary),
// teal #00897B (secondary), amber #FFB300 (tertiary), with a slightly blue
// neutral. Every role is set — container and surface-container roles
// included — so no default Material purple leaks anywhere.
//
// Contrast (WCAG): primary/onPrimary 6.5:1 (light) and 7.7:1 (dark), every
// container/onContainer pair ≥ 7:1. The old SteelBlue/white pair was 3.3:1.

// ----- Light -----
internal val LightPrimary = Color(0xFF0061A5)
internal val LightOnPrimary = Color(0xFFFFFFFF)
internal val LightPrimaryContainer = Color(0xFFD2E4FF)
internal val LightOnPrimaryContainer = Color(0xFF001C37)
internal val LightInversePrimary = Color(0xFFA0CAFF)
internal val LightSecondary = Color(0xFF39665F)
internal val LightOnSecondary = Color(0xFFFFFFFF)
internal val LightSecondaryContainer = Color(0xFFBCECE2)
internal val LightOnSecondaryContainer = Color(0xFF00201C)
internal val LightTertiary = Color(0xFF7E5700)
internal val LightOnTertiary = Color(0xFFFFFFFF)
internal val LightTertiaryContainer = Color(0xFFFFDEAC)
internal val LightOnTertiaryContainer = Color(0xFF281900)
internal val LightBackground = Color(0xFFFAF9FC)
internal val LightOnBackground = Color(0xFF1A1C1E)
internal val LightSurface = Color(0xFFFAF9FC)
internal val LightOnSurface = Color(0xFF1A1C1E)
internal val LightSurfaceVariant = Color(0xFFDFE2EB)
internal val LightOnSurfaceVariant = Color(0xFF43474E)
internal val LightInverseSurface = Color(0xFF2F3033)
internal val LightInverseOnSurface = Color(0xFFF1F0F4)
internal val LightError = Color(0xFFBA1A1A)
internal val LightOnError = Color(0xFFFFFFFF)
internal val LightErrorContainer = Color(0xFFFFDAD6)
internal val LightOnErrorContainer = Color(0xFF410002)
internal val LightOutline = Color(0xFF73777F)
internal val LightOutlineVariant = Color(0xFFC3C6CF)
internal val LightScrim = Color(0xFF000000)
internal val LightSurfaceBright = Color(0xFFFAF9FC)
internal val LightSurfaceDim = Color(0xFFDAD9DD)
internal val LightSurfaceContainerLowest = Color(0xFFFFFFFF)
internal val LightSurfaceContainerLow = Color(0xFFF4F3F7)
internal val LightSurfaceContainer = Color(0xFFEEEDF1)
internal val LightSurfaceContainerHigh = Color(0xFFE8E8EB)
internal val LightSurfaceContainerHighest = Color(0xFFE3E2E6)

// ----- Dark -----
internal val DarkPrimary = Color(0xFFA0CAFF)
internal val DarkOnPrimary = Color(0xFF003259)
internal val DarkPrimaryContainer = Color(0xFF00497E)
internal val DarkOnPrimaryContainer = Color(0xFFD2E4FF)
internal val DarkInversePrimary = Color(0xFF0061A5)
internal val DarkSecondary = Color(0xFFA1D0C6)
internal val DarkOnSecondary = Color(0xFF023731)
internal val DarkSecondaryContainer = Color(0xFF204E47)
internal val DarkOnSecondaryContainer = Color(0xFFBCECE2)
internal val DarkTertiary = Color(0xFFF4BD62)
internal val DarkOnTertiary = Color(0xFF432C00)
internal val DarkTertiaryContainer = Color(0xFF604100)
internal val DarkOnTertiaryContainer = Color(0xFFFFDEAC)
internal val DarkBackground = Color(0xFF121316)
internal val DarkOnBackground = Color(0xFFE3E2E6)
internal val DarkSurface = Color(0xFF121316)
internal val DarkOnSurface = Color(0xFFE3E2E6)
internal val DarkSurfaceVariant = Color(0xFF43474E)
internal val DarkOnSurfaceVariant = Color(0xFFC3C6CF)
internal val DarkInverseSurface = Color(0xFFE3E2E6)
internal val DarkInverseOnSurface = Color(0xFF2F3033)
internal val DarkError = Color(0xFFFFB4AB)
internal val DarkOnError = Color(0xFF690005)
internal val DarkErrorContainer = Color(0xFF93000A)
internal val DarkOnErrorContainer = Color(0xFFFFDAD6)
internal val DarkOutline = Color(0xFF8D9199)
internal val DarkOutlineVariant = Color(0xFF43474E)
internal val DarkScrim = Color(0xFF000000)
internal val DarkSurfaceBright = Color(0xFF38393C)
internal val DarkSurfaceDim = Color(0xFF121316)
internal val DarkSurfaceContainerLowest = Color(0xFF0D0E11)
internal val DarkSurfaceContainerLow = Color(0xFF1A1C1E)
internal val DarkSurfaceContainer = Color(0xFF1E2022)
internal val DarkSurfaceContainerHigh = Color(0xFF292A2D)
internal val DarkSurfaceContainerHighest = Color(0xFF333538)

// ----- Status colours (not part of Material's ColorScheme) -----
// "Success" (wine at its peak) and "warning" (soon expired, past its peak),
// as container/onContainer pairs with ≥ 7:1 contrast in both themes. They
// stay fixed with Material You: their meaning must not change with the
// wallpaper.
internal val LightSuccess = Color(0xFF356A35)
internal val LightOnSuccess = Color(0xFFFFFFFF)
internal val LightSuccessContainer = Color(0xFFB6F2AF)
internal val LightOnSuccessContainer = Color(0xFF002204)
internal val LightWarning = Color(0xFF8F4E00)
internal val LightOnWarning = Color(0xFFFFFFFF)
internal val LightWarningContainer = Color(0xFFFFDCC2)
internal val LightOnWarningContainer = Color(0xFF2E1500)

internal val DarkSuccess = Color(0xFF9BD594)
internal val DarkOnSuccess = Color(0xFF00390A)
internal val DarkSuccessContainer = Color(0xFF1D511F)
internal val DarkOnSuccessContainer = Color(0xFFB6F2AF)
internal val DarkWarning = Color(0xFFFFB77B)
internal val DarkOnWarning = Color(0xFF4C2700)
internal val DarkWarningContainer = Color(0xFF6D3A00)
internal val DarkOnWarningContainer = Color(0xFFFFDCC2)
