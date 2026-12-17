package com.gesturemap.spatial.gesture.slot

/**
 * 两次开合检测器（纯 Kotlin）。
 *
 * 为什么单独一层：单手开合本身已经由 `HandOpenCloseGesture` 判定（张开→握拳），
 * 但它的冷却默认 1500ms，按原值永远打不出第二下。这里只负责“两次触发是否足够近”，
 * 单次开合的动作语义由调用方决定（左=重置、右=跟随）。
 * 单次周期与冷却由调用方的 `OpenCloseConfig` 控制（建议 maxGap 700ms、冷却 250ms）。
 */
class DoubleOpenClose(
    private val doubleWindowNs: Long = 1_500_000_000L
) {
    private var pending = false
    private var lastTriggerNs = 0L

    /**
     * @param triggered 本帧是否发生了一次完整开合
     * @return 本帧是否构成“两次开合”
     */
    fun update(triggered: Boolean, nowNs: Long): Boolean {
        if (!triggered) return false
        if (pending && nowNs - lastTriggerNs <= doubleWindowNs) {
            pending = false
            lastTriggerNs = 0L
            return true
        }
        pending = true
        lastTriggerNs = nowNs
        return false
    }

    fun reset() {
        pending = false
        lastTriggerNs = 0L
    }
}
