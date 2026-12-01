package com.minecraftmc22.foliaremote.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule

/** 设备能力分级：决定玻璃效果开到什么程度。 */
enum class GlassTier { FULL, BLUR_ONLY, FLAT }

/** 非 Composable 上下文读取能力等级（Modifier 扩展用）。 */
private fun deviceTier(): GlassTier = when {
    Build.VERSION.SDK_INT >= 33 -> GlassTier.FULL   // AGSL 折射
    Build.VERSION.SDK_INT >= 31 -> GlassTier.BLUR_ONLY // RenderEffect 模糊
    else -> GlassTier.FLAT                          // 半透明降级
}

@Composable
fun currentGlassTier(): GlassTier = deviceTier()

/** 建一个页面共享的 LayerBackdrop：玻璃控件浮在背景内容之上。 */
@Composable
fun rememberPageBackdrop(): LayerBackdrop = rememberLayerBackdrop()

/**
 * 玻璃表面 Modifier：在共享 backdrop 上按能力分级画模糊/折射/高光。
 * 老设备（API26-30）退化为半透明色 + 细边框，功能与可读性不受影响。
 *
 * effects lambda 运行在 BackdropEffectScope（实现了 Density）里，可直接用 Dp.toPx()。
 */
fun Modifier.glassSurface(
    backdrop: Backdrop,
    shape: Shape = RoundedCornerShape(20.dp),
    tint: Color = Color.White,
    alpha: Float = 0.12f,
): Modifier = when (deviceTier()) {
    GlassTier.FULL -> drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(18.dp.toPx())
            lens(12.dp.toPx(), 24.dp.toPx())
        },
        shadow = { Shadow(radius = 14.dp, color = Color.Black.copy(alpha = 0.28f)) },
        onDrawSurface = { drawRect(tint.copy(alpha = alpha)) },
    )
    GlassTier.BLUR_ONLY -> drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(16.dp.toPx())
        },
        onDrawSurface = { drawRect(tint.copy(alpha = alpha + 0.06f)) },
    )
    GlassTier.FLAT -> drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {},
        onDrawSurface = { drawRect(tint.copy(alpha = alpha + 0.14f)) },
    )
}

/** 胶囊形玻璃（按钮/芯片）。 */
fun Modifier.glassCapsule(backdrop: Backdrop, tint: Color = Color.White, alpha: Float = 0.14f): Modifier =
    glassSurface(backdrop, Capsule(), tint, alpha)
