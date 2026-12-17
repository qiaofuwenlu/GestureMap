package com.gesturemap.spatial.gesture

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 标识点手势定位（移植参考工程 `Mgr_LocateByGst`，2026-12-17 联机定案仅手势定位）。
 *
 * 规则与参考一致：
 * - 右手 `THUMB_TIP` = 标识点位置；
 * - 右手 `THUMB_TIP → INDEX_TIP` 压平 Y 后的水平方向 = 标识点朝向（绕 Y 的偏航，pitch/roll = 0）；
 *   **标识点局部 -Z（前方/正向，与地图基座和设备朝向同约定）指向食指方向**；
 * - 左手 `INDEX_TIP` 与右手 `THUMB_TIP` 距离 `< confirmDistM`（参考 0.03 m）→ 确认并结束；
 * - 超时 [timeoutNs]（参考 10 s）→ 结束并保留最后位姿；
 * - 方向长度过短（< [minDirLenM]）时沿用上一次有效朝向，避免抖动。
 *
 * 纯几何、零引擎依赖，输入坐标需与输出的标识点位姿处于同一坐标系
 * （页面负责把 Stage 关节坐标转成 content 局部坐标后再传入）。
 */
class MarkerLocator(
    private val timeoutNs: Long = 10_000_000_000L,
    private val confirmDistM: Float = 0.03f,
    private val minDirLenM: Float = 0.01f
) {
    data class Result(
        val active: Boolean,
        /** 本帧有效的标识点位置（内容局部坐标）；无右手有效输入时为 null（不更新场景）。 */
        val position: Vec3? = null,
        /** 本帧有效的标识点偏航角（度，绕 Y，局部 -Z 指向食指方向）。 */
        val yawDeg: Float? = null,
        val confirmed: Boolean = false,
        val timedOut: Boolean = false,
        val remainingSec: Int = 0
    )

    var active: Boolean = false
        private set

    private var startNs: Long = 0L
    private var lastYawDeg: Float? = null

    fun start(nowNs: Long) {
        active = true
        startNs = nowNs
        lastYawDeg = null
    }

    fun stop() {
        active = false
    }

    fun update(
        rightThumbTip: Vec3?,
        rightIndexTip: Vec3?,
        leftIndexTip: Vec3?,
        nowNs: Long
    ): Result {
        if (!active) return Result(active = false)
        val elapsedNs = nowNs - startNs
        if (elapsedNs >= timeoutNs) {
            active = false
            return Result(active = false, timedOut = true, remainingSec = 0)
        }
        val remainingSec =
            (((timeoutNs - elapsedNs) + 999_999_999L) / 1_000_000_000L).toInt().coerceIn(0, 10)

        var position: Vec3? = null
        var yaw: Float? = null
        if (rightThumbTip != null) {
            if (rightIndexTip != null) {
                val dx = rightIndexTip.x - rightThumbTip.x
                val dz = rightIndexTip.z - rightThumbTip.z
                val len = sqrt(dx * dx + dz * dz)
                if (len >= minDirLenM) {
                    // 标识点局部 -Z（前方/正向，与地图基座和设备朝向同约定）指向食指方向：
                    // quatFromEulerUnity(0, yaw, 0) 将 -Z 轴旋转为 (-sin yaw, 0, -cos yaw)，
                    // 令其等于 (dx, dz) 得 yaw = atan2(-dx, -dz)。（+Z 约定会令地图基座转到用户身后。）
                    lastYawDeg = Math.toDegrees(atan2(-dx.toDouble(), -dz.toDouble())).toFloat()
                }
            }
            val y = lastYawDeg
            if (y != null) {
                position = rightThumbTip
                yaw = y
            }
        }

        // 必须已有有效位置/朝向才算确认，否则左食指靠近会「确认完成」但标识点并未更新
        val confirmed = position != null && leftIndexTip != null &&
            distance(position, leftIndexTip) < confirmDistM
        if (confirmed) {
            active = false
            return Result(
                active = false,
                position = position,
                yawDeg = yaw,
                confirmed = true,
                remainingSec = remainingSec
            )
        }
        return Result(active = true, position = position, yawDeg = yaw, remainingSec = remainingSec)
    }

    companion object {
        fun distance(a: Vec3, b: Vec3): Float {
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dz = a.z - b.z
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
    }
}
