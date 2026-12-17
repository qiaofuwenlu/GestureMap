package com.gesturemap.spatial.gesture.slot

/** 一个本帧到达 ACTIVE 的持续控制候选。 */
data class SlotCandidate(
    val key: BindingKey,
    /** 指尖到该控件“可触线”的 3D 距离（米）；越小越优先，只用于同帧并发时比大小。 */
    val distanceM: Float
)

/** 一帧的槽位判定结果。 */
data class SlotDecision(
    /** 当前持有控制位的绑定；null 表示控制位空闲。 */
    val owner: BindingKey?,
    /** 本帧被拒绝的候选（HUD 用于提示“已占用”）。 */
    val blocked: List<BindingKey>,
    /** 本帧 owner 是否发生变化（获取或释放）。 */
    val changed: Boolean
)

/**
 * 全局控制位仲裁器（纯 Kotlin，无引擎依赖）。
 *
 * 规则（2026-12-06 用户裁决）：
 * - 同一时间只允许一个持续控制属性；左右手共用同一个槽位；
 * - 先到先得 + 粘性：owner 没离开前，别的手指碰别的控件不生效；
 * - owner 离开持续 [releaseHoldNs] 才释放，随后强制空 [idleGapNs]；
 * - 新主必须在“owner 开始离开之后”才进入过 ACTIVE——一直躺着的手指不能趁虚接手；
 * - 操作手丢失时用更长的 [operatorLostHoldNs]，避免短暂丢帧就断控。
 *
 * 为什么“躺着的手指不能接手”：掌上 5 个控件空间必然有重叠，若允许已按在别处的手指
 * 在释放瞬间自动变成新主，用户会感觉控件自己换属性；要求重新进入能显著降低误切。
 */
class ControlSlotManager(
    private val releaseHoldNs: Long = 100_000_000L,
    private val operatorLostHoldNs: Long = 300_000_000L,
    private val idleGapNs: Long = 16_000_000L
) {
    var owner: BindingKey? = null
        private set

    /** owner 第一次从候选集合里消失的时刻；0 表示当前没在释放。 */
    private var missingSinceNs = 0L

    /** 最近一次释放开始时 owner 已缺失的时刻；新主资格以此为准。 */
    private var releaseStartNs = 0L

    /** 释放后必须等到这个时刻才允许新主进入。 */
    private var exhaustedUntilNs = 0L

    /** 每个绑定本帧连续处于 ACTIVE 的起始时刻；“重新进入”就是靠它判断。 */
    private val activeSinceNs = HashMap<BindingKey, Long>()

    /**
     * 推进一帧。
     *
     * @param candidates 本帧处于 ACTIVE 的持续绑定；非 ACTIVE 不要传。
     * @param nowNs 单调时间（ns）；同一帧内多次调用应传相同值。
     * @param lostOperators 本帧操作手丢失的操作者；只影响 owner 的释放窗口。
     */
    fun update(
        candidates: List<SlotCandidate>,
        nowNs: Long,
        lostOperators: Set<Operator> = emptySet()
    ): SlotDecision {
        val nowKeys = HashSet<BindingKey>(candidates.size)
        for (c in candidates) nowKeys.add(c.key)
        activeSinceNs.keys.retainAll(nowKeys)
        for (k in nowKeys) {
            if (!activeSinceNs.containsKey(k)) activeSinceNs[k] = nowNs
        }

        var changed = false
        val current = owner
        if (current != null) {
            if (nowKeys.contains(current)) {
                // owner 仍在，清掉“正在释放”的计时
                missingSinceNs = 0L
            } else {
                if (missingSinceNs == 0L) missingSinceNs = nowNs
                val hold = if (lostOperators.contains(current.operator)) {
                    operatorLostHoldNs
                } else {
                    releaseHoldNs
                }
                if (nowNs - missingSinceNs >= hold) {
                    releaseStartNs = missingSinceNs
                    owner = null
                    exhaustedUntilNs = nowNs + idleGapNs
                    missingSinceNs = 0L
                    changed = true
                }
            }
        }

        if (owner == null && nowNs >= exhaustedUntilNs) {
            // 只有“释放开始之后才进入 ACTIVE”的候选才有资格；一直躺着的不算
            val eligible = candidates.filter { c ->
                (activeSinceNs[c.key] ?: nowNs) >= releaseStartNs
            }
            val winner = eligible.minWithOrNull(
                compareBy<SlotCandidate> { it.distanceM }.thenBy {
                    if (it.key.operator == Operator.INDEX) 0 else 1
                }
            )
            if (winner != null) {
                owner = winner.key
                changed = true
            }
        }

        val blocked = if (owner != null) {
            candidates.map { it.key }.filter { it != owner }
        } else {
            emptyList()
        }
        return SlotDecision(owner, blocked, changed)
    }

    /** 场景重置或双手同时丢失时清空，避免把旧主人带回下一帧。 */
    fun reset() {
        owner = null
        missingSinceNs = 0L
        releaseStartNs = 0L
        exhaustedUntilNs = 0L
        activeSinceNs.clear()
    }
}
