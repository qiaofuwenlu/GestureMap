package com.gesturemap.spatial.gesture

/** 手势算法关心的关节：四指指根（掌心平面）+ 四指指尖（开合判定）+ 中指指根/指尖（环锚点）+ 拇指尖（操作点）。 */
enum class HandJointId {
    WRIST,
    INDEX_PROXIMAL,
    /** 食指中节（Unity `IndexMiddle` 关节 9） */
    INDEX_MIDDLE,
    /** 食指远端指节：双手模式取 IndexTip/IndexDistal 中点作为操作点（Unity `ratiotAcvPointOffset`） */
    INDEX_DISTAL,
    INDEX_TIP,
    MIDDLE_METACARPAL,
    /** 双手模式掌心环的根部锚点：Unity `jointHandCtrAncRoot = MiddleMetacarpal`（掌骨基部，靠腕侧） */
    MIDDLE_METACARPAL_BASE,
    /** 双手模式掌心环的顶部锚点：Unity `jointHandCtrAncTop = MiddleKnuckle`（掌指关节） */
    MIDDLE_KNUCKLE,
    MIDDLE_PROXIMAL,
    /** 中指中节（Unity `MiddleMiddle` 关节 14） */
    MIDDLE_MIDDLE,
    /** 中指远端（Unity `MiddleDistal` 关节 13） */
    MIDDLE_DISTAL,
    MIDDLE_TIP,
    RING_PROXIMAL,
    /** 无名指中节（Unity `RingMiddle` 关节 19） */
    RING_MIDDLE,
    /** 无名指远端（Unity `RingDistal` 关节 18） */
    RING_DISTAL,
    RING_TIP,
    /** 小指掌骨基部：双手模式横滑条根部锚点（Unity `jointHandCtrAncRoot = PinkyMetacarpal`） */
    LITTLE_METACARPAL,
    LITTLE_PROXIMAL,
    /** 小指中节（Unity `PinkyMiddle` 关节 24） */
    LITTLE_MIDDLE,
    /** 小指远端（Unity `PinkyDistal` 关节 23） */
    LITTLE_DISTAL,
    LITTLE_TIP,
    /** 拇指掌骨基部：双手模式竖滑条根部锚点（Unity `jointHandCtrAncRoot = ThumbMetacarpal`） */
    THUMB_METACARPAL,
    /** 拇指近节（Unity `ThumbTip` 按钮根部锚点） */
    THUMB_PROXIMAL,
    /** 拇指远端指节：双手模式竖滑条顶部锚点（Unity `jointHandCtrAncTop = ThumbDistal`） */
    THUMB_DISTAL,
    THUMB_TIP
}

/**
 * 单只手的一帧关节快照（世界坐标，单位米）。
 *
 * [rotations] 为骨骼局部旋转（与 Unity `MgrHandJointUnit` 写入 Transform.rotation 的是同一份
 * PICO/OpenXR 关节姿态）。双手模式的控件挂点需要它：Unity 的
 * `ctrCen.localPosition += offsetLocalPos + (0,-厚度,0)` 是在**骨骼局部坐标系**里叠加的。
 */
data class TrackedHand(
    val joints: Map<HandJointId, Vec3>,
    val tsNs: Long,
    val rotations: Map<HandJointId, Quat4> = emptyMap()
) {
    fun joint(id: HandJointId): Vec3? = joints[id]

    fun rotation(id: HandJointId): Quat4? = rotations[id]
}

/** 同一帧的左右手数据：两只手独立，任一只可为 null。 */
data class HandFrame(
    val left: TrackedHand?,
    val right: TrackedHand?
)
