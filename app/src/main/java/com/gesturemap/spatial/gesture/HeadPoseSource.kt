package com.gesturemap.spatial.gesture

import android.os.SystemClock
import android.util.Log
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider

/**
 * 头显（HMD）6DoF 位姿数据源。
 *
 * ## 为什么不用相机锚点（2026-12-07 真机问题 2）
 * 原实现用 `AnchorComponent(AnchorTarget.createCameraTarget())` + `TransformComponent`
 * 读取头部位姿，但真机上 SDK 从不驱动该锚点的 Transform（日志恒为 `source=fallback`，
 * 位置为 0），于是「重置到用户面前」退化成默认坐标、「跟随」直接报「头部位姿未就绪」。
 *
 * 改用官方 [HMDTrackingProvider]：文档明确其位姿为**全局坐标系、单位米**
 * （PICO Spatial SDK 6.2.8 `HMDPose`：The HMD position and rotation in global
 * coordinate space, in meters）。
 *
 * ## 坐标系
 * 全局空间与手部关节（`HandJoint.position`）同一空间。调用方需再用恒等变换实体
 * （`ringRoot`）的 `convertPositionFrom` / `convertRotationFrom` 转到 SpatialView 局部空间。
 *
 * @see com.pico.spatial.tracking.hmd.HMDPose
 */
interface HeadPoseSource {
    /**
     * 最近一帧头显**全局**位姿；未就绪 / 不支持 / 无权限时返回 null。
     *
     * 位姿按 `(position, rotation)` 返回，单位米、全局坐标系。
     */
    fun latest(): Pair<Vec3, Quat4>?

    /**
     * 每帧调一次的看门狗。
     *
     * 与手部追踪同一类问题（见 [RealHandSource.watchdog]）：退出应用再打开时 provider 可能停在
     * `PENDING` 不再产出位姿，导致「双手合十只隐藏视频、窗体不出现」。这里在长时间拿不到位姿时
     * 重启 provider 自愈。
     *
     * @param nowMs `SystemClock.elapsedRealtime()`，与 [latest] 同一时钟
     */
    fun watchdog(nowMs: Long) = Unit

    fun start()
    fun stop()
    fun status(): String
}

/**
 * 真机 HMD 追踪。与 [RealHandSource] 同构（[DataProvider] 家族），
 * 但采用**每帧轮询** `latestData` 而不是注册监听器：
 * 头部位姿只在一帧开始时取一次，轮询语义最直接，也避免跨线程可见性问题。
 */
class RealHeadPoseSource : HeadPoseSource {

    private val provider = HMDTrackingProvider()

    @Volatile
    private var started = false

    /** 成功取到位姿的次数（每帧可能读取 1~2 次），用于日志确认 HMD 确实可用。 */
    private var reads: Long = 0
    private var lastLogMs: Long = 0

    /** 最近一次成功读到 HMD 位姿的时刻（看门狗判活）。 */
    @Volatile
    private var lastPoseAtMs: Long = 0

    /** 最近一次（重）启动的时刻与次数，用于重启冷却。 */
    private var lastStartMs: Long = 0
    private var restarts: Int = 0

    override fun latest(): Pair<Vec3, Quat4>? {
        if (!started) return null
        // 未授权 / 设备不支持 / 不在 Full Space 时没有有效数据
        if (provider.supportState != DataProvider.SupportState.SUPPORTED) return null
        val data = runCatching { provider.latestData }.getOrNull() ?: return null
        val pose = runCatching { data.hmdPose }.getOrNull() ?: return null
        val p = runCatching { pose.position }.getOrNull() ?: return null
        val q = runCatching { pose.rotation }.getOrNull() ?: return null
        val rawPos = Vec3(p.x, p.y, p.z)
        // provider 刚启动的首个 latestData 可能是 (0,0,0) 占位位姿，不能用于初始摆放/窗体定位
        if (!rawPos.x.isFinite() || !rawPos.y.isFinite() || !rawPos.z.isFinite() ||
            rawPos.length() < 0.2f
        ) {
            return null
        }
        reads++
        val now = SystemClock.elapsedRealtime()
        lastPoseAtMs = now
        if (now - lastLogMs > 5000) {
            lastLogMs = now
            // 纯增量诊断：确认 HMD 确实出帧（真机问题 2 的回归依据）
            Log.i(
                TAG,
                (
                    "hmd pos=(%.3f,%.3f,%.3f) reads=$reads state=${provider.state} " +
                        "restarts=$restarts"
                    ).format(rawPos.x, rawPos.y, rawPos.z)
            )
        }
        return rawPos to Quat4(q.x, q.y, q.z, q.w)
    }

    /**
     * 掉线自愈：超过 [STALL_RESTART_MS] 读不到位姿就停掉并重启 provider。
     *
     * 触发场景（2026-12-08 真机问题：关掉应用再打开，合十召唤不出窗体）：
     * 与手部 provider 相同——退出应用再进入时 provider 可能停在 `PENDING`（容器尚未恢复/上一次实例
     * 未正常 stop），此后 `latestData` 恒为 null；没有位姿时窗体只能留在远处。
     *
     * 这里先主动读一次再判活，避免「上层没调 latest」被误判为掉线。
     */
    override fun watchdog(nowMs: Long) {
        if (!started) return
        latest()
        if (nowMs - lastPoseAtMs < STALL_RESTART_MS) return
        if (nowMs - lastStartMs < RESTART_COOLDOWN_MS) return
        restarts++
        Log.w(
            TAG,
            "hmd frames stalled ${nowMs - lastPoseAtMs}ms " +
                "(support=${provider.supportState} state=${provider.state}) → restart provider #$restarts"
        )
        runCatching { provider.stop() }.onFailure { Log.e(TAG, "stop before restart failed", it) }
        startProvider()
    }

    override fun start() {
        started = true
        startProvider()
    }

    /** 实际调用 `provider.start()`；看门狗与首次启动共用，保证日志与时钟一致。 */
    private fun startProvider() {
        val result = runCatching { provider.start() }
            .onFailure { Log.e(TAG, "start failed", it) }
            .getOrNull()
        lastStartMs = SystemClock.elapsedRealtime()
        // 刚启动时先给一个宽限：位姿还没来不算掉线
        lastPoseAtMs = lastStartMs
        Log.i(
            TAG,
            "start=$result support=${provider.supportState} state=${provider.state} " +
                "restarts=$restarts"
        )
    }

    override fun stop() {
        if (!started) return
        runCatching { provider.stop() }
        started = false
        Log.i(TAG, "stopped, reads=$reads")
    }

    override fun status(): String =
        "support=${provider.supportState} state=${provider.state} reads=$reads " +
            "restarts=$restarts age=${SystemClock.elapsedRealtime() - lastPoseAtMs}ms"

    private companion object {
        private const val TAG = "RealHeadPoseSource"
        /** 超过这么久没有头显位姿就认为 provider 掉线（正常 60~90Hz）。 */
        private const val STALL_RESTART_MS = 2_500L
        /** 两次重启之间的最小间隔，避免反复重建拖慢主线程。 */
        private const val RESTART_COOLDOWN_MS = 3_000L
    }
}
