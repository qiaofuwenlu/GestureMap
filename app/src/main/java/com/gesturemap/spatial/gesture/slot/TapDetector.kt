package com.gesturemap.spatial.gesture.slot

import com.gesturemap.spatial.gesture.Vec3

/**
 * 一帧的点击输入。
 *
 * [normalM] 传绝对值：法向正负在掌侧/背侧都可能出现，点击只关心“离环面多近”。
 * [valueChanged] 由调用方填“本帧用户产生的值是否变化”；播放器自身前进不算。
 */
data class TapFrame(
    val planarM: Float,
    val normalM: Float,
    val pos: Vec3?,
    val valueChanged: Boolean = false
)

/**
 * 双击检测器（纯 Kotlin）。
 *
 * 为什么不用“深度脉冲”而用“中心驻留”：实测环面浮在掌面外 1.5cm，指尖碰到掌面时距环面
 * 已约 1.5cm，而激活阈本身是 2.0cm，可下压行程只剩约 5mm，接近手抖噪声；驻留判据更稳。
 *
 * 规则（2026-12-06 实测后）：
 * - 中心区：平面 ≤ 0.8cm 且法向 ≤ 2.2cm；
 * - 一次点击：连续驻留 ≥ 60ms，期间位移 < 6mm（实测抖动中位 2.8mm）；
 * - 最近 200ms 内用户改过值 → 不计数（防止滑完顺手点一下）；
 * - 双击：两次间隔 ≤ 450ms、落点相距 ≤ 1.5cm；
 * - 重新计数：必须先离开中心（平面 > 0.9cm 或法向 > 2.6cm）；
 * - 单击不动作。
 */
class TapDetector(
    private val centerRadiusM: Float = 0.008f,
    private val maxNormalM: Float = 0.022f,
    private val dwellNs: Long = 60_000_000L,
    private val stillM: Float = 0.006f,
    private val valueQuietNs: Long = 200_000_000L,
    private val doubleWindowNs: Long = 450_000_000L,
    private val tapDistanceM: Float = 0.015f,
    private val rearmPlanarM: Float = 0.009f,
    private val rearmNormalM: Float = 0.026f,
    /** true = 单击立即触发（GestureMap 方形/圆形切换用单击）；false = GestureItv 原双击语义。 */
    private val singleTap: Boolean = false
) {
    private class State {
        var armed = true
        var entered = false
        var enterPos: Vec3? = null
        var enterNs = 0L
        var lastTapNs = 0L
        var lastTapPos: Vec3? = null
        var lastValueChangeNs = 0L
    }

    private val states = HashMap<BindingKey, State>()

    /**
     * 推进一个绑定的点击判定。
     * @return 本帧是否构成一次有效双击。单击与未达标都返回 false。
     */
    fun update(key: BindingKey, frame: TapFrame, nowNs: Long): Boolean {
        val s = states.getOrPut(key) { State() }
        if (frame.valueChanged) s.lastValueChangeNs = nowNs

        if (!s.armed) {
            // 上一次点击后必须先离开中心，才能开始下一次计数
            if (frame.planarM > rearmPlanarM || frame.normalM > rearmNormalM) {
                s.armed = true
            }
            s.entered = false
            s.enterPos = null
            s.enterNs = 0L
            return false
        }

        val inCenter = frame.planarM <= centerRadiusM && frame.normalM <= maxNormalM
        if (!inCenter) {
            s.entered = false
            s.enterPos = null
            s.enterNs = 0L
            return false
        }

        if (!s.entered) {
            s.entered = true
            s.enterPos = frame.pos
            s.enterNs = nowNs
            return false
        }

        val start = s.enterPos
        val pos = frame.pos
        if (pos != null && start != null && (pos - start).length() > stillM) {
            // 驻留期间移动过多：以新位置重新计时，避免“路过中心”被当成点击
            s.enterPos = pos
            s.enterNs = nowNs
            return false
        }

        if (nowNs - s.enterNs < dwellNs) return false
        if (nowNs - s.lastValueChangeNs < valueQuietNs) return false

        if (singleTap) {
            s.entered = false
            s.enterPos = null
            s.enterNs = 0L
            s.armed = false
            return true
        }

        val tapPos = pos ?: s.enterPos
        val lastPos = s.lastTapPos
        val isDouble = s.lastTapNs != 0L &&
            nowNs - s.lastTapNs <= doubleWindowNs &&
            tapPos != null && lastPos != null &&
            (tapPos - lastPos).length() <= tapDistanceM

        if (isDouble) {
            // 双击后清空，防止第三下继续串成双击
            s.lastTapNs = 0L
            s.lastTapPos = null
        } else {
            s.lastTapNs = nowNs
            s.lastTapPos = tapPos
        }
        s.entered = false
        s.enterPos = null
        s.enterNs = 0L
        s.armed = false
        return isDouble
    }

    /** 手丢失/场景切换时清掉某个绑定的状态。 */
    fun reset(key: BindingKey) {
        states.remove(key)
    }

    fun resetAll() {
        states.clear()
    }
}
