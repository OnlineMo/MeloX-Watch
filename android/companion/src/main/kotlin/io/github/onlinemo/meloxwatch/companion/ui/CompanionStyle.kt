package io.github.onlinemo.meloxwatch.companion.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Portions adapted from MeloX-Third/MeloX-Android, commit 83632b17e1ee857bc428134528e0fd86c5fd4d01:
 * ui/theme/MeloXTheme.kt and ui/glass/MeloXGlassTokens.kt.
 * GNU GPL v3, as provided in this repository's LICENSE.
 * Adapted on 2026-11-26; static Foundation surfaces and system fonts replace glass/font runtimes.
 */
internal object CompanionInk {
    val background = Color(0xFFFFFFFF)
    val surface = Color(0xFFFFFFFF)
    val raised = Color(0xFFF2F2F7)
    val primary = Color(0xFF000000)
    val secondary = Color(0xFF63636B)
    val accent = Color(0xFFFF3B4E)
    val focus = Color(0xFF0A84FF)
    // 浅色表面使用实色次级文字与控件边界，保留文字4.5:1、控件3:1。
    val pressed = Color(0xFFEFEFF4)
    val border = Color(0xFF85858C)
    val error = Color(0xFFB42332)
}

internal object CompanionShape {
    val control = RoundedCornerShape(14.dp)
    val navigation = RoundedCornerShape(16.dp)
    val field = RoundedCornerShape(20.dp)
    val card = RoundedCornerShape(22.dp)
    val capsule = RoundedCornerShape(percent = 50)
}

internal object CompanionTypography {
    val page = TextStyle(fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 41.sp)
    val title = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp)
    val action = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp)
    val body = TextStyle(fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 22.sp)
    val secondary = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 20.sp)
    val tab = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp)
}
