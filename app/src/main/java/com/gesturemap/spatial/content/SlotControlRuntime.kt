package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.HandJointId
import com.gesturemap.spatial.gesture.HandOpenCloseGesture
import com.gesturemap.spatial.gesture.OpenCloseConfig
import com.gesturemap.spatial.gesture.PalmRingSlider
import com.gesturemap.spatial.gesture.RingGeometry
import com.gesturemap.spatial.gesture.RingPhase
import com.gesturemap.spatial.gesture.TrackedHand
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.slot.BarGeometry
import com.gesturemap.spatial.gesture.slot.BindingKey
import com.gesturemap.spatial.gesture.slot.ControlBindings
import com.gesturemap.spatial.gesture.slot.ControlId
import com.gesturemap.spatial.gesture.slot.ControlKind
import com.gesturemap.spatial.gesture.slot.ControlSlotManager
import com.gesturemap.spatial.gesture.slot.DoubleOpenClose
import com.gesturemap.spatial.gesture.slot.FistGate
import com.gesturemap.spatial.gesture.slot.HandSide
import com.gesturemap.spatial.gesture.slot.Operator
import com.gesturemap.spatial.gesture.slot.SLOT_RING4_CONFIG
import com.gesturemap.spatial.gesture.slot.SLOT_RING4_CONFIG_R
import com.gesturemap.spatial.gesture.slot.SLOT_PALM_ANCHOR
import com.gesturemap.spatial.gesture.slot.SLOT_PALM_CONFIG
import com.gesturemap.spatial.gesture.slot.SLOT_PALM_CONFIG_R
import com.gesturemap.spatial.gesture.slot.SlotCandidate
import com.gesturemap.spatial.gesture.slot.SlotProperty
import com.gesturemap.spatial.gesture.slot.TapAction
import com.gesturemap.spatial.gesture.slot.TapDetector
import com.gesturemap.spatial.gesture.slot.TapFrame
import com.gesturemap.spatial.gesture.slot.barDisplayLift
import com.gesturemap.spatial.gesture.slot.probe
import com.gesturemap.spatial.gesture.slot.slotBarGeometry
import kotlin.math.abs
import kotlin.math.sqrt

/** 值域（不直接复用 Compose 的 Range，保持 runtime 可在 JVM 单测里跑）。 */
data class SlotRange(val min: Float, val max: Float) {
    val span: Float get() = (max - min).coerceAtLeast(1e-4f)
}

/** 业务侧回调：runtime 只负责判定与增量，具体写哪个状态由页面提供。 */
class SlotActions(
    /** 读取属性当前实时值（进度=毫秒，位置=米，旋转=度，遮蔽/音量=0..1）。 */
    val value: (SlotProperty) -> Float,
    /** 读取属性值域。 */
    val range: (SlotProperty) -> SlotRange,
    /** 回写属性（传入已夹紧的绝对值）。 */
    val apply: (SlotProperty, Float) -> Unit,
    /** 双击动作。 */
    val tap: (TapAction) -> Unit,
    /** 左手两次开合：重置位姿（不重置跟随/投影/播放/音量/进度/静音）。 */
    val leftReset: () -> Unit,
    /** 右手两次开合：跟随相机开/关。 */
    val toggleFollow: () -> Unit
)

/** 单个控件的渲染状态（每个控件每帧一份）。 */
data class ControlVisual(
    val control: ControlId,
    val ring: RingGeometry? = null,
    val bar: BarGeometry? = null,
    val phase: RingPhase = RingPhase.IDLE,
    /** 环：触点角度（弧度）。 */
    val contactAngleRad: Float? = null,
    /** 条：触点沿线位置（米，相对中心）。 */
    val alongM: Float = 0f,
    /** 条：归一化位置 0..1。 */
    val normalized: Float = 0f,
    /** 左手掌心摇杆：渲染为「底盘 + 盘内触点」，不画环带高光弧。 */
    val joystick: Boolean = false,
    /** 摇杆归一化推动向量（-1..1），触点偏移用。 */
    val joyX: Float = 0f,
    val joyY: Float = 0f
)

/** 标签朝向：x/y 是标签平面内轴，z 是法线（朝掌外）。 */
data class SlotBasis(val x: Vec3, val y: Vec3, val z: Vec3)

/**
 * 虚拟摇杆输出：
 * - x=掌心面 right 方向（-1..1），y=up 方向（-1..1），用于盘内触点可视化；
 * - vec = Stage/世界坐标下的实际推动向量（满量程倍数，长度≤1.2），用于「按世界方向平移内容」。
 * 无推动时全为 0。
 */
data class JoystickState(val x: Float, val y: Float, val vec: Vec3 = Vec3.ZERO)

