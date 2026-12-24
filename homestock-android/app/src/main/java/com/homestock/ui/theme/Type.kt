package com.homestock.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The app's complete type scale: Material 3 sizes and line heights, Roboto
 * (system default, keeps the APK small), hierarchy carried by weight.
 * Screens use these roles only, never a raw fontSize / fontWeight:
 *
 *  - headlineLarge / Medium / Small — big numbers and the fiche's name
 *    (« 12 bouteilles », the onboarding titles);
 *  - titleLarge — screen titles (top bars) and empty-state titles;
 *  - titleMedium — card titles and section headers;
 *  - titleSmall — small labels above a group of fields (« Type », « Photo »);
 *  - bodyLarge / Medium / Small — text, descriptions, helper lines;
 *  - labelLarge / Medium / Small — buttons, chips, badges, captions.
 */
private fun style(size: Int, lineHeight: Int, weight: FontWeight, letterSpacing: Float = 0f) = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp,
)

val HomeStockTypography = Typography(
    displayLarge = style(57, 64, FontWeight.Normal, -0.25f),
    displayMedium = style(45, 52, FontWeight.Normal),
    displaySmall = style(36, 44, FontWeight.Normal),
    headlineLarge = style(32, 40, FontWeight.Bold),
    headlineMedium = style(28, 36, FontWeight.Bold),
    headlineSmall = style(24, 32, FontWeight.SemiBold),
    titleLarge = style(22, 28, FontWeight.SemiBold),
    titleMedium = style(16, 24, FontWeight.SemiBold, 0.15f),
    titleSmall = style(14, 20, FontWeight.SemiBold, 0.1f),
    bodyLarge = style(16, 24, FontWeight.Normal, 0.15f),
    bodyMedium = style(14, 20, FontWeight.Normal, 0.25f),
    bodySmall = style(12, 16, FontWeight.Normal, 0.4f),
    labelLarge = style(14, 20, FontWeight.Medium, 0.1f),
    labelMedium = style(12, 16, FontWeight.SemiBold, 0.5f),
    labelSmall = style(11, 16, FontWeight.Medium, 0.5f),
)
