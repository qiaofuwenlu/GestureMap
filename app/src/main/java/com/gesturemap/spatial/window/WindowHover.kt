package com.gesturemap.spatial.window

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.tween

/**
 * 窗体控件的眼动焦点反馈（2026-12-08 用户要求）：焦点落上时放大 10% 并略上抬。
 *
 * 用系统 `SpatialHoverEffect`：命中判定与动画都由 PICO OS 在应用进程之外完成，
 * 直接跟随眼动焦点，应用既拿不到眼动坐标（隐私保护）也不用自己算命中；
 * 环境不支持该能力时（如模拟器）不显示，但点击不受影响。
 *
 * 按钮 / toggle / 滑条等可点控件统一加这个修饰符即可，别各写一套。
 */
fun Modifier.windowHoverFeedback(): Modifier = spatialHoverEffect {
    animation(tween(durationMillis = HOVER_ANIM_MS)) {
        scale(if (it.isActive) HOVER_SCALE else 1f)
        offset(y = if (it.isActive) -HOVER_LIFT else 0.dp)
    }
}

/** 放大比例：10%（用户指定）。 */
private const val HOVER_SCALE = 1.1f

/** 上抬距离：面板 0.62 倍时约 4 mm，够看出抬起但不跳。 */
private val HOVER_LIFT = 6.dp

/** 进出焦点时长短一点，避免眼睛扫过一行时一路放大。 */
private const val HOVER_ANIM_MS = 120
