package com.gesturemap.spatial.mesh

import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 锚点枚举。
 * X 方向：MIN = 左，MAX = 右；Y 方向：MIN = 下，MAX = 上；CENTER = 中心。
 */
enum class Anchor { MIN, CENTER, MAX }

/**
 * 圆角弯曲矩形网格的完整可调参数。
 *
 * 依据交底书《一种基于动态3D网格模型实现空间中带圆角的弯曲矩形成像算法》实现，
 * 覆盖除「厚度模式」外的全部能力：缩进、百分比显示、UV、多屏全局比例控制。
 */
data class RoundedCurvedRectParams(
    // ---- 尺寸与曲率 ----
    /** 矩形长度（X 方向，弯曲后为弦长） */
    val xLength: Float = 2f,
    /** 矩形高度（Y 方向） */
    val yLength: Float = 1.2f,
    /** 圆角半径 */
    val radius: Float = 0.15f,
    /** 圆角分段数（每个 1/4 圆弧的段数） */
    val segRad: Int = 4,
    /** 中间直线段分段数 */
    val segX: Int = 8,
    /** 弯曲角度（度），0 表示平面，正/负表示正反方向弯曲 */
    val angCre: Float = 30f,

    // ---- 单独缩进（保持圆角不变，从四边分别向内收缩）----
    /**
     * X 正方向（右）缩进。弯曲态按「缩进角度（度）」等价换算为长度缩进，
     * 换算关系：长度 = 角度 / |angCre| × xLength；平面态（angCre≈0）直接视为长度。
     */
    val indentCXPst: Float = 0f,
    /** X 负方向（左）缩进，单位同上 */
    val indentCXNeg: Float = 0f,
    /** Y 正方向（上）缩进高度（长度单位） */
    val indentYPst: Float = 0f,
    /** Y 负方向（下）缩进高度（长度单位） */
    val indentYNeg: Float = 0f,

    // ---- 百分比显示（在缩进之后的几何上，从中心向两侧展开）----
    /**
     * 弧度（X）显示比例，[0,∞)。
     * <1：可见几何收缩到弧的中心子区间，露出黑底（黑边）。
     * >1：顶点夹取区间超出满尺寸而不生效，UV 只取贴图中心 1/curCRatio 区间并放大铺满可见网格
     *     （对齐 Unity `RectFilletPro`：`scXLength = xLength*(1-curCRatio)*0.5` 为负、角度条件失效，
     *      `curWholeUVX = uvXSegRpt / curCRatio`），用于裁掉片源自带黑边，UV 始终不越出 [0,1]。
     */
    val curCRatio: Float = 1f,
    /** 高度（Y）显示比例，[0,∞)，语义同 [curCRatio]。 */
    val curWRatio: Float = 1f,
    /** UV 是否跟随网格显示/缩进；false 时贴图固定（按满尺寸映射） */
    val ifUVScWithMesh: Boolean = true,

    // ---- 遮蔽（UV 中心缩放，几何完全不变）----
    /**
     * UV 采样范围（X）向贴图中心收缩的比例，(0,1]。
     * 1 = 完整贴图；<1 = 只取贴图中心 [0.5±0.5×scale] 子区间铺满网格，即画面中心放大。
     * 对应 Unity `RectFilletPro` 中心锚点的 `uvXSegRpt`（`ifUVScWithMesh=1` 时
     * `curWholeUVX = uvXSegRpt`，`u = 0.5 ± |x−L/2|/L × curWholeUVX`），
     * 用途是裁掉片源自带的黑边（Unity `EleViIm.onCullHorChg`）。
     *
     * 只在 [uvXSegRpt] = 1 时与 Unity 逐点等价（视频恒为此值）：收缩中心固定为贴图 0.5。
     */
    val uvCenterScaleX: Float = 1f,
    /** UV 采样范围（Y）向贴图中心收缩的比例，(0,1]，语义同 [uvCenterScaleX]。 */
    val uvCenterScaleY: Float = 1f,

    // ---- UV ----
    /** X 方向 UV 重复段数 */
    val uvXSegRpt: Float = 1f,
    /** Y 方向 UV 重复段数 */
    val uvYSegRpt: Float = 1f,
    /** X 方向 UV 锚点（左/中/右） */
    val uvXAnchor: Anchor = Anchor.CENTER,
    /** Y 方向 UV 锚点（下/中/上） */
    val uvYAnchor: Anchor = Anchor.CENTER,
    /** UV 横向翻转 */
    val uvXRvs: Boolean = false,
    /** UV 纵向翻转 */
    val uvYRvs: Boolean = false,
    /** UV 横竖布局切换（交换 u/v） */
    val uvSwapAxes: Boolean = false,

    // ---- 多屏全局比例控制 ----
    /** 是否使用全局比例（true 时百分比由 [RoundedCurvedRectGroupController] 统一驱动） */
    val ifUseGRatio: Boolean = false,
)