/** 一帧的 HUD 数据 + 渲染数据。 */
data class SlotFrameResult(
    val visuals: List<ControlVisual>,
    val owner: BindingKey?,
    val property: SlotProperty?,
    val value: Float,
    val valueLabel: String,
    /** 共享浮动标签应该摆放的位置（Stage 坐标）；null=park。 */
    val labelAnchor: Vec3?,
    /** 共享浮动标签的朝向；null=park。 */
    val labelBasis: SlotBasis?,
    /** 本帧应提示“控制位被占用”的属性名（已做 800ms 节流）。 */
    val blockedLabel: String?,
    val tapped: TapAction?,
    val resetTriggered: Boolean,
    val followToggled: Boolean,
    /** 本帧虚拟摇杆输出；仅当 owner 是左手掌心 + 右手食指且 ACTIVE 时非 null。 */
    val joystick: JoystickState? = null
)

/**
 * 槽位控制每帧编排（纯 Kotlin）。
 *
 * 数据流：
 * ```
 * 左手 5 控件 + 每个绑定的操作点 → 纯探针（不写状态）
 *   → ControlSlotManager 全局仲裁（唯一 owner）
 *   → 只有 owner 推进增量（环=valueStep，条=Δalong，进度=当前值+step）
 *   → TapDetector 双击（不占控制位）
 *   → 左/右两次开合（左重置、右跟随）
 * ```
 *
 * 阶段 2 只启用左手 5 控件；[ENABLED_CONTROLS] 在阶段 3 扩到双手。
 */
