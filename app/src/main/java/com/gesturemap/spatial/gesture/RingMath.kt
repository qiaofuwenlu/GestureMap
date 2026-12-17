package com.gesturemap.spatial.gesture

import kotlin.math.sqrt

/** 纯 Kotlin 三维向量，便于在 JVM 单测里跑手势算法（不依赖 Android / PICO SDK）。 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec3) = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x
    )

    fun length(): Float = sqrt(x * x + y * y + z * z)

    /** 长度过小时返回零向量，调用方需判零。 */
    fun normalized(): Vec3 {
        val len = length()
        return if (len < 1e-6f) ZERO else Vec3(x / len, y / len, z / len)
    }

    fun isNearZero(eps: Float = 1e-5f) = length() < eps

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}

/** 四元数（x, y, z, w），与 PICO `Quat` 分量顺序一致。 */
data class Quat4(val x: Float, val y: Float, val z: Float, val w: Float) {
    fun normalized(): Quat4 {
        val len = sqrt(x * x + y * y + z * z + w * w)
        return if (len < 1e-6f) Quat4(0f, 0f, 0f, 1f)
        else Quat4(x / len, y / len, z / len, w / len)
    }

    /** 四元数乘法：this * o（先应用 o 再应用 this，与 Unity `q1 * q2` 一致）。 */
    operator fun times(o: Quat4) = Quat4(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z
    )

    /** 共轭（单位四元数下即逆旋转）。 */
    fun conjugate() = Quat4(-x, -y, -z, w)
}

/** 用四元数旋转向量（Rodrigues 等价形式，避免构造矩阵）。 */
fun rotate(q: Quat4, v: Vec3): Vec3 {
    val qv = Vec3(q.x, q.y, q.z)
    val t = qv.cross(v) * 2f
    return v + t * q.w + qv.cross(t)
}

/** 绕任意轴（单位向量）旋转 [deg] 度。 */
fun quatAxisAngle(axis: Vec3, deg: Float): Quat4 {
    val half = Math.toRadians(deg.toDouble() / 2.0)
    val s = kotlin.math.sin(half).toFloat()
    val c = kotlin.math.cos(half).toFloat()
    val a = axis.normalized()
    return Quat4(a.x * s, a.y * s, a.z * s, c)
}

/**
 * Unity `Quaternion.Euler(x,y,z)` 的等价实现。
 * Unity 内部为 Z-X-Y 顺序：先绕 Z、再绕 X、最后绕 Y，即 q = Ry * Rx * Rz。
 */
fun quatFromEulerUnity(xDeg: Float, yDeg: Float, zDeg: Float): Quat4 =
    quatAxisAngle(Vec3(0f, 1f, 0f), yDeg) *
        quatAxisAngle(Vec3(1f, 0f, 0f), xDeg) *
        quatAxisAngle(Vec3(0f, 0f, 1f), zDeg)

/**
 * [quatFromEulerUnity] 的逆：四元数 → Unity `EulerAngles(x,y,z)`（度）。
 *
 * 只在“关闭跟随时冻结当前世界位姿”使用；约定与 [quatFromEulerUnity] 同为 Z-X-Y 顺序。
 * `x` 用 asin 提取（范围 -90..90），与工程现有 rotX 量程一致。
 */
fun quatToEulerUnityDeg(q: Quat4): Vec3 {
    val n = q.normalized()
    val x = n.x
    val y = n.y
    val z = n.z
    val w = n.w
    val sinX = (2f * (w * x - y * z)).coerceIn(-1f, 1f)
    val ex = kotlin.math.asin(sinX.toDouble()).toFloat()
    val ey = kotlin.math.atan2(
        (2f * (w * y + x * z)).toDouble(),
        (1f - 2f * (x * x + y * y)).toDouble()
    ).toFloat()
    val ez = kotlin.math.atan2(
        (2f * (w * z + x * y)).toDouble(),
        (1f - 2f * (x * x + z * z)).toDouble()
    ).toFloat()
    val rad2deg = (180.0 / Math.PI).toFloat()
    return Vec3(ex * rad2deg, ey * rad2deg, ez * rad2deg)
}

