package com.gesturemap.spatial.gesture

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 环半径常量（米）：固定 3cm，不随掌长缩放。 */
const val PALM_RING_RADIUS = 0.03f

/** 掌心环形滑条的参数（默认值全部来自 Unity `MgrHandCrcSd` 的实测配置）。 */
data class RingConfig(
    /** 环半径（米）：固定 3cm 常量，不再按掌长缩放 */
    val ctrRadius: Float = PALM_RING_RADIUS,
    /** 满量程对应的累计弧度，Unity arcWholeSd = 30；本项目取 60（灵敏度减半：滑动同样距离值变化为一半） */
    val arcWholeSd: Float = 60f,
    /**
     * 离开感应区的距离（米），量到「环平面」而非掌面（环平面已外偏 planeOffset）。
     * 由旧值 0.035 按 3cm/4.5cm 同比收敛到 0.024，避免感应区大于环半径本身。
     */
    val disVibe: Float = 0.024f,
    /** 判定为接触的距离（米），同样按半径比例由 0.028 收敛到 0.018（留 6mm 悬停过渡带） */
    val disAcv: Float = 0.018f,
    /**
     * 感应半径（米），**与视觉半径解耦**：视觉半径固定 3cm，但拇指绕掌心的自然弧线约 4~5cm，
     * 若用 3cm 作平面闸门会让拇指一直被判出界（真机回归的直接原因之一）。
     * 取旧版实际生效值（0.045×掌长比 ≈ 5cm）的下限 4.5cm。
     */
    val senseRadius: Float = 0.045f,
    /** 环沿掌心法线向外偏移（米），避免与手模穿插 */
    val planeOffset: Float = 0.015f,
    /** 法线是否翻转（真机实测朝向不对时置 true） */
    val flipNormal: Boolean = false,
    /**
     * 单手环平面是否跟随「四指指面」（true）还是固定平行掌面（false）。
     * 双手模式由骨骼挂点决定朝向，不受此项影响。
     */
    val useFingerPlane: Boolean = true,
    /** 拇指到环心距离小于该值时角度不可靠，不累计 */
    val minRadiusForAngle: Float = 0.003f,
    /** 准备期时长（毫秒）：进入 ACTIVE 后此期间内不改变属性值，仅更新方向基准；测试时可设为 0 */
    val prepareDurationMs: Long = 500L,
    /** 单帧最大角度增量（弧度）：超过此值判定为骨骼点跳变，丢弃该帧值变化但更新方向基准。默认 30° */
    val maxDeltaPerFrameRad: Float = (Math.PI / 6.0).toFloat(),
    /**
     * 环心沿掌面向小指指尖方向平移（米）：四指环专用（2026-12-07 用户要求 0.4cm）。
     * 只移动环心，不改半径/感应门；掌心环走 [shiftToMiddleTipM]。
     */
    val shiftToLittleTipM: Float = 0f,
    /**
     * 环心沿掌面向中指指尖方向平移（米）：掌心环专用（2026-12-07 用户要求 0.3cm）。
     * 骨骼挂点路径与退化路径都会应用；旧双手路径用默认 0，不受影响。
     */
    val shiftToMiddleTipM: Float = 0f,
    /**
     * 环心沿环法线（掌心朝向）外移量（米）：掌心环专用（2026-12-07 第七轮用户要求 0.2cm）。
     * 与 [shiftToMiddleTipM] 正交——那条在环平面内，这条垂直于环平面。
     */
    val normalShiftM: Float = 0f,
    /**
     * 整个环平面绕「手掌横纹轴」（即环的 [RingGeometry.right]）倾斜的角度（度）：
     * 掌心环专用（2026-12-07 第七轮用户要求 2°）。
     *
     * 正值 = **腕侧（−up）沿掌心外法线抬起、指尖侧（+up）略压向手背**，
     * 因为掌根肉厚，腕侧的环容易陷进肉里按不到。
     * `right` 轴本身不变（绕它旋转），所以环在手掌横向上的朝向不受影响。
     */
    val tiltDeg: Float = 0f
)

enum class RingPhase { IDLE, HOVER, ACTIVE }

/**
 * Unity 手部控制器挂点参数（`BaseMgrHandCtr` 的序列化字段）。
 *
 * 摆放公式（与 Unity 1:1）：
 * ```
 * anchor  = rootP + (topP - rootP) * ratio
 * ctrCen.parent = root 骨骼
 * ctrCen.rotation = rootRot * Euler(offsetEulerDeg)
 * ctrCen.localPosition = Inv(rootRot) * (anchor - rootP) + offsetLocalPos + (0, -thickness, 0)
 * ```
 * 其中 `thickness = dftReferThinkness`：骨骼局部 Y 轴由手心指向手背，因此 -Y 让控件浮在掌面外侧。
 */
