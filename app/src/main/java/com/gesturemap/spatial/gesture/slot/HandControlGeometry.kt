package com.gesturemap.spatial.gesture.slot

import com.gesturemap.spatial.gesture.BoneCtrConfig
import com.gesturemap.spatial.gesture.HandJointId
import com.gesturemap.spatial.gesture.RingConfig
import com.gesturemap.spatial.gesture.RingPhase
import com.gesturemap.spatial.gesture.TrackedHand
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.boneCtrFrame
import com.gesturemap.spatial.gesture.palmBasis
import kotlin.math.abs

/**
 * 槽位重构路径的控件几何（纯 Kotlin，无引擎依赖）。
 *
 * 旧路径的挂点常量（`DUAL_RING_ANCHOR` / `DUAL_VTC_ANCHOR` / `DUAL_HOR_ANCHOR`）保持不动，
 * 这里独立定义一份：新路径改半径、改判定参数时不希望旧回归被连带影响。
 * 数值与旧双手 UI 同源，注释标明来源。
 */

/** 四指环半径：2026-12-06 第二轮真机反馈偏大，3.0 → 2.7cm（左右手共用）。 */
const val SLOT_RING4_RADIUS = 0.027f

/** 掌心环半径：2026-12-07 用户要求再缩 0.2cm，3.0 → 2.8cm（左右手共用）。 */
const val SLOT_PALM_RADIUS = 0.028f

/** 四指环向小指指尖方向平移量（米）：2026-12-07 用户要求 0.4cm。 */
const val SLOT_RING4_SHIFT_M = 0.004f

/**
 * 四指环沿**掌外法线（朝向用户）**的外偏量（米）：2026-12-07 第七轮二次反馈 1.5 → **1.9cm**。
 * 越贴近手越容易陷进肉里，整体朝用户方向抬起 0.4cm（显示与触发同步，只移环心）。
 */
const val SLOT_RING4_PLANE_OFFSET_M = 0.019f

/**
 * 四指环向**中指指尖**方向平移量（米）：2026-12-07 第七轮二次反馈 0.5cm。
 * 与 [SLOT_RING4_SHIFT_M]（小指侧）同为面内平移，两者叠加后环心整体偏向中指侧。
 */
const val SLOT_RING4_MIDDLE_SHIFT_M = 0.005f

/**
 * 掌心环向中指指尖方向平移量（米）：2026-12-07 用户要求 0.3cm → **0.4cm**。
 * 平移在环所在平面内进行（先把「环心→中指指尖」投影到环平面，再沿投影方向移动），
 * 因此不会改变环到掌心的法向距离，也不影响法向感应门。
 */
const val SLOT_PALM_SHIFT_M = 0.004f

/**
 * 掌心环沿**环法线（掌心朝向）**外移量（米）：2026-12-07 第七轮二次反馈 0.2 → **0.5cm**。
 * 与 [SLOT_PALM_SHIFT_M] 正交——那条在环平面内，这条垂直于环平面。
 * 掌根侧仍陷肉里，所以整体再朝掌心朝外抬 0.3cm。
 */
const val SLOT_PALM_NORMAL_SHIFT_M = 0.005f

/**
 * 掌心环整个平面绕「手掌横纹轴」倾斜的角度（度）：2026-12-07 第七轮二次反馈 2° → **7°**。
 * 正值 = 腕侧抬起远离手掌、指尖侧略压向手背——掌根肉厚，腕侧的环原来会陷进凹肉里按不到。
 */
const val SLOT_PALM_TILT_DEG = 7f

/**
 * 四指环中心死区（平面半径）：1.1 → 0.75cm（2026-12-06 第二轮，用户要求 −0.35cm）。
 * 死区内角度不可靠，判定为 HOVER 不写值；0.75cm 处 1mm 抖动 ≈ 7.6°，
 * 在 1.5 圈满量程下约占 1.4% 量程，仍可接受。
 */