/** 网格生成结果 */
data class MeshData(
    val positions: List<Vector3>,
    val triangleIndices: List<Int>,
    val uv0: List<Vector2>
)

/**
 * 基于专利算法：动态生成带圆角的弯曲矩形 3D 网格。
 *
 * 处理管线（平面域统一处理，最后弯曲）：
 * 1. 生成满尺寸平面圆角矩形顶点；
 * 2. 缩进：四边分别向内位移（圆角整体平移，因此圆角半径保持不变）；
 * 3. 显示比例：在缩进后几何上按 [RoundedCurvedRectParams.curCRatio]/[curWRatio] 夹到中心子区间
 *    （Unity `RectFilletPro` 的 curCRatio/curWRatio 语义：只裁剪顶点，不改曲率）；
 * 4. 弯曲：弯曲半径恒定由 (xLength, angCre) 决定，缩进/百分比使顶点落在弧的子区间，
 *    因此弧自然变短；
 * 5. UV：支持跟随/不跟随 + 分段 + 锚点 + 翻转 + 横竖交换。跟随模式（ifUVScWithMesh=true）
 *    把整张贴图重新铺满当前显示子区间（等效 Unity `curWholeUVX = uvXSegRpt / curCRatio`），
 *    即画面沿该轴被压缩，子区间外露出黑底矩形条。
 * 6. 遮蔽（uvCenterScaleX/Y）：只收缩 UV 采样范围、几何不动，画面中心放大（Unity 中心锚点
 *    `u = 0.5 ± |x−L/2|/L × uvSegRpt`），用于裁掉片源黑边。
 */
object RoundedCurvedRectMesh {

    private const val DEG_TO_RAD = (Math.PI / 180.0).toFloat()
    private const val EPS = 1e-4f