data class BoneCtrConfig(
    val root: HandJointId,
    val top: HandJointId,
    val ratio: Float,
    val offsetLocalPos: Vec3 = Vec3.ZERO,
    val offsetEulerDeg: Vec3 = Vec3.ZERO,
    val thickness: Float = 0.02f
)

/**
 * 一帧内算出的 Unity 风格控件坐标系。
 *
 * [x]/[y]/[z] 对应 Unity `ctrCen` 的局部 X/Y/Z 轴（世界方向）：
 * 平面的两条轴是 X 与 Z，Y 是平面法线（指向手背一侧）；触控判定用的就是 `|localY|`。
 */
data class BoneCtrFrame(
    val anchor: Vec3,
    val center: Vec3,
    val x: Vec3,
    val y: Vec3,
    val z: Vec3,
    /** ctrCen 的世界旋转；骨骼旋转缺失、退化为掌面近似时为 null */
    val rotation: Quat4?,
    val usedBoneRotation: Boolean
)

/**
 * 按 Unity `BaseMgrHandCtr.setCtrCenPos` 计算控件坐标系；关节缺失时返回 null。
 *
 * [outwardHint] 是掌心朝外方向（`palmBasis` 的 normal），仅在骨骼旋转缺失时用于退化摆放。
 */
fun boneCtrFrame(
    hand: TrackedHand,
    cfg: BoneCtrConfig,
    outwardHint: Vec3?
): BoneCtrFrame? {
    val rootP = hand.joint(cfg.root) ?: return null
    val topP = hand.joint(cfg.top) ?: return null
    val span = topP - rootP
    if (span.length() < 1e-5f) return null
    val anchor = rootP + span * cfg.ratio
    val localOffset = cfg.offsetLocalPos + Vec3(0f, -cfg.thickness, 0f)

    val qRoot = hand.rotation(cfg.root)
    if (qRoot != null) {
        val q = qRoot.normalized() *
            quatFromEulerUnity(cfg.offsetEulerDeg.x, cfg.offsetEulerDeg.y, cfg.offsetEulerDeg.z)
        return BoneCtrFrame(
            anchor = anchor,
            center = anchor + rotate(qRoot, localOffset),
            x = rotate(q, Vec3(1f, 0f, 0f)),
            y = rotate(q, Vec3(0f, 1f, 0f)),
            z = rotate(q, Vec3(0f, 0f, 1f)),
            rotation = q,
            usedBoneRotation = true
        )
    }

    // ---- 退化路径：没有骨骼旋转时，用掌面基近似（Y 仍取「手背侧」，保证 -厚度 指向掌外）----
    val outward = outwardHint ?: return null
    val (right, up, _) = palmBasis(hand) ?: return null
    val yAxis = -outward
    val zAxis = up
    val xAxis = yAxis.cross(zAxis).normalized()
    if (xAxis.isNearZero()) return null
    val center = anchor +
        xAxis * localOffset.x +
        yAxis * localOffset.y +
        zAxis * localOffset.z
    return BoneCtrFrame(
        anchor = anchor,
        center = center,
        x = xAxis,
        y = yAxis,
        z = zAxis,
        rotation = null,
        usedBoneRotation = false
    )
}

/**
 * 环的几何：center 为环心（**全局/Stage 坐标**，使用前必须转换到实体所在空间），
 * anchorCenter 为环锚点（中指指缝到中指指尖的中点，同一坐标空间，用于校验外偏量），
 * right/up 为环平面内两条正交轴，normal 为环朝向（右手系 x×y=z）。
 */
data class RingGeometry(
    val center: Vec3,
    val anchorCenter: Vec3,
    val right: Vec3,
    val up: Vec3,
    val normal: Vec3,
    val radius: Float
) {
    /** 环平面内角度为 angleRad 的点（世界坐标）。 */
    fun pointAt(angleRad: Float): Vec3 =
        center + right * (cos(angleRad) * radius) + up * (sin(angleRad) * radius)
}

data class RingOutput(
    val phase: RingPhase,
    /** 属性当前值（与传入的 currentValue 同一量纲，滑动时被改写） */
    val value: Float,
    /** 本帧是否真的改变了值 */
    val changed: Boolean,
    /** 接触点在环平面内的角度（弧度），没有接触时为 null */
    val contactAngleRad: Float?,
    /** 接触点世界坐标 */
    val contactPos: Vec3?,
    val geometry: RingGeometry?,
    val valueNormalized: Float,
    val debugDelta: Float = 0f,
    val debugCross: Float = 0f,
    val debugBase: Float = 0f,
    val debugAccum: Float = 0f,
    /** 拇指到环平面的有符号距离（米），>0 表示拇指在环正面（掌侧） */
    val debugSignedDist: Float = 0f,
    /** 拇指到环心的平面内距离（米） */
    val debugPlanarDist: Float = 0f,
    /** 法线翻转状态：-1 表示已按拇指侧翻转，+1 表示用默认基 */
    val debugNormalSign: Float = 1f,
    /**
     * 本帧值增量（与 value 同量纲）。
     *
     * 新控制位路径只取这个增量加到“当前实时值”上：播放进度会自己前进，
     * 若沿用“进入基准 + 累积”，手指停住也会被每帧判成值变化并反复 seek。
     */
    val valueStep: Float = 0f
)

