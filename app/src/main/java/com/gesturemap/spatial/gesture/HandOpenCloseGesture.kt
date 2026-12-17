package com.gesturemap.spatial.gesture

/**
 * 单手开合手势检测器：手掌**张开 → 握拳**的连续动作。
 *
 * ## 核心指标：手掌开合度
 * 掌心 = 四指指根（INDEX/MIDDLE/RING/LITTLE_PROXIMAL）平均；
 * 开合度 = 四指指尖（INDEX/MIDDLE/RING/LITTLE_TIP）到掌心的平均距离（米）。
 *
 * 张开时手指伸直，指尖远离掌心（约 7~9cm）；
 * 握拳时指尖弯向掌心，距离缩短（约 2~4cm）。
 *
 * ## 为什么用「相对摆幅」而不是绝对阈值（2026-12-07 真机第二轮）
 * 纯绝对阈值在多只手 / 多种自然姿势下不可靠：实测「放松」的手开合度为
 * 0.054~0.067m，正好横跨旧的 openThreshold=0.060 / closeThreshold=0.045，
 * 状态机在 IDLE⇄OPEN_HOLD 之间来回抖，只有握到极紧（<4cm）才触发，
 * 用户主观感受就是「很难触发」。
 *
 * 现在改为 **相对摆幅** 判定：先记录本次张开过程的峰值开合度 `openPeakM`，
 * 开合度从峰值回落 [OpenCloseConfig.swingM] 才算一次握拳。不同手型/姿势只需
 * 真实的「张开→握拳」摆幅，不依赖绝对基线；[OpenCloseConfig.openFloorM]
 * 只负责滤掉「一直握拳」的手，避免从拳头本身起算。
 *
 * ## 状态机
 * ```
 * IDLE ──张开(≥openFloor,消抖N帧)──> OPEN_HOLD ──回落≥swing(消抖N帧,且在时间窗内)──> TRIGGERED
 *   ↑                                  │                                            │
 *   │                                  └─超时(>maxGap)─> IDLE                       │
 *   └────────────────────── 冷却结束 <───────────────────────────────────────────────┘
 * ```
 *
 * ## 防误触参数（见 [OpenCloseConfig]）
 * - 张开下限 5.0cm：低于它的手视为一直握拳，不参与判定
 * - 回落摆幅 1.2cm：真实握拳摆幅 2~4cm，留 1cm 以上噪声余量
 * - 消抖 3 帧：过滤瞬时抖动
 * - 时间窗 80ms ~ 1600ms：太快是抖动，太慢是两个独立动作
 * - 冷却 250ms：触发后短时间内不重复触发
 */