    /**
     * 根据参数生成网格数据。
     */
    fun build(params: RoundedCurvedRectParams): MeshData {
        val L = params.xLength
        val H = params.yLength
        val r = params.radius.coerceAtMost(minOf(L, H) * 0.5f).coerceAtLeast(0f)
        val segRad = params.segRad.coerceAtLeast(1)
        val segX = params.segX.coerceAtLeast(1)
        val angCre = params.angCre

        val centerX = L - 2f * r
        val centerY = H - 2f * r

        // ---- 1. 满尺寸平面圆角矩形顶点（对称于原点）----
        val flat = ArrayList<Vector2>()
        val cornerStarts = floatArrayOf(90f, 180f, 270f, 0f)
        val cornerOffX = floatArrayOf(-centerX * 0.5f, -centerX * 0.5f, centerX * 0.5f, centerX * 0.5f)
        val cornerOffY = floatArrayOf(centerY * 0.5f, -centerY * 0.5f, -centerY * 0.5f, centerY * 0.5f)
        val radPerSeg = 90f / segRad
        for (c in 0 until 4) {
            for (i in 0..segRad) {
                val a = (cornerStarts[c] + i * radPerSeg) * DEG_TO_RAD
                flat.add(Vector2(cos(a) * r + cornerOffX[c], sin(a) * r + cornerOffY[c]))
            }
        }
        val topStart = flat.size
        if (segX > 1) {
            for (i in 1 until segX) {
                flat.add(Vector2(-centerX * 0.5f + i * (centerX / segX), H * 0.5f))
            }
            for (i in 1 until segX) {
                flat.add(Vector2(-centerX * 0.5f + i * (centerX / segX), -H * 0.5f))
            }
        }

        // 满尺寸快照，用于 ifUVScWithMesh = false 时的固定贴图
        val fullFlat = ArrayList(flat)

        // ---- 2. 缩进（顶点位移，保持圆角）----
        val lenNeg = angleToLength(params.indentCXNeg, angCre, L)
        val lenPst = angleToLength(params.indentCXPst, angCre, L)
        for (i in flat.indices) {
            val p = flat[i]
            var x = p.x
            var y = p.y
            if (x > 0f) x -= lenPst else if (x < 0f) x += lenNeg
            if (y > 0f) y -= params.indentYPst else if (y < 0f) y += params.indentYNeg
            flat[i] = Vector2(x, y)
        }

        // ---- 3. 显示比例（中心锚点裁剪，对应 Unity RectFilletPro 的 curCRatio/curWRatio）----
        // 只把满尺寸顶点夹到中心子区间：曲率仍由未改动的 xLength/angCre 决定，
        // 因此视频与黑底始终贴合同一段圆弧；子区间边界是直边，不保留圆角。
        // 不夹到 1：>1 时以下夹取区间超出满尺寸而自然失效，UV 改取贴图中心子区间（放大裁切）
        val cx = params.curCRatio.coerceAtLeast(0f)
        val cw = params.curWRatio.coerceAtLeast(0f)
        var xLo = Float.MAX_VALUE; var xHi = -Float.MAX_VALUE
        var yLo = Float.MAX_VALUE; var yHi = -Float.MAX_VALUE
        for (p in flat) {
            if (p.x < xLo) xLo = p.x
            if (p.x > xHi) xHi = p.x
            if (p.y < yLo) yLo = p.y
            if (p.y > yHi) yHi = p.y
        }
        val xMid = (xLo + xHi) * 0.5f
        val yMid = (yLo + yHi) * 0.5f
        val halfShowX = (xHi - xLo) * 0.5f * cx
        val halfShowY = (yHi - yLo) * 0.5f * cw
        for (i in flat.indices) {
            val p = flat[i]
            flat[i] = Vector2(
                p.x.coerceIn(xMid - halfShowX, xMid + halfShowX),
                p.y.coerceIn(yMid - halfShowY, yMid + halfShowY)
            )
        }

        // 显示范围（折叠后的实际范围）
        val showXLo = xMid - halfShowX
        val showXHi = xMid + halfShowX
        val showYLo = yMid - halfShowY
        val showYHi = yMid + halfShowY
        val showW = (showXHi - showXLo).coerceAtLeast(EPS)
        val showH = (showYHi - showYLo).coerceAtLeast(EPS)

        // ---- 4. 弯曲 ----
        val positions = bendFlat(flat, L, angCre)

        // ---- 5. UV ----
        val uv0 = ArrayList<Vector2>(flat.size)
        for (i in flat.indices) {
            val cur = flat[i]
            val full = fullFlat[i]
            // 基础归一化坐标 [0,1]
            val (bu, bv) = if (params.ifUVScWithMesh) {
                ((cur.x - showXLo) / showW) to ((cur.y - showYLo) / showH)
            } else {
                ((full.x + L * 0.5f) / L) to ((full.y + H * 0.5f) / H)
            }
            var u = bu * params.uvXSegRpt
            var v = bv * params.uvYSegRpt
            // 遮蔽：采样范围向贴图中心收缩（1=完整贴图，<1=中心放大），几何不受影响。
            // 放在分段之后、锚点/翻转之前，与 Unity 中心锚点公式同序（uvXSegRpt=1 时逐点等价）。
            if (params.uvCenterScaleX != 1f) {
                u = 0.5f + (u - 0.5f) * params.uvCenterScaleX
            }
            if (params.uvCenterScaleY != 1f) {
                v = 0.5f + (v - 0.5f) * params.uvCenterScaleY
            }
            // 锚点 MAX 等价于分段后镜像；翻转同样为镜像
            if (params.uvXAnchor == Anchor.MAX) u = params.uvXSegRpt - u
            if (params.uvYAnchor == Anchor.MAX) v = params.uvYSegRpt - v
            if (params.uvXRvs) u = params.uvXSegRpt - u
            if (params.uvYRvs) v = params.uvYSegRpt - v
            if (params.uvSwapAxes) {
                val t = u; u = v; v = t
            }
            uv0.add(Vector2(u, v))
        }

        // ---- 6. 三角形索引 ----
        val indices = buildIndices(segRad, segX, topStart)

        return MeshData(positions, indices, uv0)
    }

