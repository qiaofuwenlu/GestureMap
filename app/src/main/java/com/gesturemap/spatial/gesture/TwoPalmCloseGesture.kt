package com.gesturemap.spatial.gesture

import kotlin.math.acos

/**
 * 双手合十开关手势。
 *
 * 算法与参数移植自参考工程 `SkillLabPico_64_PSPU6` 的**场景手势 111**
 * （组件 `Mgr_HandPose_Two`，不是手势库里的 `TwoPalmClose.prefab`）：
 *
 * - 三组指尖距（拇指/食指/中指）：进入 ≤ 0.05 m，维持 ≤ 0.08 m（滞回）；
 * - MKT 角 = angle(根节−掌骨, 根节−指尖)：手指伸直时接近 180°；进入 ≥ 120°，维持 ≥ 100°；
 * - 姿态结束进入冷却 0.8 s 才允许再次触发；
 * - **只在进入姿态的瞬间发一次事件**（参考工程的 `EvGst`），保持不动不会重复触发。
 *
 * 2026-12-08 增加两道防误触门（真机反馈：捏标题栏时窗体被关掉）：
 * - **掌根接近门**：双手中指掌指关节（knuckle）距离必须 ≤ 0.18 m，维持 ≤ 0.24 m；
 * - **短保持**：进入姿态需连续保持 [minHoldNs]（应用层传 120 ms，单测默认 0 以保持原行为）。
 *
 * 纯几何、零引擎依赖，可直接在 JVM 单测里跑。
 */
