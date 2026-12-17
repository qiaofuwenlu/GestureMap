package com.gesturemap.spatial.gesture.slot

/**
 * 环形滑条的灵敏度换算。
 *
 * 为什么需要这一层：`RingConfig.arcWholeSd` 在旧路径里直接填 60/30，而 [PalmRingSlider] 的
 * 角度增量是弧度——等价于“满量程要转 60/30 弧度”（约 9.5/4.8 圈），旧值模式因此极不灵敏
 * （旧单测按 1200 帧走满量程，正是这个行为）。Unity 原值 30 是角度，移植时漏了角度→弧度。
 *
 * 新路径不改旧路径，只用“满量程弧长”表达手感：
 * 手指沿环走过 [fullScaleArcM] 的弧长时，属性正好走完整量程。
 * `arcWholeSdRad = 满量程弧长 / 半径`（弧度），环半径变化时手感不变。
 */
object RingSensitivity {

    /**
     * 四指环（左手 = 音量）：2026-12-06 第二轮真机反馈「满量程应滑一圈半」。
     * 1.5 × 2π × 3.0cm（反馈时的环半径）≈ 28.3cm；环半径改 2.7cm 后同一弧长 ≈ 1.67 圈。
     *
     * 这里是**唯一来源**：[com.gesturemap.spatial.gesture.slot.SLOT_RING4_CONFIG] 直接引用本常量。
     * 2026-12-06 第一轮曾因 HandControlGeometry 里另有一份同名常量，导致改成 0.0942 却没有生效。
     */
    const val RING4_FULL_SCALE_ARC_M = 0.2827f

    /**
     * 掌心环（**视频进度**）：2026-12-07 用户裁决「0% → 100% 需要滑动约 2 圈」。
     * 2 × 2π × 环半径（2.8cm）≈ 35.2cm，换算后约 720°。
     * 只用于左手掌心环（PROGRESS）；右手掌心环（水平遮蔽）保持旧的 5.67cm 物理弧长，
     * 见 [PALM_CULL_ARC_M]。
     */
    val PALM_PROGRESS_ARC_M: Float = 2f * 2f * 3.1415927f * SLOT_PALM_RADIUS

    /**
     * 右手掌心环（**水平遮蔽**）的满量程弧长：2026-12-06 第二轮定值 5.67cm（半径 3cm 时 108°）。
     * 半径缩到 2.8cm 后弧长不变，手指物理行程与手感不变。
     */
    const val PALM_CULL_ARC_M = 0.0567f

    /**
     * 右手掌心环改用**不透明度**后的满量程弧长：2026-12-09 用户反馈「太灵敏，增减都减半」，
     * 因此取 [PALM_CULL_ARC_M] 的两倍——同样的手指行程只改变一半的数值。
     */
    const val PALM_OPACITY_ARC_M = PALM_CULL_ARC_M * 2f

    /**
     * @param radiusM 环的可视半径（米），必须为正
     * @param fullScaleArcM 满量程对应的手指弧长（米）
     * @return 供 RingConfig.arcWholeSd 使用的弧度值
     */
    fun arcWholeSdRad(radiusM: Float, fullScaleArcM: Float): Float =
        fullScaleArcM / radiusM.coerceAtLeast(1e-4f)
}