class SlotControlRuntime(
    /**
     * true  = 测试期 10 个控件常显（真机 A/B 用，便于核对布局）。
     * false = 只渲染当前 owner 控件；无 owner 时全部 park（稳定后的收敛形态）。
     */
    private val showAllControls: Boolean = true,
    private val log: (String) -> Unit = {}
) {
    private val ring4Slider = PalmRingSlider(SLOT_RING4_CONFIG)
    private val palmSlider = PalmRingSlider(SLOT_PALM_CONFIG, SLOT_PALM_ANCHOR)
    private val ring4Right = PalmRingSlider(SLOT_RING4_CONFIG_R)
    private val palmRight = PalmRingSlider(SLOT_PALM_CONFIG_R, SLOT_PALM_ANCHOR, outwardSign = -1f)

    private val slot = ControlSlotManager()
    /** 单击即触发（方形/圆形切换用点击，不需要双击）。 */
    private val tapDetector = TapDetector(singleTap = true)
    private val leftOpen = HandOpenCloseGesture(SLOT_OPEN_CLOSE_CONFIG)
    private val rightOpen = HandOpenCloseGesture(SLOT_OPEN_CLOSE_CONFIG_R)
    private val leftDouble = DoubleOpenClose(DOUBLE_OPEN_CLOSE_WINDOW_NS)
    private val rightDouble = DoubleOpenClose(DOUBLE_OPEN_CLOSE_WINDOW_NS)
    /** 握拳门：该手四指明显弯曲时停用该手四指环（2026-12-07 用户裁决）。 */
    private val leftFist = FistGate()
    private val rightFist = FistGate()

    /** 条的上一帧沿线位置：逐帧增量，避免“进入位置+当前位置”随整手移动漂移。 */
    private val prevAlong = HashMap<BindingKey, Float>()

    private var prevOwner: BindingKey? = null
    private var lastOwnerTickNs = 0L
    private var lastBlockedMs = 0L
    private var lastLogMs = 0L

    fun reset() {
        slot.reset()
        tapDetector.resetAll()
        leftOpen.reset()
        rightOpen.reset()
        leftDouble.reset()
        rightDouble.reset()
        leftFist.reset()
        rightFist.reset()
        prevAlong.clear()
        ring4Slider.reset()
        palmSlider.reset()
        ring4Right.reset()
        palmRight.reset()
        prevOwner = null
    }

    fun tick(
        left: TrackedHand?,
        right: TrackedHand?,
        nowNs: Long,
        nowMs: Long,
        actions: SlotActions
    ): SlotFrameResult {
        val probes = LinkedHashMap<BindingKey, SlotProbe>()
        val ringGeom = HashMap<ControlId, RingGeometry>()
        val barGeom = HashMap<ControlId, BarGeometry>()

        // ---- 0. 握拳门：该手四指明显弯曲（DIP+PIP > 80° 的指头 ≥2）时停用该手四指环 ----
        // 用户 2026-12-07 裁决：避免「右食指滑左手 UI 时右手其余手指自然弯曲」误触右手四指环；
        // 同时也让「握拳收指」不再把左手开合压死（拇指经过环面不再算作操作）。
        val leftIsFist = leftFist.update(left)
        val rightIsFist = rightFist.update(right)

        // ---- 1. 纯探针：每个控件只算一次几何，每个操作者点各判一次 ----
        for (control in ENABLED_CONTROLS) {
            if (ringDisabledByFist(control, leftIsFist, rightIsFist)) continue
            val uiHand = handFor(control.side, left, right)
            val oppHand = handFor(control.side.opposite(), left, right)
            if (uiHand == null) continue
            // 左手掌心：虚拟摇杆（参考 JumpNeverEnd 左手掌摇杆）——不是环带滑动，
            // 而是右手食指在掌心圆盘内任意位置按压/推动；这里单独用摇杆探针，不走环相位。
            if (control == ControlId.L_PALM) {
                val geom = palmSlider.geometry(uiHand)
                if (geom != null) ringGeom[control] = geom
                val op = Operator.INDEX
                if (geom != null && hasBinding(control, op)) {
                    val point = operatorPoint(uiHand, oppHand, op) ?: continue
                    val p = joystickProbe(geom, point)
                    if (p.phase != RingPhase.IDLE) probes[BindingKey(control, op)] = p
                }
                continue
            }
            when (control.kind) {
                ControlKind.FOUR_FINGER_RING, ControlKind.PALM_RING -> {
                    val slider = sliderFor(control)
                    val geom = slider.probe(uiHand, null).geometry
                    if (geom != null) ringGeom[control] = geom
                    for (op in Operator.values()) {
                        if (!hasBinding(control, op)) continue
                        val point = operatorPoint(uiHand, oppHand, op) ?: continue
                        val p = slider.probe(uiHand, point)
                        if (p.geometry == null) continue
                        probes[BindingKey(control, op)] = SlotProbe(
                            key = BindingKey(control, op),
                            ring = p.geometry,
                            bar = null,
                            phase = p.phase,
                            planarM = p.planarM,
                            normalM = p.normalM,
                            lateralM = 0f,
                            angleRad = p.angleRad,
                            alongM = 0f,
                            point = point,
                            uiHand = uiHand
                        )
                    }
                }
                ControlKind.THENAR_BAR, ControlKind.HYPOTHENAR_BAR, ControlKind.WEB_BAR -> {
                    val geom = slotBarGeometry(uiHand, control)
                    if (geom != null) barGeom[control] = geom
                    for (op in Operator.values()) {
                        if (!hasBinding(control, op)) continue
                        val point = operatorPoint(uiHand, oppHand, op) ?: continue
                        val p = geom?.probe(point) ?: continue
                        probes[BindingKey(control, op)] = SlotProbe(
                            key = BindingKey(control, op),
                            ring = null,
                            bar = geom,
                            phase = p.phase,
                            planarM = Float.POSITIVE_INFINITY,
                            normalM = p.normalM,
                            lateralM = p.lateralM,
                            angleRad = null,
                            alongM = p.alongM,
                            point = point,
                            uiHand = uiHand
                        )
                    }
                }
            }
        }

        // ---- 2. 全局控制位仲裁 ----
        val candidates = probes.values
            .filter { ControlBindings.hasContinuous(it.key) && it.phase == RingPhase.ACTIVE }
            .map { SlotCandidate(it.key, it.touchDistance()) }
        // 操作手/控件手任一缺失都延长释放窗口：THUMB 用控件手，INDEX 用对侧手。
        val lostOperators = buildSet {
            val watched = slot.owner ?: return@buildSet
            val uiHand = handFor(watched.control.side, left, right)
            val opHand = if (watched.operator == Operator.THUMB) {
                uiHand
            } else {
                handFor(watched.control.side.opposite(), left, right)
            }
            if (uiHand == null || opHand == null) add(watched.operator)
        }
        val decision = slot.update(candidates, nowNs, lostOperators)
        val owner = decision.owner

        if (decision.owner != prevOwner) {
            // 换主时清掉旧主人的滑条基准与条位置，避免用旧基准算第一步而跳值。
            decision.owner?.let { resetControlState(it.control) }
            prevOwner = decision.owner
        }
        // 手部数据短暂断流后 owner 仍被粘住：重新建立增量基准，避免恢复瞬间跳值。
        if (owner != null) {
            if (lastOwnerTickNs != 0L && nowNs - lastOwnerTickNs > OWNER_REBASE_GAP_NS) {
                resetControlState(owner.control)
            }
            lastOwnerTickNs = nowNs
        } else {
            lastOwnerTickNs = 0L
        }

        // ---- 3. 只有 owner 写值 ----
        var wroteKey: BindingKey? = null
        if (owner != null) {
            val prop = ControlBindings.continuousOf(owner.control, owner.operator)
            val probe = probes[owner]
            // 手指短暂离开激活带（但未到释放时间）：同步条的上一帧位置，回来时不按旧位置补跳。
            if (probe != null && probe.phase != RingPhase.ACTIVE && probe.bar != null) {
                prevAlong[owner] = probe.alongM
            }
            if (prop != null && prop != SlotProperty.MAP_JOYSTICK &&
                probe != null && probe.phase == RingPhase.ACTIVE
            ) {
                val range = actions.range(prop)
                val live = actions.value(prop)
                val step = ownerStep(owner, probe, live, range)
                if (step != 0f) {
                    val target = (live + step).coerceIn(range.min, range.max)
                    if (abs(target - live) > maxOf(range.span * 1e-5f, 1e-5f)) {
                        actions.apply(prop, target)
                        wroteKey = owner
                    }
                }
            }
        }

        // ---- 4. 双击（不占控制位）----
        var tapped: TapAction? = null
        for ((key, probe) in probes) {
            val action = ControlBindings.tapOf(key.control, key.operator) ?: continue
            if (decision.owner != null && decision.owner != key) {
                // 别的控件正在被拖：不累计点击，避免“滑完顺手点一下”串成双击
                tapDetector.reset(key)
                continue
            }
            val geom = probe.ring ?: continue
            val point = probe.point ?: continue
            val frame = TapFrame(
                planarM = probe.planarM,
                normalM = probe.normalM,
                pos = point,
                valueChanged = wroteKey == key
            )
            if (tapDetector.update(key, frame, nowNs)) {
                tapped = action
                actions.tap(action)
            }
        }

        // ---- 5. 两次开合：左重置、右跟随 ----
        // 被握拳门停用的四指环已经不可操作，不能再反过来压制该手的开合（否则握拳收指时
        // 拇指自然经过环面 → 开合状态机每帧被 reset → 永远攒不满 3 帧，2026-12-07 真机问题 4）。
        val ownerControl = owner?.control
        val ownerDisabled = ownerControl != null &&
            ringDisabledByFist(ownerControl, leftIsFist, rightIsFist)
        // 只有「对侧手食指」操作本手 UI 才算忙碌；本手拇指在自己四指环上的自我操作
        // 不算（否则右手拇指一靠近右环就永远压制右手开合，2026-12-07 真机问题 2）。
        val ownerIsOppositeIndex = !ownerDisabled && owner?.operator == Operator.INDEX
        val ownerBusyLeft = ownerIsOppositeIndex && ownerControl?.side == HandSide.LEFT
        val ownerBusyRight = ownerIsOppositeIndex && ownerControl?.side == HandSide.RIGHT
        // 只统计「对侧手食指」正在操作的控件：本手拇指在自己四指环上的自我操作不算，
        // 它正是握拳收指时的自然轨迹；对侧食指按在条/环上才是真的在操作这手 UI。
        val leftZoneTouched = probes.values.any {
            it.key.control.side == HandSide.LEFT &&
                it.key.operator == Operator.INDEX &&
                it.phase != RingPhase.IDLE
        }
        val rightZoneTouched = probes.values.any {
            it.key.control.side == HandSide.RIGHT &&
                it.key.operator == Operator.INDEX &&
                it.phase != RingPhase.IDLE
        }
        val suppressLeft = ownerBusyLeft || leftZoneTouched
        val suppressRight = ownerBusyRight || rightZoneTouched

        var resetTriggered = false
        var followToggled = false
        if (left == null || !left.hasOpenCloseJoints()) {
            leftOpen.reset()
        } else if (!suppressLeft) {
            val triggered = leftOpen.update(left)
            if (triggered) {
                log("L open-close fired openness=%.3f swing=%.3f".format(
                    leftOpen.lastOpenness, leftOpen.lastSwing
                ))
            }
            if (leftDouble.update(triggered, left.tsNs)) {
                actions.leftReset()
                resetTriggered = true
                leftDouble.reset()
            }
        }
        // 被压制时不推进也不重置：保留“已张开”的状态，等抑制解除后继续判定握拳。
        if (right == null || !right.hasOpenCloseJoints()) {
            rightOpen.reset()
        } else if (!suppressRight) {
            val triggered = rightOpen.update(right)
            if (triggered) {
                log("R open-close fired openness=%.3f swing=%.3f".format(
                    rightOpen.lastOpenness, rightOpen.lastSwing
                ))
            }
            if (rightDouble.update(triggered, right.tsNs)) {
                actions.toggleFollow()
                followToggled = true
                rightDouble.reset()
            }
        }

        // ---- 6. HUD / 标签 / 渲染状态 ----
        val prop = owner?.let { ControlBindings.continuousOf(it.control, it.operator) }
        var ownerValue = 0f
        var valueLabel = ""
        if (prop != null) {
            ownerValue = actions.value(prop)
            valueLabel = SlotPropertyUi.format(prop, ownerValue, actions.range(prop))
        }
        val label = owner?.let { anchorAndBasis(it, probes[it]) }

        var blockedLabel: String? = null
        val blocked = decision.blocked.firstOrNull()
        if (blocked != null && nowMs - lastBlockedMs >= 800L) {
            lastBlockedMs = nowMs
            blockedLabel = ControlBindings.continuousOf(blocked.control, blocked.operator)
                ?.let { SlotPropertyUi.name(it) }
        }

        val visibleControls = if (showAllControls) {
            ENABLED_CONTROLS
        } else {
            listOfNotNull(owner?.control)
        }
        val visuals = visibleControls.mapNotNull { control ->
            val g = ringGeom[control] ?: barGeom[control]
            if (g == null) return@mapNotNull null
            val probesOfControl = probes.values.filter { it.key.control == control }
            val display = when {
                owner != null && owner.control == control -> probes[owner]
                else -> probesOfControl.maxByOrNull { phaseRank(it.phase) }
            }
            val isOwnerControl = owner != null && owner.control == control
            // 非 owner 的控件即使被碰到也只显示 HOVER，高光弧/亮块只给真正写值的控件。
            val visualPhase = when {
                isOwnerControl -> display?.phase ?: RingPhase.IDLE
                display?.phase == RingPhase.ACTIVE -> RingPhase.HOVER
                else -> display?.phase ?: RingPhase.IDLE
            }
            // 左手掌心摇杆：触点偏移向量（盘内方向 × 推程，-1..1）
            val joyVec = if (control == ControlId.L_PALM && isOwnerControl &&
                display?.phase == RingPhase.ACTIVE
            ) {
                val gg = display.ring
                val pt = display.point
                if (gg != null && pt != null) {
                    val d = pt - gg.center
                    val ip = d - gg.normal * d.dot(gg.normal)
                    (ip.dot(gg.right) / JOY_MAX_TRAVEL_M).coerceIn(-1f, 1f) to
                        (ip.dot(gg.up) / JOY_MAX_TRAVEL_M).coerceIn(-1f, 1f)
                } else {
                    null
                }
            } else {
                null
            }
            ControlVisual(
                control = control,
                ring = ringGeom[control],
                bar = barGeom[control],
                phase = visualPhase,
                contactAngleRad = if (isOwnerControl && display != null &&
                    display.phase == RingPhase.ACTIVE
                ) {
                    display.angleRad
                } else {
                    null
                },
                alongM = display?.alongM ?: 0f,
                normalized = barGeom[control]?.normalized(display?.alongM ?: 0f) ?: 0f,
                joystick = control == ControlId.L_PALM,
                joyX = joyVec?.first ?: 0f,
                joyY = joyVec?.second ?: 0f
            )
        }

        // 1 行/秒：控制位、各绑定相位与值变化证据（真机 A/B 用来定位“手势被谁压制”）
        if (nowMs - lastLogMs >= 1000L) {
            lastLogMs = nowMs
            val phases = probes.values.joinToString(",") {
                "${it.key.control}/${it.key.operator}=${it.phase}"
            }
            log(
                "owner=${owner?.let { "${it.control}/${it.operator}" } ?: "none"} " +
                    "prop=${prop ?: "-"} value=$valueLabel " +
                    "visuals=${visuals.size} showAll=$showAllControls " +
                    "fist=L${leftFist.lastCurledFingers}/R${rightFist.lastCurledFingers} " +
                    "open=%.3f/%.3f ".format(leftOpen.lastOpenness, rightOpen.lastOpenness) +
                    "blocked=${decision.blocked.size} phases=$phases"
            )
        }

        val joystick = if (owner == BindingKey(ControlId.L_PALM, Operator.INDEX)) {
            probes[owner]?.let { p ->
                val g = p.ring
                val pt = p.point
                if (g != null && pt != null && p.phase == RingPhase.ACTIVE) {
                    val d = pt - g.center
                    val inPlane = d - g.normal * d.dot(g.normal)
                    // 世界推动向量：inPlane 已是 Stage 全局坐标方向，按满量程换算后限制长度≤1.2
                    val scaled = inPlane * (1f / JOY_MAX_TRAVEL_M)
                    val mag = scaled.length()
                    val pushVec = if (mag > 1.2f) scaled * (1.2f / mag) else scaled
                    JoystickState(
                        (inPlane.dot(g.right) / JOY_MAX_TRAVEL_M).coerceIn(-1.2f, 1.2f),
                        (inPlane.dot(g.up) / JOY_MAX_TRAVEL_M).coerceIn(-1.2f, 1.2f),
                        pushVec
                    )
                } else {
                    JoystickState(0f, 0f)
                }
            }
        } else {
            null
        }

        return SlotFrameResult(
            visuals = visuals,
            owner = owner,
            property = prop,
            value = ownerValue,
            valueLabel = valueLabel,
            labelAnchor = label?.first,
            labelBasis = label?.second,
            blockedLabel = blockedLabel,
            tapped = tapped,
            resetTriggered = resetTriggered,
            followToggled = followToggled,
            joystick = joystick
        )
    }

    // ================= 增量 =================

    /** 左手掌心摇杆探针：整个掌心圆盘内按压即 ACTIVE（与环带滑动的相位语义不同）。 */
    private fun joystickProbe(geom: RingGeometry, point: Vec3): SlotProbe {
        val d = point - geom.center
        val signed = d.dot(geom.normal)
        val normalM = abs(signed)
        val inPlane = d - geom.normal * signed
        val planarM = inPlane.length()
        val phase = when {
            normalM > JOY_SENSE_NORMAL_M || planarM > JOY_SENSE_RADIUS_M -> RingPhase.IDLE
            normalM > JOY_TRIGGER_NORMAL_M -> RingPhase.HOVER
            else -> RingPhase.ACTIVE
        }
        val angle = kotlin.math.atan2(inPlane.dot(geom.up), inPlane.dot(geom.right))
        return SlotProbe(
            key = BindingKey(ControlId.L_PALM, Operator.INDEX),
            ring = geom,
            bar = null,
            phase = phase,
            planarM = planarM,
            normalM = normalM,
            lateralM = 0f,
            angleRad = angle,
            alongM = 0f,
            point = point,
            uiHand = null
        )
    }

    /** 计算 owner 的本帧值增量（与属性同量纲）。 */
    private fun ownerStep(
        owner: BindingKey,
        probe: SlotProbe,
        liveValue: Float,
        range: SlotRange
    ): Float {
        if (owner.control == ControlId.L_PALM) return 0f
        val ring = probe.ring
        if (ring != null) {
            val slider = sliderFor(owner.control)
            val hand = probe.uiHand ?: return 0f
            val out = slider.update(
                hand = hand,
                currentValue = liveValue,
                minValue = range.min,
                maxValue = range.max,
                activePoint = probe.point,
                useThumb = owner.operator == Operator.THUMB
            )
            return applyInvert(owner, out.valueStep)
        }
        val bar = probe.bar ?: return 0f
        val along = probe.alongM
        val prev = prevAlong.put(owner, along)
        if (prev == null) return 0f
        val delta = along - prev
        // 0.3mm 死带：手整体轻微移动不该持续改值
        if (abs(delta) < 0.0003f) return 0f
        // 2026-12-06 第二轮真机反馈：直线条的灵敏度再降到上一版的 1/3，
        // 满量程行程 6×halfLen → 18×halfLen（一次划过只能覆盖约 1/3 量程，需抬手续划）。
        return applyInvert(owner, delta / (18f * bar.halfLen) * range.span)
    }

    /** 右手环4 因 flipNormal 导致角度方向与左手相反：用绑定级 invert 补偿。 */
    private fun applyInvert(key: BindingKey, step: Float): Float =
        if (INVERTED_BINDINGS.contains(key)) -step else step

    private fun handFor(side: HandSide, left: TrackedHand?, right: TrackedHand?): TrackedHand? =
        if (side == HandSide.LEFT) left else right

    private fun HandSide.opposite(): HandSide =
        if (this == HandSide.LEFT) HandSide.RIGHT else HandSide.LEFT

    private fun resetControlState(control: ControlId) {
        if (control.isRing) sliderFor(control).reset()
        prevAlong.remove(BindingKey(control, Operator.THUMB))
        prevAlong.remove(BindingKey(control, Operator.INDEX))
    }

    private fun sliderFor(control: ControlId): PalmRingSlider = when (control) {
        ControlId.L_RING4 -> ring4Slider
        ControlId.L_PALM -> palmSlider
        ControlId.R_RING4 -> ring4Right
        ControlId.R_PALM -> palmRight
        else -> error("条控件没有环形滑条: $control")
    }

    private fun anchorAndBasis(owner: BindingKey, probe: SlotProbe?): Pair<Vec3, SlotBasis>? {
        probe ?: return null
        probe.ring?.let { g ->
            return (g.center + g.normal * 0.009f) to
                labelBasis(owner.control, g.right, g.up, g.normal)
        }
        probe.bar?.let { b ->
            // 虎口条的视觉整体外抬 5mm（见 barDisplayLift），标签跟着一起走，
            // 但 alongM 与 b.center 仍是触发基准，判定位置不变。
            val anchor = b.center + b.longAxis * probe.alongM +
                b.normal * (0.010f + barDisplayLift(owner.control))
            val basis = labelBasis(
                owner.control,
                b.lateralAxis,
                b.normal.cross(b.lateralAxis),
                b.normal
            )
            return anchor to basis
        }
        return null
    }

    /**
     * 共享浮动标签的朝向。
     *
     * 2026-12-07 用户要求：大鱼际、小鱼际、掌心三处滑条上的文字以所在平面旋转 180°。
     * 绕法线 z 转 180° 等价于 `x→−x、y→−y、z 不变`（保持右手系）。
     * 四指环与虎口条保持原朝向。
     */
    private fun labelBasis(control: ControlId, x: Vec3, y: Vec3, z: Vec3): SlotBasis =
        if (control.kind in LABEL_FLIP_180_KINDS) {
            SlotBasis(-x, -y, z)
        } else {
            SlotBasis(x, y, z)
        }

    private fun operatorPoint(uiHand: TrackedHand?, oppHand: TrackedHand?, op: Operator): Vec3? =
        when (op) {
            Operator.THUMB -> uiHand?.joint(HandJointId.THUMB_TIP)
            Operator.INDEX -> indexPoint(oppHand)
        }

    /** 对侧食指点：Unity `ratiotAcvPointOffset=0.5`（IndexTip/IndexDistal 中点）。 */
    private fun indexPoint(hand: TrackedHand?): Vec3? {
        val tip = hand?.joint(HandJointId.INDEX_TIP) ?: return null
        val distal = hand?.joint(HandJointId.INDEX_DISTAL) ?: return tip
        return (tip + distal) * 0.5f
    }

    private fun hasBinding(control: ControlId, op: Operator): Boolean =
        ControlBindings.hasContinuous(BindingKey(control, op)) ||
            ControlBindings.tapOf(control, op) != null

    /** 该手四指明显弯曲（握拳）时，四指环整件停用；掌心环与三条直滑条不受影响。 */
    private fun ringDisabledByFist(
        control: ControlId,
        leftIsFist: Boolean,
        rightIsFist: Boolean
    ): Boolean = control.kind == ControlKind.FOUR_FINGER_RING &&
        ((control.side == HandSide.LEFT && leftIsFist) ||
            (control.side == HandSide.RIGHT && rightIsFist))

    private fun phaseRank(p: RingPhase): Int = when (p) {
        RingPhase.ACTIVE -> 2
        RingPhase.HOVER -> 1
        RingPhase.IDLE -> 0
    }

    /** 本帧一个“绑定 × 操作者”的探针快照。 */
    private class SlotProbe(
        val key: BindingKey,
        val ring: RingGeometry?,
        val bar: BarGeometry?,
        val phase: RingPhase,
        val planarM: Float,
        val normalM: Float,
        val lateralM: Float,
        val angleRad: Float?,
        val alongM: Float,
        val point: Vec3?,
        val uiHand: TrackedHand?
    ) {
        /** 到“可触线”的 3D 距离，仅用于同帧并发时比大小（越小越优先）。 */
        fun touchDistance(): Float {
            val ringGeom = ring
            if (ringGeom != null) {
                // 指尖到“环线”（半径 = 该环实际半径的圆）的距离：径向偏差 + 法向偏差
                val dr = abs(planarM - ringGeom.radius)
                return sqrt(dr * dr + normalM * normalM)
            }
            val barGeom = bar ?: return 0f
            val alongExcess = (abs(alongM) - barGeom.halfLen).coerceAtLeast(0f)
            return sqrt(
                alongExcess * alongExcess +
                    lateralM * lateralM +
                    normalM * normalM
            )
        }
    }

    companion object {
        /**
         * 阶段 2：左手 5 控件。阶段 3 把 R_* 加进来即可，其余编排无需改动。
         */
        private val ENABLED_CONTROLS = listOf(
            ControlId.L_RING4,
            ControlId.L_PALM,
            ControlId.L_THENAR,
            ControlId.L_HYPO,
            ControlId.L_WEB,
            ControlId.R_RING4,
            ControlId.R_PALM,
            ControlId.R_THENAR,
            ControlId.R_HYPO,
            ControlId.R_WEB
        )

        /**
         * 浮动文字需要以所在平面旋转 180° 的控件类型（2026-12-07 用户要求）：
         * 大鱼际、小鱼际、掌心。四指环与虎口条保持原朝向。
         */
        private val LABEL_FLIP_180_KINDS = setOf(
            ControlKind.THENAR_BAR,
            ControlKind.HYPOTHENAR_BAR,
            ControlKind.PALM_RING
        )

        /**
         * 两次开合的单次动作参数（2026-12-07 真机第五轮：左右手都很难触发，整体放宽）。
         *
         * 真机日志实测：张开度 0.066~0.085m，握拳最低 0.038~0.049m，
         * 而**放松**的手就在 0.054~0.067m——正好横跨旧的绝对阈值
         * （张开 6.0~6.5cm / 握拳 4.0~4.5cm），所以状态机在 IDLE⇄OPEN_HOLD 之间抖，
         * 只有握到极紧才触发，主观感受就是「很难触发」。
         *
         * 现改为**相对摆幅**判定（见 `HandOpenCloseGesture` 类注释）：
         * 张开下限 5.0cm（只滤掉一直握拳的手）+ 从峰值回落 1.2cm 即算握拳。
         * 这样左右手不必再各自调绝对阈值——摆幅是姿势无关量，两侧共用一套参数。
         * 时间窗同时放宽到 80ms ~ 1600ms，双击窗 2.5s。
         */
        private val SLOT_OPEN_CLOSE_CONFIG = OpenCloseConfig(
            openFloorM = 0.050f,
            swingM = 0.012f,
            stableFrames = 3,
            minGapMs = 80f,
            maxGapMs = 1600f,
            cooldownMs = 250L
        )

        /** 右手与左手共用同一套摆幅参数（绝对基线差异已由相对判定消除）。 */
        private val SLOT_OPEN_CLOSE_CONFIG_R = SLOT_OPEN_CLOSE_CONFIG

        /** 两次开合的间隔窗：1.5s → 2.5s（自然做两次开合约 1.5~2s）。 */
        private const val DOUBLE_OPEN_CLOSE_WINDOW_NS = 2_500_000_000L

        /** owner 数据断流超过这么久（ns）就重建增量基准；正常手部 30~60Hz 不会触发。 */
        private const val OWNER_REBASE_GAP_NS = 100_000_000L

        /** 摇杆：触发高度沿掌法线（米），参考 JumpNeverEnd `disAcv=0.02 / disVibe=0.035`。 */
        private const val JOY_TRIGGER_NORMAL_M = 0.020f
        private const val JOY_SENSE_NORMAL_M = 0.035f

        /** 摇杆感应半径（米）：JumpNeverEnd `ctrRadius=0.025 × maxRadiusRatio=1.5`。 */
        private const val JOY_SENSE_RADIUS_M = 0.0375f

        /** 摇杆推到底的行程（米）：推到这个距离输出为 1.0（约掌心环可视半径 0.028m）。 */
        private const val JOY_MAX_TRAVEL_M = 0.024f

        /**
         * 方向取反的绑定。
         *
         * 2026-12-07 真机第四轮：左手三条「位置」直滑条（POS_Y / POS_X / DEPTH）整体反了——
         * 条的长轴由骨骼局部 Z 决定，与用户「沿条滑动 = 画面同向移动」的直觉相反。
         * 这里只翻值增量、不动几何：亮块/触点仍跟随手指，滑条外观与感应区不变。
         * 真机若还发现别的绑定反向，继续往这里加即可（不改几何常量）。
         */
        private val INVERTED_BINDINGS: Set<BindingKey> = setOf(
            BindingKey(ControlId.L_THENAR, Operator.INDEX),
            BindingKey(ControlId.L_HYPO, Operator.INDEX),
            BindingKey(ControlId.L_WEB, Operator.INDEX),
            // 2026-12-17 真机反馈：内容旋转方向与转动手指的直觉相反，取反值增量（速度不变）。
            BindingKey(ControlId.L_RING4, Operator.INDEX)
        )

        private fun TrackedHand.hasOpenCloseJoints(): Boolean = listOf(
            HandJointId.INDEX_PROXIMAL, HandJointId.MIDDLE_PROXIMAL,
            HandJointId.RING_PROXIMAL, HandJointId.LITTLE_PROXIMAL,
            HandJointId.INDEX_TIP, HandJointId.MIDDLE_TIP,
            HandJointId.RING_TIP, HandJointId.LITTLE_TIP
        ).all { joints.containsKey(it) }
    }
}