const val SLOT_RING4_DEAD_ZONE_M = 0.0075f

/** 掌心环中心死区：本轮未调整，保持 1.1cm。 */
const val SLOT_PALM_DEAD_ZONE_M = 0.011f

/** 满量程弧长统一由 [RingSensitivity] 提供（曾经的重复常量已删除，避免改动不生效）。 */
private val SLOT_RING4_ARC_M: Float = RingSensitivity.RING4_FULL_SCALE_ARC_M
private val SLOT_PALM_PROGRESS_ARC_M: Float = RingSensitivity.PALM_PROGRESS_ARC_M
private val SLOT_PALM_CULL_ARC_M: Float = RingSensitivity.PALM_CULL_ARC_M

/** 按控件取环半径：四指环与掌心环在 2026-12-06 第二轮起不再等径。 */
fun slotRingRadius(control: ControlId): Float = when (control.kind) {
    ControlKind.PALM_RING -> SLOT_PALM_RADIUS
    else -> SLOT_RING4_RADIUS
}

/**
 * 四指环配置：沿用单手几何（中指指缝→指尖中点 + 指面基），只把半径/感应门收到实测值。
 * `senseRadius = 3.0cm` 是食指判定门（比可视半径 2.7cm 多 3mm 余量）；`minRadiusForAngle` 是中心死区。
 */
val SLOT_RING4_CONFIG = RingConfig(
    ctrRadius = SLOT_RING4_RADIUS,
    arcWholeSd = RingSensitivity.arcWholeSdRad(SLOT_RING4_RADIUS, SLOT_RING4_ARC_M),
    disVibe = 0.024f,
    disAcv = 0.018f,
    senseRadius = 0.030f,
    planeOffset = SLOT_RING4_PLANE_OFFSET_M,
    useFingerPlane = true,
    minRadiusForAngle = SLOT_RING4_DEAD_ZONE_M,
    prepareDurationMs = 0L,
    shiftToLittleTipM = SLOT_RING4_SHIFT_M,
    shiftToMiddleTipM = SLOT_RING4_MIDDLE_SHIFT_M
)

/**
 * 掌心环配置：几何用骨骼挂点（[SLOT_PALM_ANCHOR]），半径 2.8cm。
 * 左手掌心环控视频进度（满量程约 2 圈），右手掌心环控水平遮蔽（保持 5.67cm 物理弧长）。
 * `planeOffset` 只影响非骨骼几何，这里保留默认值即可。
 */
val SLOT_PALM_CONFIG = RingConfig(
    ctrRadius = SLOT_PALM_RADIUS,
    arcWholeSd = RingSensitivity.arcWholeSdRad(SLOT_PALM_RADIUS, SLOT_PALM_PROGRESS_ARC_M),
    disVibe = 0.024f,
    disAcv = 0.018f,
    senseRadius = 0.030f,
    planeOffset = 0.015f,
    useFingerPlane = false,
    minRadiusForAngle = SLOT_PALM_DEAD_ZONE_M,
    prepareDurationMs = 0L,
    shiftToMiddleTipM = SLOT_PALM_SHIFT_M,
    normalShiftM = SLOT_PALM_NORMAL_SHIFT_M,
    tiltDeg = SLOT_PALM_TILT_DEG
)

/** 掌心环挂点：Unity `PalmCrcSd`（MiddleMetacarpal→MiddleKnuckle 56%）。 */
val SLOT_PALM_ANCHOR = BoneCtrConfig(
    root = HandJointId.MIDDLE_METACARPAL_BASE,
    top = HandJointId.MIDDLE_KNUCKLE,
    ratio = 0.56f,
    offsetLocalPos = Vec3(0f, 0f, 0.015f),
    offsetEulerDeg = Vec3(-9f, 0f, 0f),
    thickness = 0.02f
)

