package com.gesturemap.spatial.gesture.slot

/** 手侧。控制位跨左右手互斥，所以手侧是控件身份的一部分。 */
enum class HandSide { LEFT, RIGHT }

/** 每只手的 5 类控件。 */
enum class ControlKind {
    FOUR_FINGER_RING,
    PALM_RING,
    THENAR_BAR,
    HYPOTHENAR_BAR,
    WEB_BAR
}

/**
 * 10 个手部控件。
 *
 * 为什么用“手侧 + 类型”而不是 10 个散落常量：绑定表、槽位仲裁、渲染都要按同一身份索引，
 * 右手镜像时也能直接按 [side] 找到另一只手的同类型控件。
 */
enum class ControlId(val side: HandSide, val kind: ControlKind) {
    L_RING4(HandSide.LEFT, ControlKind.FOUR_FINGER_RING),
    L_PALM(HandSide.LEFT, ControlKind.PALM_RING),
    L_THENAR(HandSide.LEFT, ControlKind.THENAR_BAR),
    L_HYPO(HandSide.LEFT, ControlKind.HYPOTHENAR_BAR),
    L_WEB(HandSide.LEFT, ControlKind.WEB_BAR),
    R_RING4(HandSide.RIGHT, ControlKind.FOUR_FINGER_RING),
    R_PALM(HandSide.RIGHT, ControlKind.PALM_RING),
    R_THENAR(HandSide.RIGHT, ControlKind.THENAR_BAR),
    R_HYPO(HandSide.RIGHT, ControlKind.HYPOTHENAR_BAR),
    R_WEB(HandSide.RIGHT, ControlKind.WEB_BAR);

    /** 环靠角度累积，条靠沿线拖动；判定与渲染都按这个分支。 */
    val isRing: Boolean
        get() = kind == ControlKind.FOUR_FINGER_RING || kind == ControlKind.PALM_RING
}
