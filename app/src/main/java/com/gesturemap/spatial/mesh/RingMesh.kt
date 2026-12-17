package com.gesturemap.spatial.mesh

import kotlin.math.cos
import kotlin.math.sin

/**
 * 极简三角网格数据（供环形滑条的环 / 高光弧 / 触点使用）。
 *
 * [uv0] 为平面 UV（u = 0.5 + x / (2*halfExtent)，v 同理），仅当调用方传入
 * `uvHalfExtent > 0` 时才会填充；不传时保持空数组，等价于原先的无 UV 行为。
 * 顶点位置与三角形索引语义不变。
 */
data class RingMeshData(
    val positions: FloatArray,
    val indices: IntArray,
    val uv0: FloatArray = FloatArray(0)
)

/** 圆环（可指定起始角与扫过角度）。局部平面为 X-Y，+Z 为法线。 */
fun ringMesh(
    outer: Float,
    inner: Float,
    segments: Int = 64,
    startRad: Float = 0f,
    sweepRad: Float = (Math.PI * 2).toFloat(),
    uvHalfExtent: Float = 0f
): RingMeshData {
    val seg = segments.coerceAtLeast(2)
    val positions = FloatArray((seg + 1) * 2 * 3)
    val indices = IntArray(seg * 6)
    var v = 0
    for (i in 0..seg) {
        val a = startRad + sweepRad * i / seg
        val c = cos(a); val s = sin(a)
        positions[v++] = c * outer; positions[v++] = s * outer; positions[v++] = 0f
        positions[v++] = c * inner; positions[v++] = s * inner; positions[v++] = 0f
    }
    var k = 0
    for (i in 0 until seg) {
        val a0 = i * 2; val b0 = i * 2 + 1; val a1 = (i + 1) * 2; val b1 = (i + 1) * 2 + 1
        indices[k++] = a0; indices[k++] = a1; indices[k++] = b0
        indices[k++] = b0; indices[k++] = a1; indices[k++] = b1
    }
    return RingMeshData(positions, indices, planarUv(positions, uvHalfExtent))
}

/**
 * 径向贴图映射的圆环：几何半径 [inner, outer] 映射到贴图径向 [texInner, texOuter]，
 * 角度保持不变（刻度位置不漂移）。
 *
 * 用途：Unity 参考工程把 scale/progerss 贴图铺在 9cm 盘面上（环半径 4.5cm），
 * 而本工程环半径固定 3cm；若直接按平面 UV 投影，贴图里 7% 宽的刻度带只剩亚像素。
 * 这里只改 UV、不改任何顶点位置，把刻度带按径向铺满现有环厚，尺寸与形变语义不变。
 */
fun texturedRingMesh(
    outer: Float,
    inner: Float,
    texInner: Float,
    texOuter: Float,
    segments: Int = 64
): RingMeshData {
    val seg = segments.coerceAtLeast(2)
    val positions = FloatArray((seg + 1) * 2 * 3)
    val indices = IntArray(seg * 6)
    var v = 0
    for (i in 0..seg) {
        val a = (Math.PI * 2).toFloat() * i / seg
        val c = cos(a); val s = sin(a)
        positions[v++] = c * outer; positions[v++] = s * outer; positions[v++] = 0f
        positions[v++] = c * inner; positions[v++] = s * inner; positions[v++] = 0f
    }
    var k = 0
    for (i in 0 until seg) {
        val a0 = i * 2; val b0 = i * 2 + 1; val a1 = (i + 1) * 2; val b1 = (i + 1) * 2 + 1
        indices[k++] = a0; indices[k++] = a1; indices[k++] = b0
        indices[k++] = b0; indices[k++] = a1; indices[k++] = b1
    }
    val count = positions.size / 3
    val uv = FloatArray(count * 2)
    for (i in 0 until count) {
        val x = positions[i * 3]
        val y = positions[i * 3 + 1]
        val r = kotlin.math.sqrt(x * x + y * y)
        // 顶点只落在内/外两条边上：内边取 texInner，外边取 texOuter
        val t = if (r >= outer - 1e-5f) texOuter else texInner
        val a = kotlin.math.atan2(y, x)
        uv[i * 2] = 0.5f + 0.5f * t * cos(a)
        uv[i * 2 + 1] = 0.5f + 0.5f * t * sin(a)
    }
    return RingMeshData(positions, indices, uv)
}

/** 实心圆点（触点高亮）。 */
fun discMesh(radius: Float, segments: Int = 24, uvHalfExtent: Float = 0f): RingMeshData {
    val seg = segments.coerceAtLeast(3)
    val positions = FloatArray((seg + 2) * 3)
    val indices = IntArray(seg * 3)
    positions[0] = 0f; positions[1] = 0f; positions[2] = 0f
    for (i in 0..seg) {
        val a = (Math.PI * 2).toFloat() * i / seg
        val idx = (i + 1) * 3
        positions[idx] = cos(a) * radius
        positions[idx + 1] = sin(a) * radius
        positions[idx + 2] = 0f
    }
    for (i in 0 until seg) {
        indices[i * 3] = 0
        indices[i * 3 + 1] = i + 1
        indices[i * 3 + 2] = i + 2
    }
    return RingMeshData(positions, indices, planarUv(positions, uvHalfExtent))
}

/**
 * 平面矩形（整张贴图铺满），局部 X-Y，+Z 为法线。
 *
 * 用途：Unity 左手 UI 的 `RingBG`（scale.png）、`Ring`（progerss.png）、
 * `Light`（scroll.png）、`Point`（round.png）都是「3~9cm 见方的矩形面 + 整张贴图」，
 * 不是环带网格；这里补一个最小矩形网格还原这种铺法。
 *
 * @param uvFlipY 贴图 V 轴是否翻转（Unity 纹理坐标原点在左下，部分贴图需要翻转才能正立）
 */
fun planeMesh(halfWidth: Float, halfHeight: Float, uvFlipY: Boolean = false): RingMeshData {
    val positions = floatArrayOf(
        -halfWidth, -halfHeight, 0f,
        halfWidth, -halfHeight, 0f,
        halfWidth, halfHeight, 0f,
        -halfWidth, halfHeight, 0f
    )
    val indices = intArrayOf(0, 1, 2, 0, 2, 3)
    val vBottom = if (uvFlipY) 1f else 0f
    val vTop = if (uvFlipY) 0f else 1f
    val uv = floatArrayOf(
        0f, vBottom,
        1f, vBottom,
        1f, vTop,
        0f, vTop
    )
    return RingMeshData(positions, indices, uv)
}

/**
 * 平面 UV：把 X-Y 平面按 [-halfExtent, halfExtent] 映射到 [0,1]²，
 * 与 Unity 里「整张贴图铺在环平面上」的映射一致。
 */
private fun planarUv(positions: FloatArray, halfExtent: Float): FloatArray {
    if (halfExtent <= 0f) return FloatArray(0)
    val count = positions.size / 3
    val uv = FloatArray(count * 2)
    for (i in 0 until count) {
        uv[i * 2] = 0.5f + positions[i * 3] / (2f * halfExtent)
        uv[i * 2 + 1] = 0.5f + positions[i * 3 + 1] / (2f * halfExtent)
    }
    return uv
}
