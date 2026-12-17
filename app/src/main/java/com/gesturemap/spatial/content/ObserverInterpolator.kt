package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import kotlin.math.exp

/**
 * 观察者端主机快照平滑器（2026-12-17 遗留项补齐）。
 *
 * 主机 STATE 广播约 30Hz（33ms 一帧），直接套用会让观察者端「跟随」移动呈阶梯状。
 * 本平滑器每帧只对 `basePos/baseRot` 做指数逼近 + 四元数最短路径插值（约 18/s 收敛速度），
 * 其余字段始终直接使用最新快照值（缩放/城市/风格等不允许滞后）。
 * 位置跳变超过 [snapDistanceM]（复位、切换城市、重新定位标识点）时立即贴齐，不做长距离滑行。
 */
class ObserverInterpolator(
    private val smoothRate: Float = 18f,
    private val snapDistanceM: Float = 4f
) {
    private var target: MapSnapshot? = null
    private var curPos: Vec3? = null
    private var curRot: Quat4? = null

    fun reset() {
        target = null
        curPos = null
        curRot = null
    }

    /** 收到主机新快照：首次直接作为当前值，之后只更新目标值。 */
    fun push(snapshot: MapSnapshot) {
        target = snapshot
        if (curPos == null) {
            curPos = Vec3(snapshot.basePosX, snapshot.basePosY, snapshot.basePosZ)
            curRot = Quat4(
                snapshot.baseRotX, snapshot.baseRotY, snapshot.baseRotZ, snapshot.baseRotW
            ).normalized()
        }
    }

    /** 每帧调用：返回用于 applySnapshot 的平滑后快照；尚未收到快照时返回 null。 */
    fun step(dt: Float): MapSnapshot? {
        val t = target ?: return null
        val targetPos = Vec3(t.basePosX, t.basePosY, t.basePosZ)
        val targetRot = Quat4(t.baseRotX, t.baseRotY, t.baseRotZ, t.baseRotW).normalized()
        var p = curPos!!
        var r = curRot!!
        if ((targetPos - p).length() > snapDistanceM) {
            p = targetPos
            r = targetRot
        } else {
            val alpha = (1f - exp(-smoothRate * dt.coerceIn(0f, 0.25f))).coerceIn(0f, 1f)
            p = p + (targetPos - p) * alpha
            r = nlerpShortest(r, targetRot, alpha)
        }
        curPos = p
        curRot = r
        return t.copy(
            basePosX = p.x,
            basePosY = p.y,
            basePosZ = p.z,
            baseRotX = r.x,
            baseRotY = r.y,
            baseRotZ = r.z,
            baseRotW = r.w
        )
    }
}

/** 归一化四元数线性插值（走最短弧：点积为负时对目标取反）。 */
internal fun nlerpShortest(a: Quat4, b: Quat4, t: Float): Quat4 {
    val an = a.normalized()
    val bn = b.normalized()
    val dot = an.x * bn.x + an.y * bn.y + an.z * bn.z + an.w * bn.w
    val sign = if (dot < 0f) -1f else 1f
    return Quat4(
        an.x + (bn.x * sign - an.x) * t,
        an.y + (bn.y * sign - an.y) * t,
        an.z + (bn.z * sign - an.z) * t,
        an.w + (bn.w * sign - an.w) * t
    ).normalized()
}
