package com.gesturemap.spatial.gesture

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingData
import com.pico.spatial.tracking.hand.HandTrackingProvider
import kotlin.math.cos
import kotlin.math.sin

/** 手部帧数据源：真机 provider 与模拟器假数据都实现这个接口，算法层不感知差异。 */
interface PalmRingHandSource {
    /** 手部输入当前是否可用（真机看 provider 的 supportState，模拟源恒为 true）。 */
    val handAvailable: Boolean get() = true

    fun start(onHand: (HandFrame) -> Unit)
    fun stop()
    fun status(): String

    /**
     * 每 500ms 调一次的看门狗。
     *
     * 真机上「退出应用再打开」时，provider 可能在授权对话框返回前就已 start（返回
     * WITHOUT_PERMISSION 且不再产帧），或进程被系统回收后 provider 失效；此时手部控件会整块
     * 不显示。看门狗在长时间收不到帧时重启 provider 自愈；模拟源不需要。
     *
     * @param nowMs `SystemClock.elapsedRealtime()`，与数据回调同一时钟
     */
    fun watchdog(nowMs: Long) = Unit
}

/**
 * 真机手部追踪。左右手独立映射到算法需要的 11 个关节；`isReady` 由 provider 的 supportState 间接体现。
 */
class RealHandSource : PalmRingHandSource {

    private val provider = HandTrackingProvider()
    private var callback: ((HandFrame) -> Unit)? = null
    private var lastResult: String = "not-started"
    @Volatile
    private var lastDataAtMs: Long = 0
    private var dataCount: Long = 0
    private var validCount: Long = 0
    private var lastLogMs: Long = 0
    /** 监听器是否已注册：看门狗重启 provider 时不能重复 addListener。 */
    private var listenerRegistered = false
    /** 最近一次（重）启动的时刻，用于重启冷却。 */
    private var lastStartMs: Long = 0
    private var restarts: Int = 0

    /** 真机上只有系统明确返回 SUPPORTED 才认为手部输入可用（未授权为 WITHOUT_PERMISSION）。 */
    override val handAvailable: Boolean
        get() = provider.supportState == DataProvider.SupportState.SUPPORTED

    private val listener = object : DataProvider.DataListener<HandTrackingData> {
        override fun onProvideData(data: HandTrackingData) {
            dataCount++
            val frame = convert(data)
            if (frame.left != null || frame.right != null) validCount++
            val now = SystemClock.elapsedRealtime()
            if (now - lastLogMs > 1000) {
                lastLogMs = now
                // 纯增量日志：手腕/间距/环几何依赖点，限流 1 行/秒
                val lw = runCatching { data.left?.joint(HandJoint.Index.WRIST)?.position }.getOrNull()
                val rw = runCatching { data.right?.joint(HandJoint.Index.WRIST)?.position }.getOrNull()
                val dWrist = if (lw != null && rw != null) kotlin.math.sqrt(
                    (lw.x - rw.x) * (lw.x - rw.x) +
                        (lw.y - rw.y) * (lw.y - rw.y) +
                        (lw.z - rw.z) * (lw.z - rw.z)
                ) else -1f
                val msg = "Lwrist=$lw Rwrist=$rw dWrist=%.3f | " +
                    "LmidMeta=${frame.left?.joint(HandJointId.MIDDLE_METACARPAL)} " +
                    "LmidProx=${frame.left?.joint(HandJointId.MIDDLE_PROXIMAL)} " +
                    "LmidTip=${frame.left?.joint(HandJointId.MIDDLE_TIP)} " +
                    "Rindex=${frame.right?.joint(HandJointId.INDEX_TIP)} | " +
                    "left=${frame.left != null} right=${frame.right != null} " +
                    "joints=${frame.left?.joints?.size ?: 0}/${frame.right?.joints?.size ?: 0} " +
                    "support=${provider.supportState} state=${provider.state} " +
                    "frames=$dataCount valid=$validCount age=${now - lastDataAtMs}ms"
                Log.i(TAG, msg.format(dWrist))
            }
            lastDataAtMs = now
            callback?.invoke(frame)
        }
    }

    override fun start(onHand: (HandFrame) -> Unit) {
        callback = onHand
        if (!listenerRegistered) {
            provider.addListener(listener)
            listenerRegistered = true
        }
        startProvider()
    }

