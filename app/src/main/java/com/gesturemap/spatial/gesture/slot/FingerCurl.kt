package com.gesturemap.spatial.gesture.slot

import com.gesturemap.spatial.gesture.HandJointId
import com.gesturemap.spatial.gesture.TrackedHand
import com.gesturemap.spatial.gesture.Vec3
import kotlin.math.acos

/**
 * 四指弯曲测量与「握拳门」。
 *
 * 2026-12-07 用户裁决：弯曲度只取「从指尖往下第一个关节（DIP）+ 第二个关节（PIP）」的弯曲角之和，
 * 超过 [CURL_THRESHOLD_DEG] 视为该指弯曲幅度大；同一只手有 [MIN_CURLED_FINGERS] 根以上手指
 * 达到阈值时，该手的四指环滑条停用，手指伸出并稳定 [RELEASE_FRAMES] 帧后恢复。
 *
 * 为什么不用指根（MCP）：指点手势时食指伸出，其余手指的 MCP 会自然弯曲；把 MCP 算进来会让
 * 「右手食指滑左手 UI」这种正常姿态被当成握拳。DIP+PIP 只反映远端指节折叠，放松的伸指姿态
 * 达不到 80°。
 */
object FingerCurl {

    /** 单指「弯曲幅度大」的阈值：DIP 与 PIP 弯曲角之和（度）。 */
    const val CURL_THRESHOLD_DEG = 80f

    /** 同一只手达到阈值的指头数 ≥ 此值即判定为「握拳」。 */
    const val MIN_CURLED_FINGERS = 2

    /** 从握拳恢复需要连续伸出的帧数（约 3 帧 ≈ 50~100ms）。 */
    const val RELEASE_FRAMES = 3

    /** 一根手指的四个关节：指根（MCP）→ 中节（PIP）→ 远端（DIP）→ 指尖。 */
    private data class FingerChain(
        val mcp: HandJointId,
        val pip: HandJointId,
        val dip: HandJointId,
        val tip: HandJointId
    )

    private val FINGERS = listOf(
        FingerChain(
            HandJointId.INDEX_PROXIMAL, HandJointId.INDEX_MIDDLE,
            HandJointId.INDEX_DISTAL, HandJointId.INDEX_TIP
        ),
        FingerChain(
            HandJointId.MIDDLE_PROXIMAL, HandJointId.MIDDLE_MIDDLE,
            HandJointId.MIDDLE_DISTAL, HandJointId.MIDDLE_TIP
        ),
        FingerChain(
            HandJointId.RING_PROXIMAL, HandJointId.RING_MIDDLE,
            HandJointId.RING_DISTAL, HandJointId.RING_TIP
        ),
        FingerChain(
            HandJointId.LITTLE_PROXIMAL, HandJointId.LITTLE_MIDDLE,
            HandJointId.LITTLE_DISTAL, HandJointId.LITTLE_TIP
        )
    )

    /**
     * 四指各自的「DIP + PIP 弯曲角之和」（度，食指→小指）。
     *
     * 任一关节缺失的指头为 [Float.NaN]；四指全部缺失时返回 null。
     */
    fun bendSumsDeg(hand: TrackedHand?): FloatArray? {
        hand ?: return null
        val sums = FloatArray(FINGERS.size) { Float.NaN }
        var known = 0
        FINGERS.forEachIndexed { i, f ->
            val mcp = hand.joint(f.mcp)
            val pip = hand.joint(f.pip)
            val dip = hand.joint(f.dip)
            val tip = hand.joint(f.tip)
            if (mcp != null && pip != null && dip != null && tip != null) {
                sums[i] = bendAt(pip, mcp, dip) + bendAt(dip, pip, tip)
                known++
            }
        }
        return if (known == 0) null else sums
    }

    /** 达到阈值的指头数；关节全缺失时返回 null。 */
    fun curledFingerCount(hand: TrackedHand?, thresholdDeg: Float = CURL_THRESHOLD_DEG): Int? {
        val sums = bendSumsDeg(hand) ?: return null
        return sums.count { !it.isNaN() && it > thresholdDeg }
    }

    /**
     * 关节 [joint] 处的弯曲角（度）：两条相邻指节方向的夹角取补角。
     * 伸直 = 0°，完全折叠 ≈ 180°。
     */
    private fun bendAt(joint: Vec3, a: Vec3, b: Vec3): Float {
        val u = (a - joint).normalized()
        val v = (b - joint).normalized()
        if (u.isNearZero() || v.isNearZero()) return 0f
        val angle = Math.toDegrees(acos(u.dot(v).coerceIn(-1f, 1f).toDouble())).toFloat()
        return (180f - angle).coerceIn(0f, 180f)
    }
}

/**
 * 单手「握拳」状态机（带恢复消抖）。
 *
 * 进入立即生效（握拳时四指环必须马上停用，否则握拳过程中的拇指会误触环）；
 * 恢复需要连续 [releaseFrames] 帧不足 [minCurledFingers] 根弯曲，避免阈值附近抖动导致环闪烁。
 */
class FistGate(
    private val thresholdDeg: Float = FingerCurl.CURL_THRESHOLD_DEG,
    private val minCurledFingers: Int = FingerCurl.MIN_CURLED_FINGERS,
    private val releaseFrames: Int = FingerCurl.RELEASE_FRAMES
) {
    /** 当前是否判定为握拳（该手四指环停用）。 */
    var isFist: Boolean = false
        private set

    /** 最近一帧达到阈值的指头数（日志/调试用）。 */
    var lastCurledFingers: Int = 0
        private set

    private var releaseCount = 0

    fun update(hand: TrackedHand?): Boolean {
        val curled = FingerCurl.curledFingerCount(hand, thresholdDeg)
        if (curled == null) {
            isFist = false
            releaseCount = 0
            lastCurledFingers = 0
            return false
        }
        lastCurledFingers = curled
        if (curled >= minCurledFingers) {
            isFist = true
            releaseCount = 0
        } else if (isFist) {
            releaseCount++
            if (releaseCount >= releaseFrames) {
                isFist = false
                releaseCount = 0
            }
        } else {
            releaseCount = 0
        }
        return isFist
    }

    fun reset() {
        isFist = false
        releaseCount = 0
        lastCurledFingers = 0
    }
}