/**
 * 只读探针结果：不推进滑条内部任何状态，供控制位仲裁与点击判定使用。
 *
 * [planarM]/[normalM] 都是相对环面的绝对距离；[angleRad] 为触点在环平面内的角度。
 * [phase] 使用无滞回的即时阈值（仲裁每帧重算，不需要粘滞）。
 */
data class RingProbe(
    val geometry: RingGeometry?,
    val phase: RingPhase,
    val planarM: Float,
    val normalM: Float,
    val signedNormalM: Float,
    val angleRad: Float?,
    val point: Vec3?
)

/**
 * 主菜单模式的滑动输出。
 *
 * 主菜单模式下，环形滑动用于在选项列表中循环滚动选择，不直接修改属性值。
 * 拇指离开环面（phase 从 ACTIVE 退出）时由调用方确认选择。
 */
data class MenuUpdateResult(
    val phase: RingPhase,
    /** 本帧滚动的项数：正=上一项（顺时针），负=下一项（逆时针），0=未跨越阈值 */
    val steps: Int,
    /** 接触点在环平面内的角度（弧度），没有接触时为 null */
    val contactAngleRad: Float?,
    /** 接触点世界坐标 */
    val contactPos: Vec3?,
    val geometry: RingGeometry?,
    /** 拇指到环平面的有符号距离（米），用于调试 */
    val debugSignedDist: Float = 0f,
    /** 拇指到环心的平面内距离（米），用于调试 */
    val debugPlanarDist: Float = 0f,
    /** 本帧的角度增量（弧度，带符号，正=顺时针） */
    val debugSignedDelta: Float = 0f,
    /**
     * 拇指离开环面且稳定超过防抖帧数 → 确认选择。
     * 调用方应仅在 confirmed=true 时确认选择，避免抖动/误触。
     */
    val confirmed: Boolean = false
)

/**
 * 单手掌心环形滑条：环锚点为左手中指「指缝→指尖」的中点，左手拇指尖为操作点。
 *
 * 与 Unity 一致的部分：
 * - 两层距离判定（到掌面垂直距离 disVibe/disAcv + 到环心的平面距离 ctrRadius）；
 * - 每帧夹角增量 = acos(dot(prevDir, curDir))（弧度，未做角度换算），除以 arcWholeSd；
 * - 叉乘符号决定增减方向（负 → 增大）。
 *
 * 与 Unity 的差异（用户明确要求）：
 * - 累积量本身也钳制在属性范围内，到位即停；反向立即生效，不做"超额累积 + 回退死区"。
 * - 环锚点不在四指指根中心，而在中指指缝（MIDDLE_PROXIMAL）到中指指尖（MIDDLE_TIP）的中点。
 */
