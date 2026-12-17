package com.gesturemap.spatial.window

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromBasis
import com.gesturemap.spatial.gesture.slot.SlotPanelPose
import com.gesturemap.spatial.gesture.slot.computePanelPose
import com.gesturemap.spatial.gesture.slot.resetAnchorPose

/**
 * 窗体的摆放常量与位姿计算。
 *
 * 数值来自参考工程（SkillLabPico_64_PSPU6）：
 * - `Config_Anc.CloseFromDvcAncFrt = 0.49f`、`CloseFromDvcAncH = -0.18f`（头前 0.49 m、视平线下方 0.18 m）；
 * - 朝向只保留 yaw（`resetAnchorPose` 已做水平投影），窗体保持竖直。
 *
 * 尺寸：设计网格 732 × 577 dp；参考工程的面板 0.732 m 宽放在 0.49 m 处垂直视角 61°，
 * 超出 PICO 40° 安全区，因此整体缩到 0.62 倍（0.454 × 0.358 m）。
 *
 * 注意 [computePanelPose] 的 posZDepth 正方向是"靠近用户"（`pos = anchor − forward·depth`），
 * 0.49 必须体现在锚点上，不能塞进 posZDepth，否则窗体跑到脑后。
 */
object WindowPose {
    /** 头前距离（米）。 */
    const val FRONT_M = 0.49f

    /** 相对视平线的高度偏移（米）。 */
    const val DOWN_M = -0.18f

    /** 显示缩放：732 × 577 × 0.62 ≈ 0.454 × 0.358 m。 */
    const val SCALE = 0.62f

    /** 面板实际宽高（米），拖动时用于把屏幕比例换算成位移。 */
    const val PANEL_W_M = 0.454f
    const val PANEL_H_M = 0.358f

    /** 联机说明窗体：面前稍远一点、居中摆放，设计 700×600dp × 0.64 ≈ 0.448×0.384m。 */
    const val HELP_FRONT_M = 0.56f
    const val HELP_DOWN_M = -0.02f
    const val HELP_SCALE = 0.64f
    const val HELP_DP_W = 700
    const val HELP_DP_H = 600
    const val HELP_PANEL_W_M = 0.448f
    const val HELP_PANEL_H_M = 0.384f

    /** 地图状态窗体：挂在基座上方 0.50m，设计 460×280dp × 0.85。 */
    const val STATUS_ABOVE_M = 0.50f
    const val STATUS_SCALE = 0.85f
    const val STATUS_DP_W = 460
    const val STATUS_DP_H = 280

    /** 关闭时的停放点：沿用工程里 `VideoOverlayPage` 的远处置零手法。 */
    val PARK: Vec3 = Vec3(0f, -1000f, 0f)

    fun compute(headPosition: Vec3, headRotation: Quat4): SlotPanelPose {
        val anchor = resetAnchorPose(headPosition, headRotation, FRONT_M)
        return computePanelPose(
            anchor = anchor,
            posX = 0f,
            posY = DOWN_M,
            posZDepth = 0f,
            rotX = 0f,
            rotY = 0f,
            rotZ = 0f
        )
    }

    fun computeHelp(headPosition: Vec3, headRotation: Quat4): SlotPanelPose {
        val anchor = resetAnchorPose(headPosition, headRotation, HELP_FRONT_M)
        return computePanelPose(
            anchor = anchor,
            posX = 0f,
            posY = HELP_DOWN_M,
            posZDepth = 0f,
            rotX = 0f,
            rotY = 0f,
            rotZ = 0f
        )
    }

    /**
     * 拖动过程中的"始终朝向用户"：只取水平方向，窗体保持竖直。
     *
     * Spatial 面板的正面是局部 +Z（`WindowPose.compute` 的 identity 旋转在头前 -Z 处正好面向用户）。
     * 因此把局部 +Z 映射到"面板→头部"的方向，basis 必须是 (up×forward, up, forward)；
     * 若沿用 -Z 约定会得到 180° 反向，真机表现就是拖动后窗体背朝用户。
     * 用户与面板在同一竖直线上时方向退化，沿用 [fallback]。
     */
    fun faceHead(panelPosition: Vec3, headPosition: Vec3, fallback: Quat4): Quat4 {
        val flat = Vec3(
            headPosition.x - panelPosition.x,
            0f,
            headPosition.z - panelPosition.z
        )
        if (flat.isNearZero()) return fallback
        val forward = flat.normalized()
        val up = Vec3(0f, 1f, 0f)
        val right = up.cross(forward).normalized()
        if (right.isNearZero()) return fallback
        return quatFromBasis(right, up, forward).normalized()
    }
}