    /**
     * 将 X 缩进角度换算为等效长度缩进。
     * 弯曲为线性映射（顶点 X 跨度 → 弧角度），故长度 = 角度 / |angCre| × xLength。
     * 平面态（|angCre| 约等于 0）下直接视为长度。
     */
    private fun angleToLength(angleDeg: Float, angCre: Float, xLen: Float): Float {
        val a = abs(angCre)
        return if (a <= 0.5f) angleDeg else angleDeg / a * xLen
    }

    /**
     * 将平面顶点沿 Z 轴弯曲。
     * 弧长对应弦长 xLen，总弯曲角 angCre，弧关于 90° 对称分布。
     * 缩进/百分比已通过改变顶点 x 范围体现，此处仅按归一化 t 映射到弧上。
     */
    private fun bendFlat(flat: List<Vector2>, xLen: Float, angCreDeg: Float): List<Vector3> {
        if (abs(angCreDeg) <= 0.01f) {
            return flat.map { Vector3(it.x, it.y, 0f) }
        }
        val angCre = angCreDeg * DEG_TO_RAD
        val halfAng = angCre * 0.5f
        val radiusCre = (xLen * 0.5f) / sin(halfAng)
        val radLength = radiusCre * cos(halfAng)
        val startAngle = (Math.PI * 0.5).toFloat() - halfAng

        return flat.map { p ->
            val t = (xLen * 0.5f - p.x) / xLen
            val angle = startAngle + t * angCre
            val nx = cos(angle) * radiusCre
            val nz = sin(angle) * radiusCre - radLength
            Vector3(nx, p.y, nz)
        }
    }

    /** 生成三角形索引（顶点布局与满尺寸版本一致，缩进/折叠只改位置不改拓扑） */
    private fun buildIndices(segRad: Int, segX: Int, topStart: Int): List<Int> {
        val indices = ArrayList<Int>()

        // 左侧：角0(0..segRad) 与 角1(segRad+1..2*segRad+1)
        for (i in 0 until segRad) {
            val p00 = i
            val p01 = i + 1
            val p10 = 2 * segRad + 1 - i
            val p11 = 2 * segRad - i
            addQuad(indices, p00, p01, p10, p11)
        }

        // 右侧：角2(2*segRad+2..3*segRad+2) 与 角3(3*segRad+3..4*segRad+3)
        val c2Start = 2 * segRad + 2
        val c3Start = 3 * segRad + 3
        for (i in 0 until segRad) {
            val p00 = c2Start + i
            val p01 = c2Start + i + 1
            val p10 = c3Start + segRad - i
            val p11 = c3Start + segRad - i - 1
            addQuad(indices, p00, p01, p10, p11)
        }

        // 中间部分
        if (segX == 1) {
            val p00 = c3Start + segRad
            val p01 = 0
            val p10 = c2Start
            val p11 = 2 * segRad + 1
            addQuad(indices, p00, p01, p10, p11)
        } else {
            val midCount = segX - 1
            val botFirst = topStart + midCount
            // 第一个中间面
            addQuad(indices, topStart, 0, botFirst, 2 * segRad + 1)
            // 中间面
            for (i in 1 until midCount) {
                addQuad(indices, topStart + i, topStart + i - 1, botFirst + i, botFirst + i - 1)
            }
            // 最后一个中间面
            val topLast = topStart + midCount - 1
            val botLast = botFirst + midCount - 1
            addQuad(indices, c3Start + segRad, topLast, c2Start, botLast)
        }

        return indices
    }

    /** 向索引数组添加一个四边形（两个三角形）：p00,p01 为顶排；p10,p11 为底排 */
    private fun addQuad(indices: ArrayList<Int>, p00: Int, p01: Int, p10: Int, p11: Int) {
        indices.add(p00)
        indices.add(p10)
        indices.add(p11)
        indices.add(p00)
        indices.add(p11)
        indices.add(p01)
    }

    /** 计算网格的轴对齐包围盒 */
    fun computeBoundingBox(positions: List<Vector3>): Pair<Vector3, Vector3> {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (p in positions) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.z < minZ) minZ = p.z
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            if (p.z > maxZ) maxZ = p.z
        }
        val center = Vector3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val halfExtent = Vector3((maxX - minX) * 0.5f, (maxY - minY) * 0.5f, (maxZ - minZ) * 0.5f)
        return center to halfExtent
    }
}