/** 属性中文名与 HUD 值格式（地图语义）。 */
object SlotPropertyUi {
    fun name(p: SlotProperty): String = when (p) {
        SlotProperty.MAP_ZOOM -> "比例尺"
        SlotProperty.MAP_CONTENT_YAW -> "内容旋转"
        SlotProperty.MAP_JOYSTICK -> "内容平移"
        SlotProperty.MAP_POS_Y -> "地图垂直位置"
        SlotProperty.MAP_POS_X -> "地图水平位置"
        SlotProperty.MAP_POS_DEPTH -> "地图深度位置"
        SlotProperty.MAP_SCALE -> "整体大小"
        SlotProperty.MAP_RANGE -> "显示范围"
        SlotProperty.MAP_ROT_Y -> "Y 轴旋转"
        SlotProperty.MAP_ROT_X -> "X 轴旋转"
        SlotProperty.MAP_ROT_Z -> "Z 轴旋转"
    }

    fun format(p: SlotProperty, value: Float, range: SlotRange): String = when (p) {
        SlotProperty.MAP_ZOOM, SlotProperty.MAP_SCALE -> "%.2fx".format(value)
        SlotProperty.MAP_RANGE -> "%d%%".format(
            (((value - range.min) / range.span).coerceIn(0f, 1f) * 100f).toInt()
        )
        SlotProperty.MAP_POS_Y, SlotProperty.MAP_POS_X, SlotProperty.MAP_POS_DEPTH ->
            "%+.2fm".format(value)
        SlotProperty.MAP_ROT_Y, SlotProperty.MAP_ROT_X, SlotProperty.MAP_ROT_Z -> {
            if (abs(value) < 0.5f) "0°" else "%+.0f°".format(value)
        }
        SlotProperty.MAP_CONTENT_YAW -> {
            if (abs(value) < 0.5f) "0°" else "%+.0f°".format(value)
        }
        // 摇杆是增量控制（不走属性值），HUD 不显示无意义的 0°
        SlotProperty.MAP_JOYSTICK -> ""
    }
}