/** 大鱼际条：Unity `MdrLindSdVtc`（ThumbMetacarpal→ThumbDistal 50%）。 */
val SLOT_THENAR_ANCHOR = BoneCtrConfig(
    root = HandJointId.THUMB_METACARPAL,
    top = HandJointId.THUMB_DISTAL,
    ratio = 0.5f,
    offsetLocalPos = Vec3(0.02f, 0.02f, 0f),
    offsetEulerDeg = Vec3(10f, 0f, 90f),
    thickness = 0.02f
)

/**
 * 右手大鱼际条：按左手镜像推导，只把骨骼局部 X 的平移取反（其余与左手一致）。
 *
 * 为什么只反 X：`offsetLocalPos=(0.02,0.02,0)` 叠加 `(0,-thickness,0)` 后净偏移为 `(0.02,0,0)`，
 * 沿**骨骼局部 X** 平移 2cm，决定条落在虎口内侧还是沿拇指上行；右手骨骼局部 X 与左手镜像时，
 * 同号会让条沿拇指方向偏 2cm（2026-12-06 第二轮真机反馈「右手大鱼际位置不对」）。
 * 旋转 `offsetEulerDeg` 不用动：条的長轴取骨骼 Z，X 镜像只会让条沿同一条线反向（对称不可见）。
 *
 * 真机确认项：若右手条反而偏到原来相反的一侧，把这里的 `-0.02f` 改回 `0.02f` 即可（单点回退）。
 */
val SLOT_THENAR_ANCHOR_R = SLOT_THENAR_ANCHOR.copy(
    offsetLocalPos = Vec3(-0.02f, 0.02f, 0f)
)

/** 按手侧取大鱼际挂点（右手用镜像配置）。 */
fun thenarAnchorFor(side: HandSide): BoneCtrConfig =
    if (side == HandSide.RIGHT) SLOT_THENAR_ANCHOR_R else SLOT_THENAR_ANCHOR

/** 小鱼际条：Unity `MdrLindSdHor`（LittleMetacarpal→LittleProximal 70%）。 */
val SLOT_HYPOTHENAR_ANCHOR = BoneCtrConfig(
    root = HandJointId.LITTLE_METACARPAL,
    top = HandJointId.LITTLE_PROXIMAL,
    ratio = 0.7f,
    offsetLocalPos = Vec3(0f, -0.005f, 0f),
    offsetEulerDeg = Vec3(-10f, 0f, 0f),
    thickness = 0.02f
)

/**
 * 小鱼际条沿掌法线外抬量（米）：2026-12-07 用户反馈「太靠近手掌」，
 * 显示与触发同时向远离手心方向偏移 0.5cm。只改条心，不改长轴/感应长度。
 */
const val SLOT_HYPOTHENAR_LIFT_M = 0.005f

/** 条滑条感应参数：与旧双手线滑条一致。 */
const val SLOT_BAR_HALF_LEN = 0.026f
const val SLOT_BAR_SENSE_DIST = 0.035f
const val SLOT_BAR_TRIGGER_DIST = 0.020f
const val SLOT_BAR_LATERAL_LIMIT = 0.018f
const val SLOT_BAR_LATERAL_ACTIVE = 0.010f
const val SLOT_BAR_END_MARGIN = 0.012f

/** 虎口条中点沿掌法线外抬（米）。 */
const val SLOT_WEB_LIFT_M = 0.004f

/**
 * 虎口条**显示**沿掌法线额外外抬量（米）：2026-12-07 用户要求 0.5cm，第七轮再 +0.4cm → **0.9cm**。
 *
 * 只移动可视部分（底条 / 高光 / 触点 / 浮动标签），**不移动触发判定**——
 * [BarGeometry.center] 仍是探针与取值基准，手指按在原位依然生效。
 */
const val SLOT_WEB_DISPLAY_LIFT_M = 0.009f

/**
 * 条滑条的**显示专用**外抬量（米）。
 *
 * 与 [BarGeometry.center]（触发基准）分离：渲染层把可视元素沿法线再外抬这么多，
 * 探针/取值完全不受影响。目前只有虎口条需要，其余条为 0。
 */