    /** 实际调用 `provider.start()`；看门狗与首次启动共用，保证日志与时钟一致。 */
    private fun startProvider() {
        val result = runCatching { provider.start() }
            .onFailure { Log.e(TAG, "start failed", it) }
            .getOrNull()
        lastResult = "start=$result support=${provider.supportState} state=${provider.state} " +
            "restarts=$restarts"
        Log.i(TAG, lastResult)
        lastDataAtMs = SystemClock.elapsedRealtime()
        lastStartMs = lastDataAtMs
    }

    /**
     * 掉线自愈：超过 [STALL_RESTART_MS] 没有任何手部帧就停掉并重启 provider。
     *
     * 触发场景（2026-12-07 真机问题 3）：退出应用再打开时，权限对话框晚于 provider.start
     * 返回，provider 停在 WITHOUT_PERMISSION 不再产帧；或进程被回收后 provider 失效。
     * 重启后 supportState 会重新读取，授权已给就能恢复出帧。
     */
    override fun watchdog(nowMs: Long) {
        if (callback == null) return
        if (nowMs - lastDataAtMs < STALL_RESTART_MS) return
        if (nowMs - lastStartMs < RESTART_COOLDOWN_MS) return
        restarts++
        Log.w(
            TAG,
            "hand frames stalled ${nowMs - lastDataAtMs}ms " +
                "(support=${provider.supportState} state=${provider.state}) → restart provider #$restarts"
        )
        runCatching { provider.stop() }.onFailure { Log.e(TAG, "stop before restart failed", it) }
        startProvider()
    }

    override fun stop() {
        if (listenerRegistered) {
            runCatching { provider.removeListener(listener) }
            listenerRegistered = false
        }
        runCatching { provider.stop() }
        callback = null
        Log.i(TAG, "stopped, frames=$dataCount")
    }

    override fun status(): String =
        "$lastResult frames=$dataCount valid=$validCount age=${SystemClock.elapsedRealtime() - lastDataAtMs}ms"

    private companion object {
        private const val TAG = "RealHandSource"
        /** 超过这么久没有手部帧就认为 provider 掉线（正常 30~72Hz，远小于此值）。 */
        private const val STALL_RESTART_MS = 2_500L
        /** 两次重启之间的最小间隔，避免反复重建拖慢主线程。 */
        private const val RESTART_COOLDOWN_MS = 3_000L
    }

    /** 左右手独立转换：任一只缺失或关节不足时该只手为 null，另一只不受影响。 */
    private fun convert(data: HandTrackingData): HandFrame {
        val ts = SystemClock.elapsedRealtimeNanos()
        return HandFrame(convertHand(data.left, ts), convertHand(data.right, ts))
    }