class PalmRingSlider(
    private val config: RingConfig = RingConfig(),
    /**
     * 非 null 时按 Unity `MdrCrcSd` 的骨骼挂点摆放（双手模式）；
     * 为 null 时保持原有「中指指根→指尖中点」逻辑（单手模式，行为不变）。
     */
    private val boneAnchor: BoneCtrConfig? = null,
    /**
     * 掌外方向修正：`palmBasis().third` 对右手是镜像的（指向掌内），右手掌心环传 -1。
     * 只影响骨骼挂点的退化路径（无骨骼旋转时）；有骨骼旋转时以骨骼 Y 为准。
     */
    private val outwardSign: Float = 1f
) {

    private var prevPhase = RingPhase.IDLE
    private var baseValue = 0f
    private var accum = 0f
    /** 上一帧拇指尖的世界坐标，用于 3D 空间内计算带符号角度增量（避免基向量逐帧变化导致方向误判） */
    private var prevThumbTip: Vec3? = null
    private var hasPrev = false

    // ---- 防误触机制 ----
    /** 离开滞回系数：一旦进入 ACTIVE，需要离开更远（阈值×此系数）才算退出 */
    private val leaveHysteresis = 1.5f
    /** 准备期时长（纳秒）：进入 ACTIVE 后此期间内不改变属性值 */
    private val prepareDurationNanos = config.prepareDurationMs * 1_000_000L
    /** 进入 ACTIVE 的时间戳（纳秒），用于准备期判定 */
    private var activeStartTimeNanos = 0L

    // ---- 主菜单模式专用状态 ----
    /** 主菜单模式下累积的带符号角度（弧度），每超过 menuStepAngle 切换一项 */
    private var menuAccumAngle = 0f
    /** 切换一项对应的滑动角度（弧度）：45 度 */
    private val menuStepAngle = (Math.PI / 4.0).toFloat()
    /** 主菜单「离开防抖」：phase 离开 ACTIVE 后需连续非 ACTIVE 这么多帧才确认选择（约 150ms@30fps） */
    private val menuLeaveDebounceFrames = 5
    private var menuLeaveFrames = 0
    /** 是否已接触过滑条（进入过 ACTIVE）：从未接触时即使一直 IDLE 也不应确认选择 */
    private var menuTouched = false

    /**
     * 环平面朝向：由左手关节的解剖学不变量直接推出（见 [geometry] 的推导），
     * 不再靠拇指逐帧试符号（贴平面时符号不可靠，容易锁死错误方向）。
     * 真机若仍相反，用 [RingConfig.flipNormal] 手动翻转。
     */
    private val flipSign: Float
        get() = if (config.flipNormal) -1f else 1f

    fun reset() {
        prevPhase = RingPhase.IDLE
        baseValue = 0f
        accum = 0f
        prevThumbTip = null
        hasPrev = false
    }

    /** 重置主菜单模式的内部状态（进入主菜单或拇指离开后调用）。 */
    fun resetMenu() {
        menuAccumAngle = 0f
        prevPhase = RingPhase.IDLE
        prevThumbTip = null
        hasPrev = false
        menuLeaveFrames = 0
        menuTouched = false
    }

    /** 由左手关节计算环几何；关节不全时返回 null。 */
    fun geometry(hand: TrackedHand): RingGeometry? {
        val anchorCfg = boneAnchor
        if (anchorCfg != null) return boneAnchorGeometry(hand, anchorCfg)

        // 环锚点的下端点取「中指指缝」（MIDDLE_PROXIMAL，掌指关节/指根分叉处），
        // 不用 MIDDLE_METACARPAL：真机上掌骨关节可能落在手掌内部，会让环整体压向掌心。
        // 上端点取中指指尖，两者中点即滑条中心（2026-12-05 用户真机反馈修正）。
        val middleRoot = hand.joint(HandJointId.MIDDLE_PROXIMAL) ?: return null
        val middleTip = hand.joint(HandJointId.MIDDLE_TIP) ?: return null

        val anchorCenter = (middleTip + middleRoot) * 0.5f

        // 复用公共基向量计算，保证与食拇环形滑动朝向一致。
        // 2026-12-07 第七轮真机反馈：旧版把指面倾斜限制在 45° 内，环的指尖侧会沉到手指背面。
        // 现在改用「四指指尖 + 四指指根掌缝」8 点拟合的指面（fittedFingerPlane），
        // 关节缺失/退化时它内部回退 palmBasis；旧行为可用 useFingerPlane=false 恢复。
        val basis = (if (config.useFingerPlane) fittedFingerPlane(hand) else palmBasis(hand))
            ?: return null
        var (right, up, normal) = basis

        // 手动备用开关：真机若发现法线仍相反（驱动关节约定与推导不符），置 flipNormal = true。
        // right 与 normal 同步翻转，保持 right × up = normal（quatFromBasis 的右手系前提）。
        if (config.flipNormal) {
            right = -right
            normal = -normal
        }

        // 半径固定 3cm 常量（用户实测反馈：原按掌长缩放最大可放到 8cm，过大）
        val radius = config.ctrRadius

        // 2026-12-07 用户要求：四指环整体向小指指尖方向平移 0.4cm（显示与触发同步，只移环心）。
        var center = anchorCenter
        if (config.shiftToLittleTipM != 0f) {
            val littleTip = hand.joint(HandJointId.LITTLE_TIP)
            if (littleTip != null) {
                val d = littleTip - anchorCenter
                val inPlane = d - normal * d.dot(normal)
                if (!inPlane.isNearZero()) {
                    center += inPlane.normalized() * config.shiftToLittleTipM
                }
            }
        }

        // 2026-12-07 第七轮二次反馈：四指环再向中指指尖方向平移 0.5cm（同为面内平移）。
        if (config.shiftToMiddleTipM != 0f) {
            val middleTip = hand.joint(HandJointId.MIDDLE_TIP)
            if (middleTip != null) {
                val d = middleTip - anchorCenter
                val inPlane = d - normal * d.dot(normal)
                if (!inPlane.isNearZero()) {
                    center += inPlane.normalized() * config.shiftToMiddleTipM
                }
            }
        }

        return RingGeometry(
            center = center + normal * config.planeOffset,
            anchorCenter = anchorCenter,
            right = right,
            up = up,
            normal = normal,
            radius = radius
        )
    }

    /**
     * 双手模式掌心环的几何：严格复刻 Unity `MdrCrcSd` 的挂点。
     *
     * - 锚点 = MiddleMetacarpal → MiddleKnuckle 的 56% 点（Unity ratioHandCtrAncOffset=0.56）
     * - 中心 = 锚点 + 骨骼旋转 × ((0,0,0.015) + (0,-0.02,0))
     * - 平面轴 = ctrCen 的 X（横）与 Z（平面内上方向），法线取 -Y（朝掌外，便于渲染朝向）
     */
    private fun boneAnchorGeometry(hand: TrackedHand, cfg: BoneCtrConfig): RingGeometry? {
        val outwardHint = palmBasis(hand)?.third?.let { it * outwardSign }
        var frame = boneCtrFrame(hand, cfg, outwardHint) ?: return null

        // 右手骨骼局部轴可能镜像：若 -Y 把环心推到了掌内，翻转局部 X/Y 并重算中心。
        // 只影响“环心落在掌内”的异常帧；左手/正确约定的骨骼不会触发。
        if (outwardHint != null) {
            val offset = frame.center - frame.anchor
            if (offset.dot(outwardHint) < 0f) {
                val x2 = -frame.x
                val y2 = -frame.y
                val local = cfg.offsetLocalPos + Vec3(0f, -cfg.thickness, 0f)
                val center2 = frame.anchor +
                    x2 * local.x +
                    y2 * local.y +
                    frame.z * local.z
                frame = frame.copy(center = center2, x = x2, y = y2)
            }
        }

        // Unity 平面轴是 X/Z，法线是 Y（指向手背）；取 -Y 让环面朝掌心外（面向使用者）。
        // 右手骨骼轴镜像时用 flipNormal 把 right/normal 一起翻转，保持 right×up=normal。
        var right = frame.x
        var up = frame.z
        var normal = -frame.y
        if (config.flipNormal) {
            right = -right
            normal = -normal
        }

        // 2026-12-07 第七轮用户要求：整个环平面绕「手掌横纹轴」（right）倾斜 tiltDeg。
        // 正值 = 腕侧（−up）沿 +normal 抬起、指尖侧（+up）略压向 −normal（手背侧）。
        // 因为掌根肉厚，腕侧的环原来容易陷进肉里按不到；倾斜后腕侧浮出、掌心侧贴住凹陷。
        if (config.tiltDeg != 0f) {
            val t = Math.toRadians(config.tiltDeg.toDouble()).toFloat()
            val c = cos(t)
            val s = sin(t)
            // 注意符号：up 向 −normal 侧偏，等价于「腕侧(−up) 抬起、指尖侧(+up) 下压」。
            // 反号会让腕侧反而陷得更深——这是本项最容易写错的地方。
            val upTilted = up * c - normal * s
            val normalTilted = normal * c + up * s
            up = upTilted.normalized()
            normal = normalTilted.normalized()
        }

        // 2026-12-07：掌心环沿法线（掌心朝向）外移 0.2cm；面内平移仍朝中指指尖。
        var center = frame.center + normal * config.normalShiftM
        if (config.shiftToMiddleTipM != 0f) {
            val middleTip = hand.joint(HandJointId.MIDDLE_TIP)
            if (middleTip != null) {
                val d = middleTip - frame.center
                val inPlane = d - normal * d.dot(normal)
                if (!inPlane.isNearZero()) {
                    center += inPlane.normalized() * config.shiftToMiddleTipM
                }
            }
        }

        return RingGeometry(
            center = center,
            anchorCenter = frame.anchor,
            right = right,
            up = up,
            normal = normal,
            radius = config.ctrRadius
        )
    }

    /**
     * 判断某点（双手模式下传右手食指指尖）是否落在环的感应区内。
     *
     * 边界与 [update] 的 IDLE 判定同源：法向距离 > [RingConfig.disVibe] 或平面距离 >
     * [RingConfig.senseRadius] 即为区外。只做判定，不改变滑条状态，供调用方压制误触。
     */
    fun isPointInSenseZone(hand: TrackedHand?, point: Vec3?): Boolean {
        if (point == null) return false
        val geom = hand?.let { geometry(it) } ?: return false
        val d = point - geom.center
        val signedDist = d.dot(geom.normal)
        val inPlane = d - geom.normal * signedDist
        return abs(signedDist) <= config.disVibe && inPlane.length() <= config.senseRadius
    }

    /**
     * 只读探针：算几何、相位与距离，但不碰 [prevThumbTip]/[accum]/[prevPhase] 等内部状态。
     *
     * 为什么要单独一层：控制位仲裁需要每帧同时评估多个“控件 × 操作者”候选，
     * 若直接调用 [update]，非 owner 的候选也会推进滑条累积，轮到它时值会跳。
     * 只有最终 owner 才允许调用 [update] 写值。
     */
    fun probe(hand: TrackedHand?, point: Vec3?): RingProbe {
        val geom = hand?.let { geometry(it) }
        if (geom == null || point == null) {
            return RingProbe(
                geom, RingPhase.IDLE,
                Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, 0f, null, point
            )
        }
        val d = point - geom.center
        val signedDist = d.dot(geom.normal)
        val vDist = abs(signedDist)
        val inPlane = d - geom.normal * signedDist
        val planarDist = inPlane.length()
        val angle = kotlin.math.atan2(inPlane.dot(geom.up), inPlane.dot(geom.right))
        val phase = when {
            vDist > config.disVibe || planarDist > config.senseRadius -> RingPhase.IDLE
            vDist > config.disAcv -> RingPhase.HOVER
            planarDist < config.minRadiusForAngle -> RingPhase.HOVER
            else -> RingPhase.ACTIVE
        }
        return RingProbe(geom, phase, planarDist, vDist, signedDist, angle, point)
    }

    /**
     * 推进一帧。
     *
     * @param hand 当前帧左手（环几何始终由左手决定）；为 null 表示无手
     * @param currentValue 属性当前值（用于按键按下瞬间的基准）
     * @param minValue / maxValue 属性范围（边界由此决定，不由环形状决定）
     * @param activePoint 外部指定的操作点（双手模式传右手食指指尖）；仅当 [useThumb] 为 false 时生效
     * @param useThumb 是否用左手拇指作为操作点（单手模式）
     */
    fun update(
        hand: TrackedHand?,
        currentValue: Float,
        minValue: Float,
        maxValue: Float,
        activePoint: Vec3? = null,
        useThumb: Boolean = true
    ): RingOutput {
        val geom = hand?.let { geometry(it) }
        val thumb = if (useThumb) hand?.joint(HandJointId.THUMB_TIP) else activePoint
        if (geom == null) {
            reset()
            return RingOutput(RingPhase.IDLE, currentValue, false, null, null, null, norm(currentValue, minValue, maxValue))
        }
        // 几何有效但操作点缺失（双手模式下右手整手没数据）：环保持可见但不可触发。
        // 只让底环继续跟随左手显示；高光弧/触点因 phase != ACTIVE 自动隐藏。
        if (thumb == null) {
            reset()
            return RingOutput(RingPhase.IDLE, currentValue, false, null, null, geom, norm(currentValue, minValue, maxValue))
        }

        val d = thumb - geom.center
        val signedDist = d.dot(geom.normal)
        val vDist = abs(signedDist)
        val inPlane = d - geom.normal * signedDist
        val planarDist = inPlane.length()
        val angle = kotlin.math.atan2(inPlane.dot(geom.up), inPlane.dot(geom.right))
        val now = System.nanoTime()

        // 滞回：一旦进入 ACTIVE，所有离开阈值（含 disAcv）都放大 1.5 倍，避免边界抖动误判为离开
        val leaveVibe = if (prevPhase == RingPhase.ACTIVE) config.disVibe * leaveHysteresis else config.disVibe
        val leaveSense = if (prevPhase == RingPhase.ACTIVE) config.senseRadius * leaveHysteresis else config.senseRadius
        val leaveAcv = if (prevPhase == RingPhase.ACTIVE) config.disAcv * leaveHysteresis else config.disAcv
        val phase = when {
            vDist > leaveVibe || planarDist > leaveSense -> RingPhase.IDLE
            vDist > leaveAcv -> RingPhase.HOVER
            planarDist < config.minRadiusForAngle -> RingPhase.HOVER
            else -> RingPhase.ACTIVE
        }

        fun out(
            v: Float,
            changed: Boolean = false,
            delta: Float = 0f,
            cross: Float = 0f,
            base: Float = 0f,
            accumValue: Float = 0f,
            step: Float = 0f
        ) = RingOutput(
            phase, v, changed, angle, thumb, geom, norm(v, minValue, maxValue),
            debugDelta = delta, debugCross = cross, debugBase = base, debugAccum = accumValue,
            debugSignedDist = signedDist, debugPlanarDist = planarDist,
            debugNormalSign = flipSign, valueStep = step
        )

        if (phase != RingPhase.ACTIVE) {
            if (phase == RingPhase.HOVER) {
                // 悬停时记录拇指位置，接触瞬间不会因为历史位置产生跳变
                prevThumbTip = thumb
                hasPrev = true
            } else {
                hasPrev = false
                prevThumbTip = null
            }
            prevPhase = phase
            return out(currentValue)
        }

        if (!hasPrev || prevPhase != RingPhase.ACTIVE || prevThumbTip == null) {
            // 刚进入 ACTIVE：记录进入时间，以当前属性值为基准
            activeStartTimeNanos = now
            baseValue = currentValue
            accum = 0f
            prevThumbTip = thumb
            hasPrev = true
            prevPhase = phase
            return out(currentValue)
        }

        // 准备期：进入 ACTIVE 后 0.5 秒内不改变属性值，只更新拇指位置基准
        if (now - activeStartTimeNanos < prepareDurationNanos) {
            prevThumbTip = thumb
            return out(currentValue)
        }

        // 3D 带符号角度增量：用拇指前后两帧的世界坐标，绕环法线方向的旋转角。
        // 正 = 逆时针（从法线正侧看），负 = 顺时针。
        // 相比 2D acos(dot)+cross，此法在基向量逐帧变化（手部轻微旋转）时方向仍正确。
        val signedDelta = signedAngleAroundNormal(prevThumbTip!!, thumb, geom.center, geom.normal)
        val delta = abs(signedDelta)
        val cross = signedDelta // 保持 debugCross 语义：cross<0 顺时针、cross>0 逆时针

        // 突变检测：单帧角度增量超过阈值，判定为骨骼点跳变
        // → 不改变值和累积量，但更新 prevThumbTip 跟随实际指尖位置，避免后续卡死
        if (delta > config.maxDeltaPerFrameRad) {
            prevThumbTip = thumb
            prevPhase = phase
            return out(currentValue, delta = delta, cross = cross, base = baseValue, accumValue = accum)
        }

        // signedDelta > 0（逆时针）→ 减小；signedDelta < 0（顺时针）→ 增大
        val span = maxValue - minValue
        val step = if (delta < 0.005f) 0f else (-signedDelta) / config.arcWholeSd * span

        // 关键：累积量也钳制，到界即停、反向立即生效
        accum = (accum + step).coerceIn(minValue - baseValue, maxValue - baseValue)
        val value = (baseValue + accum).coerceIn(minValue, maxValue)

        prevThumbTip = thumb
        prevPhase = phase

        return out(
            value,
            changed = value != currentValue,
            delta = delta, cross = cross, base = baseValue, accumValue = accum,
            step = step
        )
    }

    private fun norm(v: Float, minValue: Float, maxValue: Float): Float =
        if (maxValue - minValue < 1e-6f) 0f else ((v - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)

    /**
     * 计算拇指绕环法线的带符号角度增量（弧度）。
     *
     * 用拇指前后两帧的**世界坐标**，分别投影到当前环平面，再用 3D 叉乘点乘法线得到
     * sin 分量、点乘得到 cos 分量，最后 atan2(sin, cos) 给出带符号角度。
     *
     * - 正 = 逆时针（从法线正侧看过去）
     * - 负 = 顺时针
     *
     * 相比逐帧在局部基下算 2D cross，此法不依赖基向量逐帧不变，手部轻微旋转时方向仍正确。
     * atan2 天然处理所有象限，不会出现 acos 只能给 [0,π] 再靠 cross 判号时的边界抖动。
     */
    private fun signedAngleAroundNormal(
        prevTip: Vec3,
        curTip: Vec3,
        center: Vec3,
        normal: Vec3
    ): Float {
        val prevD = prevTip - center
        val prevInPlane = prevD - normal * prevD.dot(normal)
        val curD = curTip - center
        val curInPlane = curD - normal * curD.dot(normal)
        if (prevInPlane.isNearZero() || curInPlane.isNearZero()) return 0f
        val cross3D = prevInPlane.cross(curInPlane)
        val sinAng = cross3D.dot(normal)
        val cosAng = prevInPlane.dot(curInPlane)
        return kotlin.math.atan2(sinAng, cosAng)
    }

    /**
     * 主菜单模式：推进一帧，输出本帧滚动的项数。
     *
     * 方向约定（与用户确认）：
     * - 顺时针滑动（cross < 0）→ 上一项（steps 为正）
     * - 逆时针滑动（cross > 0）→ 下一项（steps 为负）
     * - 循环：到第一项再往前是最后一项，到最后一项再往后是第一项（由调用方处理取模）
     *
     * 每滑动 45 度切换一项。拇指离开环面（phase != ACTIVE）时 steps=0，
     * 调用方应在 phase 从 ACTIVE 退出时确认选择。
     */
    fun updateForMenu(hand: TrackedHand?): MenuUpdateResult {
        val geom = hand?.let { geometry(it) }
        val thumb = hand?.joint(HandJointId.THUMB_TIP)
        if (geom == null || thumb == null) {
            resetMenu()
            return MenuUpdateResult(RingPhase.IDLE, 0, null, null, null)
        }

        val d = thumb - geom.center
        val signedDist = d.dot(geom.normal)
        val vDist = abs(signedDist)
        val inPlane = d - geom.normal * signedDist
        val planarDist = inPlane.length()
        val angle = kotlin.math.atan2(inPlane.dot(geom.up), inPlane.dot(geom.right))
        val now = System.nanoTime()

        // 滞回：与 update 一致，进入 ACTIVE 后所有离开阈值（含 disAcv）放大 1.5 倍
        val leaveVibe = if (prevPhase == RingPhase.ACTIVE) config.disVibe * leaveHysteresis else config.disVibe
        val leaveSense = if (prevPhase == RingPhase.ACTIVE) config.senseRadius * leaveHysteresis else config.senseRadius
        val leaveAcv = if (prevPhase == RingPhase.ACTIVE) config.disAcv * leaveHysteresis else config.disAcv
        val phase = when {
            vDist > leaveVibe || planarDist > leaveSense -> RingPhase.IDLE
            vDist > leaveAcv -> RingPhase.HOVER
            planarDist < config.minRadiusForAngle -> RingPhase.HOVER
            else -> RingPhase.ACTIVE
        }

        // ---- 离开防抖：只有「曾接触过滑条」后离开才计数，从未接触时不确认 ----
        if (phase != RingPhase.ACTIVE) {
            if (menuTouched) {
                menuLeaveFrames++
            }
            val confirmed = menuTouched && menuLeaveFrames >= menuLeaveDebounceFrames
            if (confirmed) {
                // 真正离开：重置累积角度，避免下次进入时残留
                menuAccumAngle = 0f
                hasPrev = false
                prevThumbTip = null
                menuTouched = false
                menuLeaveFrames = 0
            } else if (phase == RingPhase.HOVER && menuTouched) {
                // 短暂悬停：保留 menuAccumAngle，仅更新拇指基准，回来时可继续滑动
                prevThumbTip = thumb
                hasPrev = true
            } else {
                // IDLE：清除基准
                hasPrev = false
                prevThumbTip = null
            }
            prevPhase = phase
            if (confirmed) {
                android.util.Log.i("RingDebug", "MENU CONFIRMED after %d frames"
                    .format(menuLeaveDebounceFrames))
            }
            return MenuUpdateResult(phase, 0, angle, thumb, geom, signedDist, planarDist, confirmed = confirmed)
        }

        // 回到 ACTIVE：标记已接触、清零离开计数
        menuTouched = true
        menuLeaveFrames = 0

        // 刚从 IDLE 进入 ACTIVE（非 HOVER 短暂掉帧回来）才重置累积角度
        val fromIdle = prevPhase != RingPhase.ACTIVE
        if (!hasPrev || fromIdle || prevThumbTip == null) {
            activeStartTimeNanos = now
            if (fromIdle) menuAccumAngle = 0f // 从 IDLE 进来才清零；从 HOVER 回来保留进度
            prevThumbTip = thumb
            hasPrev = true
            prevPhase = phase
            return MenuUpdateResult(phase, 0, angle, thumb, geom, signedDist, planarDist)
        }

        // 准备期：进入 ACTIVE 后 0.5 秒内不滚动选项，只更新拇指基准
        if (now - activeStartTimeNanos < prepareDurationNanos) {
            prevThumbTip = thumb
            return MenuUpdateResult(phase, 0, angle, thumb, geom, signedDist, planarDist)
        }

        // 3D 带符号角度增量（正=逆时针，负=顺时针）
        val signedDelta = signedAngleAroundNormal(prevThumbTip!!, thumb, geom.center, geom.normal)
        val delta = abs(signedDelta)

        // DEBUG：输出角度增量和方向
        android.util.Log.i("RingDebug", "MENU signedDelta=%.4f rad(%.1f°) vDist=%.4f planar=%.4f accum=%.2f°"
            .format(signedDelta, Math.toDegrees(signedDelta.toDouble()).toFloat(), vDist, planarDist,
                Math.toDegrees(menuAccumAngle.toDouble()).toFloat()))

        // 突变检测：单帧角度增量超过阈值，判定为骨骼点跳变
        if (delta > config.maxDeltaPerFrameRad) {
            android.util.Log.i("RingDebug", "MENU JUMP skip delta=%.1f°"
                .format(Math.toDegrees(delta.toDouble()).toFloat()))
            prevThumbTip = thumb
            prevPhase = phase
            return MenuUpdateResult(phase, 0, angle, thumb, geom, signedDist, planarDist, signedDelta)
        }

        // signedDelta < 0（顺时针）→ 上一项（steps 正）
        // signedDelta > 0（逆时针）→ 下一项（steps 负）
        var steps = 0
        if (delta > 0.005f) {
            menuAccumAngle += signedDelta
            // 每累积超过 45 度，切换一项（支持一帧跨多项）
            while (menuAccumAngle >= menuStepAngle) {
                menuAccumAngle -= menuStepAngle
                steps-- // 逆时针 → 下一项
            }
            while (menuAccumAngle <= -menuStepAngle) {
                menuAccumAngle += menuStepAngle
                steps++ // 顺时针 → 上一项
            }
        }

        prevThumbTip = thumb
        prevPhase = phase

        return MenuUpdateResult(
            phase, steps, angle, thumb, geom,
            signedDist, planarDist, signedDelta
        )
    }
}