fun barDisplayLift(control: ControlId): Float =
    if (control.kind == ControlKind.WEB_BAR) SLOT_WEB_DISPLAY_LIFT_M else 0f

/** 虎口条可视长度相对两关节距离的比例（感应长度仍取完整距离）。 */
const val SLOT_WEB_VISUAL_RATIO = 0.85f

/**
 * 一条控件（条滑条）的几何。
 *
 * - [center] 中心（Stage 全局坐标）
 * - [longAxis] 长度轴（单位向量，值沿它增大）
 * - [lateralAxis] 宽度轴（单位向量）
 * - [normal] 平面法线（朝掌外）
 * - [halfLen] 感应半长
 * - [visualHalfLen] 可视半长（虎口条比感应短）
 */
data class BarGeometry(
    val center: Vec3,
    val longAxis: Vec3,
    val lateralAxis: Vec3,
    val normal: Vec3,
    val halfLen: Float,
    val visualHalfLen: Float
) {
    /** 长度方向的归一化位置（0=起点，1=终点）。 */
    fun normalized(alongM: Float): Float =
        ((alongM + halfLen) / (2f * halfLen)).coerceIn(0f, 1f)

    /** 平面内一点（渲染高光块/触点用）。 */
    fun pointAt(alongM: Float): Vec3 = center + longAxis * alongM
}

/** 条滑条的只读探针结果。 */
data class BarProbe(
    val geometry: BarGeometry?,
    val phase: RingPhase,
    val alongM: Float,
    val lateralM: Float,
    val normalM: Float,
    val signedNormalM: Float,
    val point: Vec3?
) {
    val normalized: Float
        get() = geometry?.normalized(alongM) ?: 0f
}

/**
 * 右手四指环配置：右手 `right = little - index` 镜像，`right×up` 指向掌内，
 * 因此翻转 right/normal，让环面浮在掌外侧；角度方向随之翻转，由 runtime 的 invert 表补偿。
 */
val SLOT_RING4_CONFIG_R = SLOT_RING4_CONFIG.copy(flipNormal = true)

/**
 * 右手掌心环配置：骨骼旋转（若存在）的 -Y 为掌外，不需要翻 normal；
 * 仅退化路径用 `outwardSign = -1` 修正 palmBasis 的镜像。
 * 2026-12-09 用户把右手掌心环改为控制不透明度，并要求「灵敏度减半」：
 * 满量程弧长在 [RingSensitivity.PALM_CULL_ARC_M] 基础上翻倍（同样手指行程只走一半量程）。
 */
val SLOT_PALM_CONFIG_R = SLOT_PALM_CONFIG.copy(
    flipNormal = false,
    arcWholeSd = RingSensitivity.arcWholeSdRad(SLOT_PALM_RADIUS, RingSensitivity.PALM_OPACITY_ARC_M)
)

/**
 * 左手 5 控件里的三条“条”几何；[control] 只接受三个条类型。
 * 环几何由 [com.gesturemap.spatial.gesture.PalmRingSlider] 负责（复用已验证的基向量）。
 *
 * 右手 `palmBasis().third` 是镜像的（指向掌内），这里按手侧取真正的掌外方向；
 * 左右手都只做这一处修正，旧路径的 `palmBasis` 语义不变。
 */
fun slotBarGeometry(hand: TrackedHand, control: ControlId): BarGeometry? {
    val rawOutward = palmBasis(hand)?.third ?: return null
    val outward = if (control.side == HandSide.RIGHT) -rawOutward else rawOutward
    return when (control.kind) {
        ControlKind.THENAR_BAR -> boneBarGeometry(hand, thenarAnchorFor(control.side), outward)
        ControlKind.HYPOTHENAR_BAR ->
            boneBarGeometry(hand, SLOT_HYPOTHENAR_ANCHOR, outward, SLOT_HYPOTHENAR_LIFT_M)
        ControlKind.WEB_BAR -> webBarGeometry(hand, outward)
        else -> null
    }
}