class TwoPalmCloseGesture(
    private val enterTipDistanceM: Float = 0.05f,
    private val exitTipDistanceM: Float = 0.08f,
    private val enterPalmDistanceM: Float = 0.18f,
    private val exitPalmDistanceM: Float = 0.24f,
    private val enterAngleDeg: Float = 120f,
    private val exitAngleDeg: Float = 100f,
    private val minHoldNs: Long = 0L,
    private val cooldownNs: Long = 800_000_000L
) {
    enum class Phase { Idle, Arming, Armed, Cooldown }

    var phase: Phase = Phase.Idle
        private set

    /** 手势未空闲：期间手部控件应停止命中（闸门用）。 */
    val isBusy: Boolean get() = phase != Phase.Idle

    private var enterAtNs = 0L
    private var exitAtNs = 0L

    fun reset() {
        phase = Phase.Idle
        enterAtNs = 0L
    }

    /**
     * 每帧调用一次。
     * @return true 表示"刚刚摆出合十"，调用方执行一次开/关切换。
     */
    fun update(frame: HandFrame, nowNs: Long): Boolean {
        val left = frame.left
        val right = frame.right
        if (left == null || right == null) {
            // 参考工程：任一只手丢失即回到未激活，不发事件
            if (phase != Phase.Cooldown) phase = Phase.Idle
            return false
        }
        return when (phase) {
            Phase.Idle -> {
                if (!poseMet(left, right, enterTipDistanceM, enterPalmDistanceM, enterAngleDeg)) {
                    return false
                }
                if (minHoldNs <= 0L) {
                    phase = Phase.Armed
                    true
                } else {
                    enterAtNs = nowNs
                    phase = Phase.Arming
                    false
                }
            }
            Phase.Arming -> {
                if (!poseMet(left, right, enterTipDistanceM, enterPalmDistanceM, enterAngleDeg)) {
                    phase = Phase.Idle
                    false
                } else if (nowNs - enterAtNs >= minHoldNs) {
                    phase = Phase.Armed
                    true
                } else {
                    false
                }
            }
            Phase.Armed -> {
                if (!poseMet(left, right, exitTipDistanceM, exitPalmDistanceM, exitAngleDeg)) {
                    phase = Phase.Cooldown
                    exitAtNs = nowNs
                }
                false
            }
            Phase.Cooldown -> {
                if (nowNs - exitAtNs >= cooldownNs) phase = Phase.Idle
                false
            }
        }
    }

    private fun poseMet(
        left: TrackedHand,
        right: TrackedHand,
        tipDistanceM: Float,
        palmDistanceM: Float,
        minAngleDeg: Float
    ): Boolean {
        if (!palmsClose(left, right, palmDistanceM)) return false
        if (!tipsClose(left, right, HandJointId.THUMB_TIP, tipDistanceM)) return false
        if (!tipsClose(left, right, HandJointId.INDEX_TIP, tipDistanceM)) return false
        if (!tipsClose(left, right, HandJointId.MIDDLE_TIP, tipDistanceM)) return false
        return fingersStraight(left, minAngleDeg) && fingersStraight(right, minAngleDeg)
    }

    /**
     * 掌根接近门：用中指掌指关节代表掌根中心。
     *
     * 只靠指尖距会在"单手捏合 + 另一只手恰好靠近"时误判；要求两只手掌本身贴合，
     * 才能通过。关节缺失时直接判失败（不拿 0 坐标当有效手）。
     */
    private fun palmsClose(left: TrackedHand, right: TrackedHand, maxM: Float): Boolean {
        val l = left.joint(HandJointId.MIDDLE_KNUCKLE) ?: return false
        val r = right.joint(HandJointId.MIDDLE_KNUCKLE) ?: return false
        return (l - r).length() <= maxM
    }

    private fun tipsClose(
        left: TrackedHand,
        right: TrackedHand,
        tip: HandJointId,
        maxM: Float
    ): Boolean {
        val a = left.joint(tip) ?: return false
        val b = right.joint(tip) ?: return false
        return (a - b).length() <= maxM
    }

    private fun fingersStraight(hand: TrackedHand, minAngleDeg: Float): Boolean {
        val thumb = fingerAngleDeg(
            hand,
            metacarpal = hand.joint(HandJointId.THUMB_METACARPAL),
            proximal = HandJointId.THUMB_PROXIMAL,
            tip = HandJointId.THUMB_TIP
        ) ?: return false
        val index = fingerAngleDeg(
            hand,
            metacarpal = approximateIndexMetacarpal(hand),
            proximal = HandJointId.INDEX_PROXIMAL,
            tip = HandJointId.INDEX_TIP
        ) ?: return false
        val middle = fingerAngleDeg(
            hand,
            metacarpal = hand.joint(HandJointId.MIDDLE_METACARPAL),
            proximal = HandJointId.MIDDLE_KNUCKLE,
            tip = HandJointId.MIDDLE_TIP
        ) ?: return false
        return thumb >= minAngleDeg && index >= minAngleDeg && middle >= minAngleDeg
    }

    /**
     * MKT 角：`(根节 − 掌骨)` 与 `(根节 − 指尖)` 的夹角。
     * 与参考工程 `Mgr_HandPose_Two.fresh()` 的写法一致（两根向量都指向根节，伸直时约 180°）。
     */
    private fun fingerAngleDeg(
        hand: TrackedHand,
        metacarpal: Vec3?,
        proximal: HandJointId,
        tip: HandJointId
    ): Float? {
        val m = metacarpal ?: return null
        val p = hand.joint(proximal) ?: return null
        val t = hand.joint(tip) ?: return null
        val a = (p - m).normalized()
        val b = (p - t).normalized()
        if (a.isNearZero() || b.isNearZero()) return null
        val cosValue = a.dot(b).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(cosValue.toDouble())).toFloat()
    }

    /**
     * 食指掌骨的近似：`中指掌骨 + (食指根节 − 中指根节)`。
     *
     * `TrackedHand` 目前只映射了 11 个关节，没有食指掌骨；手掌骨骼横向间距近似固定，
     * 用这个偏移补出来。参考实现的判据只关心"掌骨→根节"的方向，近似误差在单测里锁定。
     */
    fun approximateIndexMetacarpal(hand: TrackedHand): Vec3? {
        val middleMeta = hand.joint(HandJointId.MIDDLE_METACARPAL) ?: return null
        val indexKnuckle = hand.joint(HandJointId.INDEX_PROXIMAL) ?: return null
        val middleKnuckle = hand.joint(HandJointId.MIDDLE_KNUCKLE) ?: return null
        return middleMeta + (indexKnuckle - middleKnuckle)
    }
}