class HandOpenCloseGesture(
    private val config: OpenCloseConfig = OpenCloseConfig()
) {
    private enum class Phase { IDLE, OPEN_HOLD, TRIGGERED }

    private var phase = Phase.IDLE
    private var openStableFrames = 0
    private var closeStableFrames = 0
    private var openTimestampNs: Long = 0L
    private var cooldownUntilNs: Long = 0L

    /** 本次张开过程的峰值开合度（米）：握拳判定按「从峰值回落」算，与手型/姿势无关。 */
    private var openPeakM: Float = 0f

    /** 最近一次的开合度（米），便于日志/调试。 */
    var lastOpenness: Float = 0f
        private set

    /** 最近一次触发时的回落摆幅（米），便于日志/调试。 */
    var lastSwing: Float = 0f
        private set

    fun reset() {
        phase = Phase.IDLE
        openStableFrames = 0
        closeStableFrames = 0
        openTimestampNs = 0L
        cooldownUntilNs = 0L
        openPeakM = 0f
        lastSwing = 0f
    }

    /**
     * 推进一帧。
     * @return true 表示本帧检测到一次有效的「张开→握拳」开合手势。
     */
    fun update(hand: TrackedHand?): Boolean {
        if (hand == null) {
            reset()
            return false
        }
        // 冷却期内直接忽略
        if (hand.tsNs < cooldownUntilNs) return false

        val openness = calcOpenness(hand) ?: run { reset(); return false }
        lastOpenness = openness

        return when (phase) {
            Phase.IDLE -> {
                if (openness >= config.openFloorM) {
                    openPeakM = maxOf(openPeakM, openness)
                    openStableFrames++
                    if (openStableFrames >= config.stableFrames) {
                        phase = Phase.OPEN_HOLD
                        openTimestampNs = hand.tsNs
                        closeStableFrames = 0
                    }
                } else {
                    // 一直握拳：不形成张开基线，避免「拳头本身」被当成张开
                    openStableFrames = 0
                    openPeakM = 0f
                }
                false
            }
            Phase.OPEN_HOLD -> {
                // 继续张开时更新峰值（张开是渐进动作，峰值可能在消抖后才到）
                openPeakM = maxOf(openPeakM, openness)
                val gapMs = (hand.tsNs - openTimestampNs) / 1_000_000f
                val swing = openPeakM - openness
                when {
                    // 超出最大时间间隔：视为两个独立动作，放弃
                    gapMs > config.maxGapMs -> {
                        toIdle()
                        false
                    }
                    // 回落幅度不够：还是同一个姿势的抖动
                    swing < config.swingM -> {
                        closeStableFrames = 0
                        false
                    }
                    // 在最小间隔内就回落：太快，可能是抖动，重置
                    gapMs < config.minGapMs -> {
                        toIdle()
                        false
                    }
                    else -> {
                        closeStableFrames++
                        if (closeStableFrames >= config.stableFrames) {
                            phase = Phase.TRIGGERED
                            cooldownUntilNs = hand.tsNs + (config.cooldownMs * 1_000_000L)
                            lastSwing = swing
                            true
                        } else false
                    }
                }
            }
            Phase.TRIGGERED -> {
                // 触发后进入冷却，本帧不重复触发；等冷却结束自动回到 IDLE
                if (hand.tsNs >= cooldownUntilNs) {
                    toIdle()
                }
                false
            }
        }
    }

    private fun toIdle() {
        phase = Phase.IDLE
        openStableFrames = 0
        closeStableFrames = 0
        openPeakM = 0f
    }

    /**
     * 计算手掌开合度：四指指尖到掌心的平均距离（米）。
     * 关节不全时返回 null。
     */
    private fun calcOpenness(hand: TrackedHand): Float? {
        val idxProx = hand.joint(HandJointId.INDEX_PROXIMAL) ?: return null
        val midProx = hand.joint(HandJointId.MIDDLE_PROXIMAL) ?: return null
        val ringProx = hand.joint(HandJointId.RING_PROXIMAL) ?: return null
        val litProx = hand.joint(HandJointId.LITTLE_PROXIMAL) ?: return null
        val idxTip = hand.joint(HandJointId.INDEX_TIP) ?: return null
        val midTip = hand.joint(HandJointId.MIDDLE_TIP) ?: return null
        val ringTip = hand.joint(HandJointId.RING_TIP) ?: return null
        val litTip = hand.joint(HandJointId.LITTLE_TIP) ?: return null

        // 掌心 = 四指指根平均
        val palm = (idxProx + midProx + ringProx + litProx) * 0.25f
        val d1 = (idxTip - palm).length()
        val d2 = (midTip - palm).length()
        val d3 = (ringTip - palm).length()
        val d4 = (litTip - palm).length()
        return (d1 + d2 + d3 + d4) * 0.25f
    }
}

/**
 * 单手开合手势参数。
 *
 * 2026-12-07 真机第二轮：由「绝对张开/握拳阈值」改为一组更耐手型差异的参数
 * （详见 [HandOpenCloseGesture] 类注释）。旧参数 openThreshold=6.5cm /
 * closeThreshold=4.0cm / 时间窗 300~1500ms 在真机上实测「放松手」正好落在
 * 两者之间，导致极难触发。
 */
data class OpenCloseConfig(
    /** 进入「张开」状态的下限（米）：低于它的手视为一直握拳 */
    val openFloorM: Float = 0.050f,
    /** 从张开峰值回落的最小摆幅（米）：真实握拳 2~4cm，取 1.2cm 留噪声余量 */
    val swingM: Float = 0.012f,
    /** 状态需连续稳定的帧数（消抖），默认 3 帧 ≈ 40~100ms */
    val stableFrames: Int = 3,
    /** 张开到握拳的最小间隔（毫秒），默认 80ms，更快视为抖动 */
    val minGapMs: Float = 80f,
    /** 张开到握拳的最大间隔（毫秒），默认 1600ms，更慢视为两个独立动作 */
    val maxGapMs: Float = 1600f,
    /** 触发后的冷却时间（毫秒），默认 250ms */
    val cooldownMs: Long = 250L
)
