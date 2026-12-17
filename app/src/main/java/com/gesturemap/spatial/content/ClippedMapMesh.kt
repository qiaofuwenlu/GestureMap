package com.gesturemap.spatial.content

import android.content.Context
import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MaterialTextureSampler
import com.pico.spatial.core.ecs.resource.SamplerMagFilter
import com.pico.spatial.core.ecs.resource.SamplerMinFilter
import com.pico.spatial.core.ecs.resource.SamplerWrapMode
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 运行时视口裁剪地图网格（RawMesh 动态网格）。
 *
 * 数据来自 `assets/maps/lujiazui_mesh.bin`（tools/mapgen/bake_clip_mesh.py 烘焙）：
 * 地图本地坐标（米），左上原点地面纹理与色板合成在 `lujiazui_atlas.jpg`。
 *
 * 每帧若内容变换（摇杆平移 / 比例尺 / 内容旋转 / 地标聚焦）或视口形状（方形/圆形、显示范围）变化，
 * 就把所有三角形变换到 frame 本地空间的「固定视口」坐标并裁剪到视口内：
 * - 方形视口：|x| <= BASE_HALF_X*range，|z| <= BASE_HALF_Z*range；
 * - 圆形视口：半径 BASE_RADIUS*range（用 64 边凸多边形做 Sutherland–Hodgman 裁剪）。
 * 完全在视口内的三角形直接复用原始索引；跨越边界的三角形插值裁剪；完全在外的丢弃。
 */
