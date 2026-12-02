package com.minecraftmc22.foliaremote.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * App 统一的深色配色。
 *
 * 之前直接用 `MaterialTheme {}`，拿到的是 M3 的**亮色**默认值：按钮是紫色、`Text` 默认是近黑的
 * onSurface——放在深色背景上就成了「深灰字 + 紫色按钮」，配对页那种全是默认控件的地方尤其明显。
 * 这里把 scheme 定成深色，控件默认色就与玻璃界面、白字对齐了；具体页面里硬编码的白字也不用改。
 */
private val AppColorScheme = darkColorScheme(
    primary = Color(0xFF9DBBFF),
    onPrimary = Color(0xFF0B1220),
    primaryContainer = Color(0xFF2A3F63),
    onPrimaryContainer = Color(0xFFE3ECFF),
    secondary = Color(0xFF9DBBFF),
    onSecondary = Color(0xFF0B1220),
    secondaryContainer = Color(0xFF2C3A52),
    onSecondaryContainer = Color(0xFFDCE6F8),
    tertiary = Color(0xFFB7C8E8),
    onTertiary = Color(0xFF0B1220),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFF2F5FA),
    surface = Color(0xFF0E1526),
    onSurface = Color(0xFFF2F5FA),
    surfaceVariant = Color(0xFF1B2436),
    onSurfaceVariant = Color(0xFFBAC5D6),
    outline = Color(0xFF4A5468),
    outlineVariant = Color(0xFF2A3346),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF370001),
)

@Composable
fun FoliaRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColorScheme, content = content)
}

/**
 * 电脑端强调色（「主题颜色跟随电脑端」）。
 *
 * 电脑端模组 1.6.6 起把宿主主题的强调色随 WS 推过来（随歌 / 随明暗切换而变），
 * MainActivity 在根部用最新值提供；旧模组没推时是 JES 默认绿。
 * 各页面的强调控件统一从这里取色，不再各自写死。
 */
val LocalAccent = staticCompositionLocalOf { Color(0xFF7EE2A8) }