/**
 * 骨骼挂点条：长轴取 ctrCen 局部 Z，宽度轴取法线×长轴。
 * 法线优先用骨骼 Y，但按掌外方向校正符号（右手骨骼局部轴镜像时不会反过来）。
 *
 * @param liftM 沿掌外法线额外外抬（米），用于「条太贴手掌」的偏移；显示与触发共用同一个条心。
 */
private fun boneBarGeometry(
    hand: TrackedHand,
    cfg: BoneCtrConfig,
    outward: Vec3,
    liftM: Float = 0f
): BarGeometry? {
    val frame = boneCtrFrame(hand, cfg, outward) ?: return null
    val normal = if (frame.y.dot(outward) >= 0f) frame.y else -frame.y
    val longRaw = frame.z - normal * frame.z.dot(normal)
    val longAxis = longRaw.normalized()
    if (longAxis.isNearZero()) return null
    val lateral = longAxis.cross(normal).normalized()
    if (lateral.isNearZero()) return null
    return BarGeometry(
        center = frame.center + normal * liftM,
        longAxis = longAxis,
        lateralAxis = lateral,
        normal = normal,
        halfLen = SLOT_BAR_HALF_LEN,
        visualHalfLen = SLOT_BAR_HALF_LEN
    )
}

/**
 * 虎口条：两端 = THUMB_METACARPAL 与 INDEX_MIDDLE；中点沿掌法线外抬 4mm；
 * 长轴 = 两端连线投影到掌面；可视长度 0.85×两关节距离。
 */
private fun webBarGeometry(hand: TrackedHand, outward: Vec3): BarGeometry? {
    val a = hand.joint(HandJointId.THUMB_METACARPAL) ?: return null
    val b = hand.joint(HandJointId.INDEX_MIDDLE) ?: return null
    val span = b - a
    val distance = span.length()
    if (distance < 0.02f) return null
    val longRaw = span - outward * span.dot(outward)
    val longAxis = longRaw.normalized()
    if (longAxis.isNearZero()) return null
    val lateral = longAxis.cross(outward).normalized()
    if (lateral.isNearZero()) return null
    return BarGeometry(
        center = (a + b) * 0.5f + outward * SLOT_WEB_LIFT_M,
        longAxis = longAxis,
        lateralAxis = lateral,
        normal = outward,
        halfLen = distance * 0.5f,
        visualHalfLen = distance * 0.5f * SLOT_WEB_VISUAL_RATIO
    )
}

/**
 * 只读判定：点是否落在条滑条感应区/激活区。
 *
 * 与 [com.gesturemap.spatial.gesture.PalmRingSlider.probe] 同语义：无滞回、不写状态，
 * 供控制位仲裁每帧对多个候选调用。
 */
fun BarGeometry.probe(point: Vec3?): BarProbe {
    if (point == null) {
        return BarProbe(
            this, RingPhase.IDLE, 0f, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
            0f, null
        )
    }
    val d = point - center
    val signed = d.dot(normal)
    val normalM = abs(signed)
    val inPlane = d - normal * signed
    val along = inPlane.dot(longAxis)
    val lateral = inPlane.dot(lateralAxis)
    val phase = when {
        normalM > SLOT_BAR_SENSE_DIST ||
            abs(lateral) > SLOT_BAR_LATERAL_LIMIT ||
            abs(along) > halfLen + SLOT_BAR_END_MARGIN -> RingPhase.IDLE
        normalM > SLOT_BAR_TRIGGER_DIST ||
            abs(lateral) > SLOT_BAR_LATERAL_ACTIVE -> RingPhase.HOVER
        else -> RingPhase.ACTIVE
    }
    return BarProbe(this, phase, along, lateral, normalM, signed, point)
}