    private fun convertHand(hand: HandPose?, ts: Long): TrackedHand? {
        if (hand == null) return null
        val joints = HashMap<HandJointId, Vec3>(16)
        val rotations = HashMap<HandJointId, Quat4>(16)
        fun put(id: HandJointId, index: HandJoint.Index) {
            val j = runCatching { hand.joint(index) }.getOrNull() ?: return
            val p = j.position
            joints[id] = Vec3(p.x, p.y, p.z)
            val r = runCatching { j.rotation }.getOrNull()
            if (r != null) rotations[id] = Quat4(r.x, r.y, r.z, r.w)
        }
        put(HandJointId.WRIST, HandJoint.Index.WRIST)
        put(HandJointId.INDEX_PROXIMAL, HandJoint.Index.INDEX_PROXIMAL)
        put(HandJointId.INDEX_MIDDLE, HandJoint.Index.INDEX_INTERMEDIATE)
        put(HandJointId.INDEX_DISTAL, HandJoint.Index.INDEX_DISTAL)
        put(HandJointId.INDEX_TIP, HandJoint.Index.INDEX_TIP)
        put(HandJointId.MIDDLE_METACARPAL, HandJoint.Index.MIDDLE_METACARPAL)
        put(HandJointId.MIDDLE_METACARPAL_BASE, HandJoint.Index.MIDDLE_METACARPAL)
        put(HandJointId.MIDDLE_KNUCKLE, HandJoint.Index.MIDDLE_PROXIMAL)
        put(HandJointId.MIDDLE_PROXIMAL, HandJoint.Index.MIDDLE_PROXIMAL)
        put(HandJointId.MIDDLE_MIDDLE, HandJoint.Index.MIDDLE_INTERMEDIATE)
        put(HandJointId.MIDDLE_DISTAL, HandJoint.Index.MIDDLE_DISTAL)
        put(HandJointId.MIDDLE_TIP, HandJoint.Index.MIDDLE_TIP)
        put(HandJointId.RING_PROXIMAL, HandJoint.Index.RING_PROXIMAL)
        put(HandJointId.RING_MIDDLE, HandJoint.Index.RING_INTERMEDIATE)
        put(HandJointId.RING_DISTAL, HandJoint.Index.RING_DISTAL)
        put(HandJointId.RING_TIP, HandJoint.Index.RING_TIP)
        put(HandJointId.LITTLE_METACARPAL, HandJoint.Index.LITTLE_METACARPAL)
        put(HandJointId.LITTLE_PROXIMAL, HandJoint.Index.LITTLE_PROXIMAL)
        put(HandJointId.LITTLE_MIDDLE, HandJoint.Index.LITTLE_INTERMEDIATE)
        put(HandJointId.LITTLE_DISTAL, HandJoint.Index.LITTLE_DISTAL)
        put(HandJointId.LITTLE_TIP, HandJoint.Index.LITTLE_TIP)
        put(HandJointId.THUMB_METACARPAL, HandJoint.Index.THUMB_METACARPAL)
        put(HandJointId.THUMB_PROXIMAL, HandJoint.Index.THUMB_PROXIMAL)
        put(HandJointId.THUMB_DISTAL, HandJoint.Index.THUMB_DISTAL)
        put(HandJointId.THUMB_TIP, HandJoint.Index.THUMB_TIP)
        return if (joints.size < 10) null else TrackedHand(joints, ts, rotations)
    }
}

/**
 * 模拟手：在视频前方构造一只"左手"，拇指沿环面绕圈，按脚本走完
 * 空闲 → 悬停 → 顺时针增大 → 逆时针减小到 0 → 到界后继续顺时针（应无变化）。
 * 用于模拟器无手部追踪时验证 UI 与算法；真机应使用 RealHandSource。
 */
class SimulatedHandSource : PalmRingHandSource {