class ClippedMapMesh(
    private val context: Context,
    private val binAsset: String = "maps/lujiazui_mesh.bin",
    private val atlasAsset: String = "maps/lujiazui_atlas.png",
    private val debugName: String = "ClippedMapMesh"
) {

    private companion object {
        const val TAG = "ClippedMap"
        const val HEADER_MAGIC = 0x31434D47 // "GMC1" little-endian
        const val FLOATS_PER_VERTEX = 9 // pos(3) + normal(3) + uv(2) + color(4 bytes packed as 1 float slot)
        const val VERTEX_STRIDE = FLOATS_PER_VERTEX * 4
        const val MAX_EXTRA_VERTS = 20000
        const val MAX_EXTRA_TRIS = 16000
        const val CIRCLE_SEGMENTS = 64
        const val MAX_POLY = CIRCLE_SEGMENTS + 8

        /** 各城市单个烘焙瓦片尺寸（±1142.2m × ±1105.4m；3×3 瓦片时由每个瓦片顶点自动计算范围）。 */
        const val REAL_HALF_X = 1142.2f
        const val REAL_HALF_Z = 1105.4f

        /** 白色顶点色（RGBA8 全 255 = 位模式 0xFFFFFFFF），用于显式 COLOR 属性。 */
        val WHITE_COLOR_BITS: Float = Float.fromBits(-1)
    }

    var entity: Entity? = null
        private set

    private var meshResource: MeshResource? = null
    private var modelComponent: ModelComponent? = null
    private var material: PhysicallyBasedMaterial? = null
    private var srcVertexCount = 0
    private var srcIndexCount = 0
    private var srcTriCount = 0

    /** 本瓦片烘焙范围的 XZ 中心与外接半径（城市本地米，由顶点自动计算；用于离开视口时快速跳过）。 */
    private var tileCenterX = 0f
    private var tileCenterZ = 0f
    private var tileBoundR = 1590f

    /** 原始数据（内容本地坐标）。 */
    private var srcAttr = FloatArray(0) // 8 floats per vertex
    private var srcIdx = IntArray(0)

    /** 输出顶点属性（先放原始顶点的变换结果，再依次追加裁剪新增顶点）。 */
    private var vmax = 0
    private var imax = 0
    private var outAttr = FloatArray(0)
    /** UNSIGNED_INT 索引：部分城市（如深圳福田）顶点数超过 65535，统一用 32 位索引。 */
    private var outIdx = IntArray(0)
    private var lastIdxCount = 0

    /** 裁剪多边形临时缓冲（ping-pong）。 */
    private val aAttr = FloatArray(MAX_POLY * FLOATS_PER_VERTEX)
    private val bAttr = FloatArray(MAX_POLY * FLOATS_PER_VERTEX)

    /** 裁剪平面：nx*x + nz*z + d >= 0 为内侧。方形 4 个 / 圆形 64 个。 */
    private val planeNx = FloatArray(CIRCLE_SEGMENTS)
    private val planeNz = FloatArray(CIRCLE_SEGMENTS)
    private val planeD = FloatArray(CIRCLE_SEGMENTS)
    private var planeCount = 0

    /** 统计（日志用）。 */
    var lastKeptTris = 0
        private set
    var lastClippedTris = 0
        private set
    var lastDroppedTris = 0
        private set
    var lastUpdateMs = 0f
        private set
    private var lastLogMs = 0L
    private var updateCount = 0

    /** 上一次应用的裁剪参数签名（用于判断是否需要重建）。 */
    private var sigZoom = Float.NaN
    private var sigYaw = Float.NaN
    private var sigPanX = Float.NaN
    private var sigPanZ = Float.NaN
    private var sigRange = Float.NaN
    private var sigCircle = false
    private var sigRegion: RegionOption? = null
    private var sigRenderStyle: RenderStyle? = null

    /**
     * 参数变化并完成一次重建上传后，下一帧用相同参数再重建上传的次数。
     * RawMesh 动态缓冲的单次上传可能未被渲染线程及时拾取（新建瓦片、切换方形/圆形、
     * 单步修改参数时会表现为必须再做一次操作才刷新）；补一帧同参数上传即可稳定生效。
     */
    private var settleRebuilds = 0

    /** 加载资源并创建动态 RawMesh 实体（需在主线程调用）。 */
    fun create(): Entity? {
        val bytes = context.assets.open(binAsset).use { it.readBytes() }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        require(magic == HEADER_MAGIC) { "bad mesh magic: $magic" }
        srcVertexCount = bb.int
        srcIndexCount = bb.int
        srcTriCount = bb.int

        srcAttr = FloatArray(srcVertexCount * FLOATS_PER_VERTEX)
        srcIdx = IntArray(srcIndexCount)

        // 输入文件布局：pos f32[3V], normal f32[3V], uv f32[2V], indices u32[I] → 交错成 outAttr 布局
        val posOff = bb.position()
        val nrmOff = posOff + srcVertexCount * 12
        val uvOff = nrmOff + srcVertexCount * 12
        val idxOff = uvOff + srcVertexCount * 8
        for (i in 0 until srcVertexCount) {
            val o = i * FLOATS_PER_VERTEX
            val p = posOff + i * 12
            val n = nrmOff + i * 12
            val t = uvOff + i * 8
            // 暂存到 srcAttr（复用交错布局）
            srcAttr[o + 0] = bb.getFloat(p)
            srcAttr[o + 1] = bb.getFloat(p + 4)
            srcAttr[o + 2] = bb.getFloat(p + 8)
            srcAttr[o + 3] = bb.getFloat(n)
            srcAttr[o + 4] = bb.getFloat(n + 4)
            srcAttr[o + 5] = bb.getFloat(n + 8)
            srcAttr[o + 6] = bb.getFloat(t)
            srcAttr[o + 7] = bb.getFloat(t + 4)
        }
        for (i in 0 until srcIndexCount) {
            srcIdx[i] = bb.getInt(idxOff + i * 4)
        }

        // 自动计算本瓦片烘焙范围（支持 3×3 城市瓦片：每个瓦片顶点位于城市中心局部坐标下的不同偏移）
        if (srcVertexCount > 0) {
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY
            var maxZ = Float.NEGATIVE_INFINITY
            var k = 0
            while (k < srcVertexCount) {
                val o = k * FLOATS_PER_VERTEX
                val x = srcAttr[o]
                val z = srcAttr[o + 2]
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (z < minZ) minZ = z
                if (z > maxZ) maxZ = z
                k++
            }
            tileCenterX = (minX + maxX) * 0.5f
            tileCenterZ = (minZ + maxZ) * 0.5f
            val hx = (maxX - minX) * 0.5f
            val hz = (maxZ - minZ) * 0.5f
            tileBoundR = sqrt(hx * hx + hz * hz) + 16f
        }

        vmax = srcVertexCount + MAX_EXTRA_VERTS
        imax = (srcTriCount + MAX_EXTRA_TRIS) * 3
        outAttr = FloatArray(vmax * FLOATS_PER_VERTEX)
        outIdx = IntArray(imax)

        Log.i(
            TAG,
            "$debugName baked mesh loaded: V=$srcVertexCount I=$srcIndexCount T=$srcTriCount " +
                "capacity V=$vmax I=$imax stride=$VERTEX_STRIDE"
        )

        val atlas = TextureResource.load(atlasAsset, LoadType.FROM_ASSETS)
        // 关键：默认 MaterialTextureSampler.minFilter 是 LINEAR_MIPMAP_LINEAR（三线性），
        // 而 assets 贴图没有可用的 mip 链 → 远处采样到未初始化的 mip 层会出现彩虹/杂乱色。
        // 关闭 mipmap（LINEAR），并 CLAMP，避免图集边缘串色。
        val sampler = MaterialTextureSampler().apply {
            minFilter = SamplerMinFilter.LINEAR
            magFilter = SamplerMagFilter.LINEAR
            sWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
            tWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
        }
        val mat = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
            setCullingMode(MaterialCullingMode.NONE)
            setBaseColorTextureParameter(MaterialTextureParameter(atlas, sampler))
            applyRenderStyleToMaterial(this, RenderStyle.CLASSIC)
        }
        material = mat

        val descriptor = RawMeshDescriptorBuilder().use { builder ->
            builder
                .streamLayout(RawMeshStreamLayout(bufferSlot = 0, stride = VERTEX_STRIDE))
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.POSITION,
                        MeshVertexAttributeType.FLOAT3,
                        recordByteOffset = 0
                    )
                )
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.NORMAL,
                        MeshVertexAttributeType.FLOAT3,
                        recordByteOffset = 12
                    )
                )
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.COLOR,
                        MeshVertexAttributeType.UBYTE4,
                        isNormalized = true,
                        recordByteOffset = 32
                    )
                )
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.UV0,
                        MeshVertexAttributeType.FLOAT2,
                        recordByteOffset = 24
                    )
                )
                .vertexCount(vmax)
                .indexCount(imax)
                .indexType(MeshIndexSizeType.UNSIGNED_INT)
                .isDynamic(true)
                .boundingBox(
                    BoundingBox(
                        Vector3(0f, 900f, 0f),
                        Vector3(
                            MapState.BASE_HALF_X + 32f,
                            1800f,
                            MapState.BASE_HALF_Z + 32f
                        )
                    )
                )
                .addSubMesh(0, imax, 0, "map")
                .build()
        }

        val resource = descriptor.use { desc ->
            RawMesh.create(desc).use { rawMesh ->
                val okV = rawMesh.populateVertexBuffer(0) { buffer ->
                    // 初始全 0（首帧 update 会覆盖有效范围）
                    val fb = buffer.asFloatBuffer()
                    fb.position(0)
                    fb.put(FloatArray(vmax * FLOATS_PER_VERTEX))
                    true
                }
                val okI = rawMesh.populateIndicesBuffer { buffer ->
                    val ib = buffer.asIntBuffer()
                    ib.position(0)
                    ib.put(IntArray(imax))
                    true
                }
                Log.i(TAG, "$debugName RawMesh populate vertex=$okV index=$okI")
                MeshResource.createWithRawMesh(rawMesh, debugName)
            }
        }
        meshResource = resource
        // 初始签名 NaN → 首帧重建，并在下一帧自动补一次同参数上传（settleRebuilds），
        // 保证切换城市后立刻可见（不依赖后续摇杆改变参数）。

        val comp = ModelComponent(resource, mat)
        modelComponent = comp
        val e = Entity()
        e.components.set(comp)
        e.components.set(
            TransformComponent(Vector3(0f, 0f, 0f), Quat.identity(), Vector3(1f, 1f, 1f))
        )
        entity = e
        return e
    }

    /** 若裁剪参数变化则重建并上传网格；渲染风格变化只切材质不重建。返回本帧是否实际重建。 */
    fun updateIfChanged(st: MapState): Boolean {
        if (st.renderStyle != sigRenderStyle) {
            sigRenderStyle = st.renderStyle
            material?.let { applyRenderStyleToMaterial(it, st.renderStyle) }
        }
        val changed = !(st.zoom == sigZoom && st.contentYawDeg == sigYaw && st.panX == sigPanX &&
            st.panZ == sigPanZ && st.rangeFraction == sigRange && st.circle == sigCircle &&
            st.region == sigRegion)
        if (!changed && settleRebuilds <= 0) return false
        sigZoom = st.zoom
        sigYaw = st.contentYawDeg
        sigPanX = st.panX
        sigPanZ = st.panZ
        sigRange = st.rangeFraction
        sigCircle = st.circle
        sigRegion = st.region
        val ok = rebuild(st)
        if (!ok) {
            // 上传失败时让签名失效，下一帧自动重试，避免 GPU 缓冲停留在旧数据形成残影
            sigZoom = Float.NaN
            sigPanX = Float.NaN
            settleRebuilds = maxOf(settleRebuilds, 1)
        } else {
            // 参数变化后补一次同参数重建上传，避免单次上传未被渲染线程拾取（如主界面点圆形后
            // 需要退出窗口再推摇杆才生效）；连续拖动/推动时本来每帧重建，停止后再补一帧即收敛。
            settleRebuilds = if (changed) 1 else (settleRebuilds - 1).coerceAtLeast(0)
        }
        return ok
    }

    private fun rebuild(st: MapState): Boolean {
        val res = meshResource ?: return false
        val t0 = System.nanoTime()

        val range = st.rangeFraction
        val hx = MapState.BASE_HALF_X * range
        val hz = MapState.BASE_HALF_Z * range
        val radius = MapState.BASE_RADIUS * range
        val circle = st.circle

        // ---- 裁剪平面 ----
        if (circle) {
            planeCount = CIRCLE_SEGMENTS
            for (k in 0 until CIRCLE_SEGMENTS) {
                val a0 = (2.0 * Math.PI * k / CIRCLE_SEGMENTS).toFloat()
                val a1 = (2.0 * Math.PI * (k + 1) / CIRCLE_SEGMENTS).toFloat()
                val ax = cos(a0) * radius
                val az = sin(a0) * radius
                val bx = cos(a1) * radius
                val bz = sin(a1) * radius
                // CCW 多边形（x→z 的数学正方向与 3D 的 Y 旋转手性无关，这里只用 2D 判定）
                var nx = -(bz - az)
                var nz = (bx - ax)
                val len = sqrt(nx * nx + nz * nz).coerceAtLeast(1e-6f)
                nx /= len
                nz /= len
                planeNx[k] = nx
                planeNz[k] = nz
                planeD[k] = -(nx * ax + nz * az)
            }
        } else {
            planeCount = 4
            planeNx[0] = 1f; planeNz[0] = 0f; planeD[0] = hx
            planeNx[1] = -1f; planeNz[1] = 0f; planeD[1] = hx
            planeNx[2] = 0f; planeNz[2] = 1f; planeD[2] = hz
            planeNx[3] = 0f; planeNz[3] = -1f; planeD[3] = hz
        }

        // ---- 内容变换（与 applyMapTransform 的 content 部分一致）----
        val yawRad = Math.toRadians(st.contentYawDeg.toDouble()).toFloat()
        val cy = cos(yawRad)
        val sy = sin(yawRad)
        val zoom = st.zoom
        var tx = st.panX
        var tz = st.panZ
        if (st.region != RegionOption.ALL) {
            val lx = st.region.x
            val lz = -st.region.y
            // focus = -R(yaw)·(lm·zoom)
            tx -= zoom * (lx * cy + lz * sy)
            tz -= zoom * (-lx * sy + lz * cy)
        }

        // ---- 视口完全离开本瓦片烘焙范围：清空索引直接返回 ----
        // 瓦片中心在 frame 本地视口坐标 = t + zoom·R(yaw)·tileCenter，外接圆半径 = zoom * tileBoundR。
        val viewBoundR = if (circle) radius else sqrt(hx * hx + hz * hz)
        val tileVx = tx + zoom * (tileCenterX * cy + tileCenterZ * sy)
        val tileVz = tz + zoom * (-tileCenterX * sy + tileCenterZ * cy)
        val realBoundR = zoom * tileBoundR
        if (sqrt(tileVx * tileVx + tileVz * tileVz) > viewBoundR + realBoundR + 2f) {
            var okClear = true
            if (lastIdxCount > 0) {
                // 整段索引缓冲清零并完整上传，彻底避免旧索引残留渲染出底座之外的建筑残影
                java.util.Arrays.fill(outIdx, 0, imax, 0)
                okClear = res.updateRawMeshIndicesBuffer { buffer ->
                    buffer.position(0)
                    val ib = buffer.asIntBuffer()
                    ib.put(outIdx, 0, imax)
                    true
                }
                if (okClear) lastIdxCount = 0
            }
            lastKeptTris = 0
            lastClippedTris = 0
            lastDroppedTris = srcTriCount
            lastUpdateMs = (System.nanoTime() - t0) / 1_000_000f
            updateCount++
            return okClear
        }

        // ---- 变换所有输入顶点到视口坐标（写入 outAttr[0..V)）----
        val src = srcAttr
        val out = outAttr
        var i = 0
        while (i < srcVertexCount) {
            val o = i * FLOATS_PER_VERTEX
            val x = src[o]
            val y = src[o + 1]
            val z = src[o + 2]
            out[o] = tx + zoom * (x * cy + z * sy)
            out[o + 1] = zoom * y
            out[o + 2] = tz + zoom * (-x * sy + z * cy)
            val nx = src[o + 3]
            val ny = src[o + 4]
            val nz = src[o + 5]
            out[o + 3] = nx * cy + nz * sy
            out[o + 4] = ny
            out[o + 5] = -nx * sy + nz * cy
            out[o + 6] = src[o + 6]
            out[o + 7] = src[o + 7]
            out[o + 8] = WHITE_COLOR_BITS
            i++
        }

        // ---- 三角形分类与裁剪 ----
        var nVertsOut = srcVertexCount
        var nIdxOut = 0
        var kept = 0
        var clipped = 0
        var dropped = 0
        var maxOver = 0f
        val r2 = radius * radius
        val srcI = srcIdx
        var t = 0
        while (t < srcTriCount) {
            val i0 = srcI[t * 3]
            val i1 = srcI[t * 3 + 1]
            val i2 = srcI[t * 3 + 2]
            val o0 = i0 * FLOATS_PER_VERTEX
            val o1 = i1 * FLOATS_PER_VERTEX
            val o2 = i2 * FLOATS_PER_VERTEX
            val x0 = out[o0]; val z0 = out[o0 + 2]
            val x1 = out[o1]; val z1 = out[o1 + 2]
            val x2 = out[o2]; val z2 = out[o2 + 2]

            val in0 = inside(circle, x0, z0, hx, hz, r2)
            val in1 = inside(circle, x1, z1, hx, hz, r2)
            val in2 = inside(circle, x2, z2, hx, hz, r2)

            if (in0 && in1 && in2) {
                if (nIdxOut + 3 > imax) {
                    dropped++
                    t++
                    continue
                }
                outIdx[nIdxOut++] = i0
                outIdx[nIdxOut++] = i1
                outIdx[nIdxOut++] = i2
                kept++
                t++
                continue
            }
            if (!in0 && !in1 && !in2) {
                // 三顶点都在外：包围盒/边距离快速排除
                val minX = minOf(x0, x1, x2); val maxX = maxOf(x0, x1, x2)
                val minZ = minOf(z0, z1, z2); val maxZ = maxOf(z0, z1, z2)
                val miss = if (!circle) {
                    maxX < -hx || minX > hx || maxZ < -hz || minZ > hz
                } else {
                    minX > radius || maxX < -radius || minZ > radius || maxZ < -radius ||
                        minDistToTriangle2(x0, z0, x1, z1, x2, z2) > r2
                }
                if (miss) {
                    dropped++
                    t++
                    continue
                }
            }

            // 跨越边界：Sutherland–Hodgman（带全部属性插值）
            var n = copyTriToPoly(out, o0, o1, o2)
            var srcBuf = aAttr
            var dstBuf = bAttr
            for (p in 0 until planeCount) {
                if (n == 0) break
                val nx = planeNx[p]
                val nz = planeNz[p]
                val d = planeD[p]
                var m = 0
                var a = 0
                while (a < n) {
                    val b = if (a + 1 < n) a + 1 else 0
                    val oa = a * FLOATS_PER_VERTEX
                    val ob = b * FLOATS_PER_VERTEX
                    val da = nx * srcBuf[oa] + nz * srcBuf[oa + 2] + d
                    val db = nx * srcBuf[ob] + nz * srcBuf[ob + 2] + d
                    val ina = da >= 0f
                    val inb = db >= 0f
                    if (ina) {
                        copyVertex(srcBuf, oa, dstBuf, m * FLOATS_PER_VERTEX)
                        m++
                    }
                    if (ina != inb) {
                        val denom = da - db
                        val tt = if (kotlin.math.abs(denom) > 1e-9f) da / denom else 0f
                        val od = m * FLOATS_PER_VERTEX
                        var k = 0
                        // 位置/法线/UV 线性插值；第 8 槽是顶点色（UByte4 白色 0xFFFFFFFF = 位模式 NaN），
                        // 不能对 NaN 做算术插值（会产生 0x7FC00000 变成蓝色半透明），直接写白色位模式。
                        while (k < 8) {
                            dstBuf[od + k] = srcBuf[oa + k] + (srcBuf[ob + k] - srcBuf[oa + k]) * tt
                            k++
                        }
                        dstBuf[od + 8] = WHITE_COLOR_BITS
                        m++
                    }
                    a++
                }
                val tmp = srcBuf
                srcBuf = dstBuf
                dstBuf = tmp
                n = m
            }

            if (n < 3) {
                dropped++
                t++
                continue
            }
            val triOut = n - 2
            if (nVertsOut + n > vmax || nIdxOut + triOut * 3 > imax) {
                dropped++
                t++
                continue
            }
            val baseIdx = nVertsOut
            for (k in 0 until n) {
                copyVertex(srcBuf, k * FLOATS_PER_VERTEX, out, (nVertsOut + k) * FLOATS_PER_VERTEX)
                val dst = (nVertsOut + k) * FLOATS_PER_VERTEX
                // 追加顶点同样强制写回显式白色顶点色
                out[dst + 8] = WHITE_COLOR_BITS
                // 诊断：追加顶点如仍越出夹取边界则记录最大越界量（日志可见，正常应 ≤ 0.01）
                val ax = out[dst]
                val az = out[dst + 2]
                val over = if (circle) sqrt(ax * ax + az * az) - radius
                else maxOf(kotlin.math.abs(ax) - hx, kotlin.math.abs(az) - hz)
                if (over > maxOver) maxOver = over
            }
            nVertsOut += n
            for (k in 1 until n - 1) {
                outIdx[nIdxOut++] = baseIdx
                outIdx[nIdxOut++] = baseIdx + k
                outIdx[nIdxOut++] = baseIdx + k + 1
            }
            clipped++
            t++
        }

        // ---- 上传（仅写有效区间；索引尾部清零避免残留三角）----
        val vertFloats = nVertsOut * FLOATS_PER_VERTEX
        val okV = res.updateRawMeshVertexBuffer(0) { buffer ->
            // 注意：asFloatBuffer() 生成的视图以 ByteBuffer 当前 position 为起点，
            // 必须先显式 position(0)，否则可能从非零偏移开始写入导致数据错位。
            buffer.position(0)
            val fb = buffer.asFloatBuffer()
            fb.put(out, 0, vertFloats)
            true
        }
        // 每帧完整上传整段索引缓冲（未用尾部清零）：杜绝共享内存中残留旧索引导致旧位置建筑残影。
        java.util.Arrays.fill(outIdx, nIdxOut, imax, 0)
        val okI = res.updateRawMeshIndicesBuffer { buffer ->
            buffer.position(0)
            val ib = buffer.asIntBuffer()
            ib.put(outIdx, 0, imax)
            true
        }
        if (okI) lastIdxCount = nIdxOut

        val ms = (System.nanoTime() - t0) / 1_000_000f
        lastUpdateMs = ms
        lastKeptTris = kept
        lastClippedTris = clipped
        lastDroppedTris = dropped
        updateCount++
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastLogMs >= 1000L) {
            lastLogMs = now
            val u = updateCount
            Log.i(
                TAG,
                "$debugName clip update okV=$okV okI=$okI ${"%.2f".format(ms)}ms verts=$nVertsOut idx=$nIdxOut " +
                    "kept=$kept clipped=$clipped dropped=$dropped maxOver=${"%.3f".format(maxOver)} " +
                    "shape=${if (circle) "circle" else "square"} " +
                    "range=${"%.2f".format(range)} zoom=${"%.2f".format(zoom)} yaw=${"%.0f".format(st.contentYawDeg)} " +
                    "style=${st.renderStyle}"
            )
        }
        return okV && okI
    }

    private fun inside(circle: Boolean, x: Float, z: Float, hx: Float, hz: Float, r2: Float): Boolean =
        if (circle) x * x + z * z <= r2 else (x <= hx && x >= -hx && z <= hz && z >= -hz)

    private fun copyVertex(from: FloatArray, fo: Int, to: FloatArray, to0: Int) {
        var k = 0
        while (k < FLOATS_PER_VERTEX) {
            to[to0 + k] = from[fo + k]
            k++
        }
    }

    private fun copyTriToPoly(out: FloatArray, o0: Int, o1: Int, o2: Int): Int {
        copyVertex(out, o0, aAttr, 0)
        copyVertex(out, o1, aAttr, FLOATS_PER_VERTEX)
        copyVertex(out, o2, aAttr, FLOATS_PER_VERTEX * 2)
        return 3
    }

    /** 原点到 2D 三角形的最小距离平方（三顶点均在圆外时用于快速排除）。 */
    private fun minDistToTriangle2(x0: Float, z0: Float, x1: Float, z1: Float, x2: Float, z2: Float): Float {
        // 原点在三角形内？
        val d1 = (x1 - x0) * (0f - z0) - (z1 - z0) * (0f - x0)
        val d2 = (x2 - x1) * (0f - z1) - (z2 - z1) * (0f - x1)
        val d3 = (x0 - x2) * (0f - z2) - (z0 - z2) * (0f - x2)
        val neg = d1 < 0f || d2 < 0f || d3 < 0f
        val pos = d1 > 0f || d2 > 0f || d3 > 0f
        if (!(neg && pos)) return 0f
        val a = distSqPointSeg2(0f, 0f, x0, z0, x1, z1)
        val b = distSqPointSeg2(0f, 0f, x1, z1, x2, z2)
        val c = distSqPointSeg2(0f, 0f, x2, z2, x0, z0)
        return minOf(a, minOf(b, c))
    }

    private fun distSqPointSeg2(px: Float, pz: Float, ax: Float, az: Float, bx: Float, bz: Float): Float {
        val abx = bx - ax
        val abz = bz - az
        val len2 = abx * abx + abz * abz
        val t = if (len2 > 1e-9f) (((px - ax) * abx + (pz - az) * abz) / len2).coerceIn(0f, 1f) else 0f
        val cx = ax + abx * t - px
        val cz = az + abz * t - pz
        return cx * cx + cz * cz
    }
}