/**
 * Stage（全局）坐标 → SpatialView 内容空间的局部坐标。
 *
 * 语义：`Entity.convertPositionFrom(p, null)` 中的 `null` 表示「从实体所在 SpatialContainer 的
 * 空间（Stage 全局空间）转换到实体局部空间」，不是「父空间」。当容器只有平移、且承载实体
 * 自身为恒等变换（本项目 ringRoot 即如此）时，转换结果就等于 `p - 容器原点`。
 *
 * 这个纯函数让坐标转换可以在没有设备、也不依赖模拟手源的情况下被单测钉住，
 * 运行时再用它和 SDK 的转换结果做交叉校验（见 VideoSpikePage 的 crossErr 日志）。
 */
fun localFromStage(globalStage: Vec3, containerOriginStage: Vec3): Vec3 =
    globalStage - containerOriginStage

/**
 * 由左手关节计算掌心平面的正交基向量（right / up / normal）。
 *
 * 推导（左手解剖学不变量）：
 * - `right = 小指 - 食指`（沿手掌宽度方向，指向小指侧）
 * - `up = 中指方向`（由指根指向指尖）
 * - `normal = right × up`（右手系，指向掌心外侧/正面）
 *
 * 所有「掌心朝向」的手势（四指环形滑动、食拇环形滑动等）必须复用此函数，
 * 保证朝向一致；若真机发现法线反向，统一通过调用方的 `flipNormal` 开关翻转。
 *
 * @return (right, up, normal) 三基向量，关节不全或尺寸异常时返回 null。
 */
fun palmBasis(hand: TrackedHand): Triple<Vec3, Vec3, Vec3>? {
    val index = hand.joint(HandJointId.INDEX_PROXIMAL) ?: return null
    val middle = hand.joint(HandJointId.MIDDLE_PROXIMAL) ?: return null
    val little = hand.joint(HandJointId.LITTLE_PROXIMAL) ?: return null
    val middleMeta = hand.joint(HandJointId.MIDDLE_METACARPAL) ?: return null

    // 关节有效性闸门：驱动丢帧时关节可能塌到原点或大幅抖动，直接放弃本帧
    val palmWidth = (index - little).length()
    val fingerLen = (middle - middleMeta).length()
    if (palmWidth < 0.03f || palmWidth > 0.14f) return null
    if (fingerLen < 0.02f || fingerLen > 0.16f) return null

    var right = (little - index).normalized()
    val upRaw = (middle - middleMeta).normalized()
    val up = (upRaw - right * upRaw.dot(right)).normalized()
    if (right.isNearZero() || up.isNearZero()) return null
    val normal = right.cross(up).normalized()

    return Triple(right, up, normal)
}

/** 四指指根的关节（掌缝线，即手掌横纹）。 */
private val FINGER_BASE_JOINTS = listOf(
    HandJointId.INDEX_PROXIMAL,
    HandJointId.MIDDLE_PROXIMAL,
    HandJointId.RING_PROXIMAL,
    HandJointId.LITTLE_PROXIMAL
)

/** 四指指尖的关节（指面远端）。 */
private val FINGER_TIP_JOINTS = listOf(
    HandJointId.INDEX_TIP,
    HandJointId.MIDDLE_TIP,
    HandJointId.RING_TIP,
    HandJointId.LITTLE_TIP
)

/** 单根手指「指根→指尖」长度的合理区间（米）。超出即判定骨点异常（丢帧塌到原点 / 跳变）。 */
private const val FINGER_LEN_MIN_M = 0.02f
private const val FINGER_LEN_MAX_M = 0.16f