    /**
     * Stage（全局）坐标 → SpatialView 内容坐标的原点差，由宿主在创建转换父实体后写入：
     * globalOffset = -convertPositionFrom(ZERO, null)。默认 0 表示两者原点重合。
     */
    var globalOffset: Vec3 = Vec3.ZERO

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var startMs = 0L
    private var angle = 0.0f
    private var lastMs = 0L
    private var callback: ((HandFrame) -> Unit)? = null
    private var scriptPhase = "IDLE"

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtimeNanos()
            val t = (now - startMs) / 1_000_000_000f
            val dt = if (lastMs == 0L) 0.033f else (now - lastMs) / 1_000_000_000f
            lastMs = now
            val loop = t % LOOP_S
            val (phase, zDist, dir, openness) = when {
                loop < 3f -> Quad("IDLE(远离8cm)", 0.080f, 0f, 0.6f)
                loop < 5f -> Quad("HOVER(悬停2.0cm)", 0.020f, 0f, 0.6f)
                loop < 11f -> Quad("ACTIVE 顺时针→增大", 0.008f, -1f, 0.6f)
                loop < 17f -> Quad("ACTIVE 逆时针→减小", 0.008f, 1f, 0.6f)
                loop < 19f -> Quad("ACTIVE 顺时针(已到界)", 0.008f, -1f, 0.6f)
                loop < 20f -> Quad("张开(准备握拳)", 0.020f, 0f, 1f)
                loop < 21f -> Quad("握拳中", 0.020f, 0f, 0f)
                loop < 22f -> Quad("握拳保持", 0.020f, 0f, 0f)
                else -> Quad("恢复半开", 0.020f, 0f, 0.6f)
            }
            scriptPhase = phase
            angle += dir * SPEED_RAD_S * dt
            android.util.Log.i("SimSrc", "phase=$phase dir=$dir angle=%.2f(%.1f°)"
                .format(angle, Math.toDegrees(angle.toDouble()).toFloat()))
            callback?.invoke(HandFrame(synthesize(angle, zDist, openness, now), null))
            handler.postDelayed(this, 33)
        }
    }

    private data class Quad(val a: String, val b: Float, val c: Float, val d: Float)

    override fun start(onHand: (HandFrame) -> Unit) {
        callback = onHand
        running = true
        startMs = SystemClock.elapsedRealtimeNanos()
        lastMs = 0L
        angle = Math.PI.toFloat() // 起始角落在拇指真实所在的一侧（-X）
        handler.post(tick)
        Log.i(TAG, "simulated hand started")
    }

    override fun stop() {
        running = false
        handler.removeCallbacks(tick)
        callback = null
    }

    override fun status(): String = "SIMULATED phase=$scriptPhase"

    /**
     * 构造一帧**左手**：手掌平面在 X-Y、掌心法线 +Z（朝向使用者）。
     * 左手掌心朝脸时**拇指/食指在 -X、小指在 +X**（`小指 - 食指 = +X = up × 掌心外向`），
     * 与 [PalmRingSlider.geometry] 的基向量推导一致；环锚点为中指指缝→指尖中点，沿法线外偏 1.5cm。
     * 拇指沿环心半径 2.6cm（< 环半径 3cm）绕圈，zDist 为拇指到**环平面**的距离。
     * @param openness 手掌开合度 0=握拳（指尖贴近掌心）~ 1=张开（指尖伸直）
     */
    private fun synthesize(angleRad: Float, zDist: Float, openness: Float, nowNs: Long): TrackedHand {
        // BASE 是希望环出现的「内容空间」位置；globalOffset 由宿主按
        // ringRoot.convertPositionFrom(ZERO, null) 反推（Stage 与 SpatialView 容器原点之差），
        // 因为真机关节是全局/Stage 坐标，这样模拟源与真机走同一条坐标转换路径。
        val p = Vec3(0.24f, 1.22f, -1.12f) + globalOffset
        val joints = HashMap<HandJointId, Vec3>(20)
        val rotations = HashMap<HandJointId, Quat4>(4)
        joints[HandJointId.INDEX_PROXIMAL] = p + Vec3(-0.035f, 0.02f, 0f)
        joints[HandJointId.MIDDLE_PROXIMAL] = p + Vec3(-0.002f, 0.065f, 0f)
        joints[HandJointId.RING_PROXIMAL] = p + Vec3(0.012f, 0.02f, 0f)
        joints[HandJointId.LITTLE_PROXIMAL] = p + Vec3(0.035f, 0.02f, 0f)
        // 中指指根（中指/无名指指缝分叉处）：与四指指根齐平（y=0.02）
        joints[HandJointId.MIDDLE_METACARPAL] = p + Vec3(0f, 0.02f, 0f)
        joints[HandJointId.WRIST] = p + Vec3(0f, -0.07f, 0f)

        // ---- 双手模式（Unity 挂点）专用的解剖学关节 ----
        // 掌骨基部靠腕侧、掌指关节在指根线：这样 MiddleMetacarpal→MiddleKnuckle 的 56% 点落在掌心。
        joints[HandJointId.MIDDLE_METACARPAL_BASE] = p + Vec3(-0.002f, -0.020f, 0f)
        joints[HandJointId.MIDDLE_KNUCKLE] = p + Vec3(-0.002f, 0.020f, 0f)
        joints[HandJointId.LITTLE_METACARPAL] = p + Vec3(0.032f, -0.012f, 0f)
        // 拇指掌骨基部（靠腕/大鱼际起点）→ 拇指远端
        joints[HandJointId.THUMB_METACARPAL] = p + Vec3(-0.042f, -0.010f, 0f)
        joints[HandJointId.THUMB_DISTAL] = p + Vec3(-0.060f, 0.050f, 0f)

        // 指尖随 openness 在「贴近掌心」与「伸直」之间插值；中节/远端按指尖行程等比例分布，
        // 供双手模式的手指按钮（Unity `MdrBtn*`）挂点使用。
        fun tipYOf(openY: Float) = 0.025f + (openY - 0.025f) * openness
        fun midYOf(openY: Float) = 0.02f + (tipYOf(openY) - 0.02f) * 0.55f
        fun distalYOf(openY: Float) = 0.02f + (tipYOf(openY) - 0.02f) * 0.80f
        fun tip(proxX: Float, openY: Float): Vec3 =
            p + Vec3(proxX, tipYOf(openY), 0f)
        fun mid(proxX: Float, openY: Float): Vec3 =
            p + Vec3(proxX, midYOf(openY), 0f)
        fun distal(proxX: Float, openY: Float): Vec3 =
            p + Vec3(proxX, distalYOf(openY), 0f)
        joints[HandJointId.INDEX_MIDDLE] = mid(-0.035f, 0.10f)
        joints[HandJointId.INDEX_DISTAL] = distal(-0.035f, 0.10f)
        joints[HandJointId.INDEX_TIP] = tip(-0.035f, 0.10f)
        joints[HandJointId.MIDDLE_MIDDLE] = mid(-0.002f, 0.115f)
        joints[HandJointId.MIDDLE_DISTAL] = distal(-0.002f, 0.115f)
        joints[HandJointId.MIDDLE_TIP] = tip(-0.004f, 0.115f)
        joints[HandJointId.RING_MIDDLE] = mid(0.012f, 0.10f)
        joints[HandJointId.RING_DISTAL] = distal(0.012f, 0.10f)
        joints[HandJointId.RING_TIP] = tip(0.012f, 0.10f)
        joints[HandJointId.LITTLE_MIDDLE] = mid(0.035f, 0.085f)
        joints[HandJointId.LITTLE_DISTAL] = distal(0.035f, 0.085f)
        joints[HandJointId.LITTLE_TIP] = tip(0.035f, 0.085f)
        joints[HandJointId.THUMB_PROXIMAL] = p + Vec3(-0.051f, 0.020f, 0f)

        // 环锚点 = (中指指缝 + 中指指尖) / 2，沿法线外偏 1.5cm（与 PalmRingSlider.geometry 同源）
        val midRoot = joints[HandJointId.MIDDLE_PROXIMAL]!!
        val midTip = joints[HandJointId.MIDDLE_TIP]!!
        val anchorCenter = (midRoot + midTip) * 0.5f
        val center = anchorCenter + Vec3(0f, 0f, 0.015f)
        joints[HandJointId.THUMB_TIP] = center +
            Vec3(cos(angleRad) * 0.026f, sin(angleRad) * 0.026f, -zDist + zJitter())

        // ---- 双手模式需要的骨骼旋转（与真机同为「骨骼局部姿态」）----
        // 模拟手是平面手：掌心法线 +Z。约定骨骼局部 Y 指向手背侧（-Z），
        // 平面内 Z 轴沿「根→顶」方向；拇指按实测偏移落在掌侧（+Z）来定 Y 方向。
        val zw = Vec3(0f, 0f, 1f)
        fun frameOf(xAxis: Vec3, yAxis: Vec3, zAxis: Vec3) =
            quatFromBasis(xAxis, yAxis, zAxis)
        // 环：X 指小指侧、Y 指手背、Z 指指尖
        rotations[HandJointId.MIDDLE_METACARPAL_BASE] =
            frameOf(Vec3(1f, 0f, 0f), Vec3(0f, 0f, -1f), Vec3(0f, 1f, 0f))
        // 横滑条：Z 沿小指方向、Y 指手背
        val pinkyDir = (joints[HandJointId.LITTLE_PROXIMAL]!! -
            joints[HandJointId.LITTLE_METACARPAL]!!).normalized()
        val pinkyY = Vec3(0f, 0f, -1f)
        rotations[HandJointId.LITTLE_METACARPAL] =
            frameOf(pinkyY.cross(pinkyDir).normalized(), pinkyY, pinkyDir)
        // 竖滑条：X 指向掌内、Y 指向掌外（拇指骨骼相对手掌有旋转），Z 沿手向下 → 竖条落在大鱼际
        val thumbY = zw
        rotations[HandJointId.THUMB_METACARPAL] =
            frameOf(Vec3(1f, 0f, 0f), thumbY, Vec3(0f, -1f, 0f))

        return TrackedHand(joints, nowNs, rotations)
    }

    /** 模拟真机手部追踪的垂直方向抖动（米）：±1cm 高斯噪声 */
    private fun zJitter(): Float {
        // 近似高斯：三个均匀分布之和
        val r = (Math.random().toFloat() + Math.random().toFloat() + Math.random().toFloat()) / 3f
        return (r - 0.5f) * 2f * 0.01f
    }

    companion object {
        private const val TAG = "SimulatedHandSource"
        private const val LOOP_S = 26f
        private const val SPEED_RAD_S = 6f
    }
}
