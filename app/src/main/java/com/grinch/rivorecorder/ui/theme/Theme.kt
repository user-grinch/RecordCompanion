/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RivoRecorderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
        LocalCardRoundness provides 1f,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}

object RivoColors {
    val StatusActiveContainer = Color(0xFF142B20)
    val StatusActiveContent = Color(0xFF4ADE80)
    val StatusActiveContainerLight = Color(0xFFDCFCE7)
    val StatusActiveContentLight = Color(0xFF15803D)

    val StatusWarningContainer = Color(0xFF332008)
    val StatusWarningContent = Color(0xFFFBBF24)
    val StatusWarningContainerLight = Color(0xFFFEF3C7)
    val StatusWarningContentLight = Color(0xFFB45309)

    val IncomingCall = Color(0xFF22C55E)
    val OutgoingCall = Color(0xFF38BDF8)
}