/**
 * 由「四指指尖 + 四指指根掌缝」共 8 点拟合四指指面正交基（单手四指环专用）。
 *
 * ## 为什么换掉旧实现（2026-12-07 真机第七轮反馈）
 * 旧版取「四指各自指根→指尖方向的平均值」当 `up`，再**限制在离掌面 45° 以内**。
 * 但手指自然放松时指面本就相对掌面倾斜，45° 限幅把平面硬拉回掌面，
 * 于是环的指尖侧沉到手指背面，靠近指尖的一段按不到。
 *
 * ## 现在按用户描述构造平面
 * 平面同时经过**四指指尖连线**与**四指指根掌缝连线**：
 * - `baseDir`   = 小指指根 − 食指指根（横跨手掌，即手掌横纹方向）
 * - `fingerDir` = 四指指尖质心 − 四指指根质心（指面纵向）
 * - `normal`    = `fingerDir × baseDir`（再用 [palmBasis] 的掌外方向校正符号，兼容右手镜像）
 * - `right`     = `baseDir` 投影到该平面后归一化；`up = normal × right`
 *
 * 不再做倾角限幅：握拳时环由握拳门停用，不靠倾角兜底。
 *
 * 注意**不要**用「8 点到平面的距离」做闸门：真实手型掌指关节本身有拱起
 * （中指最高，可差 1~2cm），8 点本来就不共面，按残差筛会把手型正常的手全部拒掉。
 * 这里只做「骨点有效性」闸门（每根手指的指根→指尖长度在合理区间）。
 *
 * @return (right, up, normal)；任一关节缺失 / 指骨长度异常 / 两方向近平行时，
 *         回退到 [palmBasis]（与旧版退化行为一致）。
 */
fun fittedFingerPlane(hand: TrackedHand): Triple<Vec3, Vec3, Vec3>? {
    val palm = palmBasis(hand) ?: return null

    val bases = ArrayList<Vec3>(4)
    for (id in FINGER_BASE_JOINTS) bases += hand.joint(id) ?: return palm
    val tips = ArrayList<Vec3>(4)
    for (id in FINGER_TIP_JOINTS) tips += hand.joint(id) ?: return palm

    // 骨点有效性：任一手指长度异常（丢帧塌到原点 / 跳变）就放弃拟合
    for (i in 0 until 4) {
        val len = (tips[i] - bases[i]).length()
        if (len < FINGER_LEN_MIN_M || len > FINGER_LEN_MAX_M) return palm
    }

    val meanBase = (bases[0] + bases[1] + bases[2] + bases[3]) * 0.25f
    val meanTip = (tips[0] + tips[1] + tips[2] + tips[3]) * 0.25f
    val baseDir = bases[3] - bases[0]
    val fingerDir = meanTip - meanBase
    if (baseDir.length() < 0.03f || fingerDir.length() < 0.01f) return palm

    val normalRaw = fingerDir.cross(baseDir)
    if (normalRaw.length() < 1e-5f) return palm
    var normal = normalRaw.normalized()
    // 右手系一致性：normal 必须与掌外方向同侧（镜像手/骨骼约定异常时不翻面）
    if (normal.dot(palm.third) < 0f) normal = -normal

    val rightRaw = baseDir - normal * baseDir.dot(normal)
    if (rightRaw.isNearZero()) return palm
    val right = rightRaw.normalized()
    val up = normal.cross(right).normalized()
    if (up.isNearZero()) return palm

    return Triple(right, up, normal)
}

/**
 * 由正交基（局部 +X / +Y / +Z 分别对应 x/y/z 三个方向）构造旋转四元数。
 * 采用 Shepperd 分支算法，避免 trace 接近 -1 时的数值误差。
 * 前提：x × y = z（右手系），否则得到的是镜像旋转（行列式 -1，不是合法旋转矩阵）。
 */
fun quatFromBasis(x: Vec3, y: Vec3, z: Vec3): Quat4 {
    val m00 = x.x; val m01 = y.x; val m02 = z.x
    val m10 = x.y; val m11 = y.y; val m12 = z.y
    val m20 = x.z; val m21 = y.z; val m22 = z.z
    val trace = m00 + m11 + m22
    val q = when {
        trace > 0f -> {
            val s = sqrt(trace + 1.0f) * 2f
            Quat4((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
        }
        m00 > m11 && m00 > m22 -> {
            val s = sqrt(1.0f + m00 - m11 - m22) * 2f
            Quat4(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
        }
        m11 > m22 -> {
            val s = sqrt(1.0f + m11 - m00 - m22) * 2f
            Quat4((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
        }
        else -> {
            val s = sqrt(1.0f + m22 - m00 - m11) * 2f
            Quat4((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
        }
    }
    return q.normalized()
}
