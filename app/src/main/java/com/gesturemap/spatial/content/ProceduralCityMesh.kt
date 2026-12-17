package com.gesturemap.spatial.content

import android.content.Context
import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MaterialTextureSampler
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.SamplerMagFilter
import com.pico.spatial.core.ecs.resource.SamplerMinFilter
import com.pico.spatial.core.ecs.resource.SamplerWrapMode
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 无限程序化城市网格（RawMesh 动态网格）。
 *
 * 陆家嘴烘焙地图只有 2284m × 2211m；推离该区域后，本网格在 frame 本地视口坐标内
 * 按世界坐标程序化生成「永续」的街区与建筑，再裁剪到底座视口（方形 / 圆形），
 * 因此摇杆推到任何方向、任何距离都会出现新的模型，地图不再有边界。
 *
 * 世界约定与 [MapState] / [ClippedMapMesh] 一致：X=东，Z=-北，单位地图本地米。
 * 陆家嘴真实区域 `[-1142.2, 1142.2] × [-1105.4, 1105.4]` 由烘焙地图独占渲染，
 * 程序化城市只生成其外部的部分（地面矩形做「减去真实区域」拆分，建筑跳过与真实区域相交的）。
 *
 * 街区模型：200m 网格，每格 28m 道路（格子铺沥青、内缩 14m 的 172m 地块铺人行道/公园/广场），
 * 地块 2×2 分 4 个地块位，按哈希确定性生成 0~4 栋建筑（高度 12~320m，偶尔出现 260~420m 地标塔楼）。
 * 同一世界坐标永远生成相同建筑（无需缓存）；参数不变时不重建。
 *
 * 与 ClippedMapMesh 相同的 RawMesh 约束（真机踩坑）：
 * - stride 36，POSITION@0 / NORMAL@12 / UV0@24 / COLOR@32（UBYTE4 normalized 白，必须显式声明）；
 * - 顶点数组 vmax≤64980（USHORT 索引）、索引数组独立容量 imax；
 * - 传 buffer 前先 position(0)；sampler 关闭 mipmap 并 CLAMP_TO_EDGE；
 * - 动态网格 boundingBox 覆盖视口范围与最高建筑（zoom 最大 2.5 时高度）。
 *
 * 图集由 tools/mapgen/make_city_atlas.py 生成：city_atlas.png（1024×512，8 列 × 4 行）。
 */
private data class ProcCityParams(
    val zoom: Float,
    val yawDeg: Float,
    val panX: Float,
    val panZ: Float,
    val rangeFraction: Float,
    val circle: Boolean,
    val region: RegionOption
)

class ProceduralCityMesh(private val context: Context) {

    private companion object {
        const val TAG = "ProcCity"

        const val FLOATS_PER_VERTEX = 9
        const val VERTEX_STRIDE = FLOATS_PER_VERTEX * 4
        const val VMAX = 64980
        const val IMAX = 160000

        /** 无限城市的固定世界网格（地图本地米）。 */
        const val BLOCK = 200f
        const val ROAD_HALF = 14f
        const val HALF_BLOCK = BLOCK * 0.5f
        const val BLOCK_DIAG = 0.7072f * BLOCK

        /**
         * 3×3 烘焙城市瓦片的完整真实范围（中心瓦片 + 周边 8 瓦片）：
         * 单瓦片 ±1142.2m × ±1105.4m，3×3 合并 ±3426.6m × ±3316.2m；
         * 程序化城市只在这块完整真实区域之外生成。
         */
        const val REAL_HALF_X = 3426.6f
        const val REAL_HALF_Z = 3316.2f

        /** 程序地面/地块/建筑基准高度（地图本地米；与真实地图区域不重叠，不会 z-fight）。 */
        const val GROUND_Y = 0.05f
        const val PAD_Y = 0.55f
        const val ROAD_GAP = 6f

        /**
         * 烘焙城市与程序化城市的过渡带（地图本地米）：
         * - 0..GREEN_BELT_M：贴邻真实城市的绿化缓冲带，只生成低层建筑（14~32m）；
         * - GREEN_BELT_M..TRANSITION_FULL_M：建筑高度从 0.30 平滑增长到 1.0；
         * - ≥ TRANSITION_FULL_M：恢复正常高度与地标塔楼。
         */
        const val GREEN_BELT_M = 220f
        const val TRANSITION_FULL_M = 420f
        const val EDGE_MIN_SCALE = 0.30f

        const val CIRCLE_SEGMENTS = 64
        const val MAX_POLY = 80
        const val UV_COLS = 8
        const val UV_ROWS = 4

        // 图集行（与 make_city_atlas.py 一致）
        const val ROW_GROUND = 0
        const val ROW_FACADE_A = 1
        const val ROW_FACADE_B = 2
        const val ROW_ROOF = 3

        // 地面格
        const val GROUND_ASPHALT = 0
        const val GROUND_SIDEWALK = 1
        const val GROUND_PARK = 2
        const val GROUND_PLAZA = 3
        const val GROUND_RESIDENTIAL = 4
        const val GROUND_MODERN = 5
        const val GROUND_PARK2 = 6
        const val GROUND_ASPHALT2 = 7

        /** 白色顶点色（RGBA 全 1，位模式 0xFFFFFFFF）。 */
        val WHITE_COLOR_BITS: Float = Float.fromBits(-1)
    }

    var entity: Entity? = null
        private set

    private var meshResource: MeshResource? = null
    private var modelComponent: ModelComponent? = null
    private var material: PhysicallyBasedMaterial? = null

    /** 输出缓冲（顶点交错属性 + 索引）。 */
    private val outAttr = FloatArray(VMAX * FLOATS_PER_VERTEX)
    private val outIdx = ShortArray(IMAX)
    private var vCount = 0
    private var iCount = 0
    private var lastIdxCount = 0

    /** 单四边形 + 裁剪临时缓冲。 */
    private val quadAttr = FloatArray(4 * FLOATS_PER_VERTEX)
    private val aAttr = FloatArray(MAX_POLY * FLOATS_PER_VERTEX)
    private val bAttr = FloatArray(MAX_POLY * FLOATS_PER_VERTEX)

    /** 视口裁剪平面：nx*x + nz*z + d >= 0 为内侧。 */
    private val planeNx = FloatArray(CIRCLE_SEGMENTS)
    private val planeNz = FloatArray(CIRCLE_SEGMENTS)
    private val planeD = FloatArray(CIRCLE_SEGMENTS)
    private var planeCount = 0

    // 每帧重建时的变换参数（避免在热循环里重复读取 MapState）
    private var curTx = 0f
    private var curTz = 0f
    private var curZoom = 1f
    private var curCy = 1f
    private var curSy = 0f
    private var curHx = 0f
    private var curHz = 0f
    private var curRadius = 1f
    private var curR2 = 1f
    private var curCircle = false

    private var sigRenderStyle: RenderStyle? = null

    /**
     * 后台预生成（防止移动时主线程卡顿）：
     * 主线程只记录最新参数并上传已经算好的结果；独立的单线程 worker + 独立生成实例在后台
     * 按最新视野参数计算周边街区网格，算完通过 [workerLock] 交接给主线程。
     */
    private val workerLock = Object()
    @Volatile private var desiredParams: ProcCityParams? = null
    private var lastSubmittedParams: ProcCityParams? = null
    private var workerStarted = false
    @Volatile private var readyWorker: ProceduralCityMesh? = null
    @Volatile private var readyParams: ProcCityParams? = null
    private var lastComputeMs = 0f

    /** 上传失败时保留本地缓冲，下一帧直接重试上传（不重新请求后台计算）。 */
    private var pendingUpload = false

    /** 成功后下一帧是否再补传一次同数据（避免单次 RawMesh 上传未被渲染线程及时拾取）。 */
    private var confirmUpload = false

    // 统计
    private var lastBlocks = 0
    private var lastBuildings = 0
    private var lastFaces = 0
    private var lastOverflow = 0
    private var lastUpdateMs = 0f
    private var lastLogMs = 0L
    private var updateCount = 0

    /** 加载程序化图集并创建动态 RawMesh 实体（需在主线程调用）。 */
    fun create(): Entity? {
        val atlas = TextureResource.load("maps/city_atlas.png", LoadType.FROM_ASSETS)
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
                .vertexCount(VMAX)
                .indexCount(IMAX)
                .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                .isDynamic(true)
                .boundingBox(
                    BoundingBox(
                        Vector3(0f, 1100f, 0f),
                        Vector3(
                            MapState.BASE_HALF_X + 64f,
                            2600f,
                            MapState.BASE_HALF_Z + 64f
                        )
                    )
                )
                .addSubMesh(0, IMAX, 0, "proc-city")
                .build()
        }

        val resource = descriptor.use { desc ->
            RawMesh.create(desc).use { rawMesh ->
                val okV = rawMesh.populateVertexBuffer(0) { buffer ->
                    val fb = buffer.asFloatBuffer()
                    fb.position(0)
                    fb.put(FloatArray(VMAX * FLOATS_PER_VERTEX))
                    true
                }
                val okI = rawMesh.populateIndicesBuffer { buffer ->
                    val sb = buffer.asShortBuffer()
                    sb.position(0)
                    sb.put(ShortArray(IMAX))
                    true
                }
                Log.i(TAG, "RawMesh populate vertex=$okV index=$okI")
                MeshResource.createWithRawMesh(rawMesh, "ProceduralCityMesh")
            }
        }
        meshResource = resource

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

    /**
     * 每帧调用：参数变化时把最新视野参数交给后台线程预生成；主线程只负责把已算好的
     * 网格结果上传到 RawMesh。返回本帧是否实际上传了新网格。
     */
    fun updateIfChanged(st: MapState): Boolean {
        if (st.renderStyle != sigRenderStyle) {
            sigRenderStyle = st.renderStyle
            material?.let { applyRenderStyleToMaterial(it, st.renderStyle) }
        }
        if (pendingUpload) {
            val res = meshResource ?: return false
            val ok = uploadAndLog(res)
            if (!ok) return false
            if (confirmUpload) {
                pendingUpload = false
                confirmUpload = false
            } else {
                confirmUpload = true
                pendingUpload = true
            }
            return true
        }
        val params = ProcCityParams(
            zoom = st.zoom,
            yawDeg = st.contentYawDeg,
            panX = st.panX,
            panZ = st.panZ,
            rangeFraction = st.rangeFraction,
            circle = st.circle,
            region = st.region
        )
        if (params != lastSubmittedParams) {
            lastSubmittedParams = params
            startWorkerIfNeeded()
            synchronized(workerLock) {
                desiredParams = params
                workerLock.notifyAll()
            }
        }
        return drainWorkerResult()
    }

    private fun startWorkerIfNeeded() {
        if (workerStarted) return
        workerStarted = true
        val worker = ProceduralCityMesh(context)
        Thread({
            var lastComputed: ProcCityParams? = null
            while (true) {
                var next: ProcCityParams? = null
                synchronized(workerLock) {
                    // 等待新参数，且保证上一个结果已被主线程拷走后再计算（否则会与主线程拷贝竞争同一缓冲）
                    while (next == null) {
                        val d = desiredParams
                        if (d != null && d != lastComputed && readyWorker == null) {
                            next = d
                            lastComputed = d
                        } else {
                            workerLock.wait()
                        }
                    }
                }
                val p = next!!
                worker.computeInto(p)
                synchronized(workerLock) {
                    readyWorker = worker
                    readyParams = p
                    workerLock.notifyAll()
                }
            }
        }, "ProcCityGen").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    /** 主线程消费后台算好的网格：拷贝到本实例缓冲并上传 RawMesh。 */
    private fun drainWorkerResult(): Boolean {
        val w: ProceduralCityMesh
        synchronized(workerLock) {
            val rw = readyWorker ?: return false
            w = rw
            val nv = w.vCount
            val ni = w.iCount
            if (nv > VMAX || ni > IMAX) {
                readyWorker = null
                readyParams = null
                workerLock.notifyAll()
                Log.w(TAG, "worker result overflow v=$nv i=$ni, discarded")
                return false
            }
            System.arraycopy(w.outAttr, 0, outAttr, 0, nv * FLOATS_PER_VERTEX)
            System.arraycopy(w.outIdx, 0, outIdx, 0, ni)
            vCount = nv
            iCount = ni
            lastBlocks = w.lastBlocks
            lastBuildings = w.lastBuildings
            lastFaces = w.lastFaces
            lastOverflow = w.lastOverflow
            lastComputeMs = w.lastComputeMs
            readyWorker = null
            readyParams = null
            workerLock.notifyAll()
        }
        val res = meshResource ?: return false
        val ok = uploadAndLog(res)
        if (ok) {
            // 新结果上传成功后，下一帧再补传一次同数据，确保渲染线程拾取（形状/停止移动等单次更新）。
            pendingUpload = true
            confirmUpload = true
        }
        return ok
    }

    private fun uploadAndLog(res: MeshResource): Boolean {
        val t0 = System.nanoTime()
        val ok = upload(res)
        val uploadMs = (System.nanoTime() - t0) / 1_000_000f
        lastUpdateMs = uploadMs
        updateCount++
        if (!ok) {
            pendingUpload = true
            return false
        }
        pendingUpload = false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastLogMs >= 1000L) {
            lastLogMs = now
            val p = lastSubmittedParams
            Log.i(
                TAG,
                "proc update(worker) compute=${"%.2f".format(lastComputeMs)}ms upload=${"%.2f".format(uploadMs)}ms " +
                    "blocks=$lastBlocks buildings=$lastBuildings faces=$lastFaces verts=$vCount idx=$iCount " +
                    "overflow=$lastOverflow pan=(${"%.0f".format(p?.panX ?: 0f)},${"%.0f".format(p?.panZ ?: 0f)}) " +
                    "zoom=${"%.2f".format(p?.zoom ?: 1f)} shape=${if (p?.circle == true) "circle" else "square"}"
            )
        }
        return ok
    }

    /** 后台线程执行：只计算顶点/索引与统计，不碰任何渲染资源。 */
    private fun computeInto(p: ProcCityParams) {
        val t0 = System.nanoTime()

        val range = p.rangeFraction
        curHx = MapState.BASE_HALF_X * range
        curHz = MapState.BASE_HALF_Z * range
        curRadius = MapState.BASE_RADIUS * range
        curR2 = curRadius * curRadius
        curCircle = p.circle
        curZoom = p.zoom

        val yawRad = Math.toRadians(p.yawDeg.toDouble()).toFloat()
        curCy = kotlin.math.cos(yawRad)
        curSy = kotlin.math.sin(yawRad)

        var tx = p.panX
        var tz = p.panZ
        if (p.region != RegionOption.ALL) {
            val lx = p.region.x
            val lz = -p.region.y
            tx -= curZoom * (lx * curCy + lz * curSy)
            tz -= curZoom * (-lx * curSy + lz * curCy)
        }
        curTx = tx
        curTz = tz

        setupPlanes()

        vCount = 0
        iCount = 0
        lastOverflow = 0
        lastBlocks = 0
        lastBuildings = 0
        lastFaces = 0

        // 视口在世界坐标中的大致包围范围：视口中心反变换 + 外接半径（含旋转）。
        // 视图中心 (0,0) → 世界坐标 = R(-yaw)·((-tx,-tz)/zoom)
        val a = -tx / curZoom
        val b = -tz / curZoom
        val centerWx = a * curCy - b * curSy
        val centerWz = a * curSy + b * curCy
        val rWorld = sqrt(curHx * curHx + curHz * curHz) / curZoom + BLOCK
        val bxMin = floor((centerWx - rWorld) / BLOCK).toInt()
        val bxMax = floor((centerWx + rWorld) / BLOCK).toInt()
        val bzMin = floor((centerWz - rWorld) / BLOCK).toInt()
        val bzMax = floor((centerWz + rWorld) / BLOCK).toInt()
        // 防止异常参数把循环拖爆：最多覆盖 ±40 格（±8km）视野
        val loopMinX = maxOf(bxMin, bxMax - 80)
        val loopMinZ = maxOf(bzMin, bzMax - 80)

        for (bz in loopMinZ..bzMax) {
            for (bx in loopMinX..bxMax) {
                val x0 = bx * BLOCK
                val z0 = bz * BLOCK
                val x1 = x0 + BLOCK
                val z1 = z0 + BLOCK

                // 整格都在真实陆家嘴区域内：全部被烘焙地图覆盖，直接跳过
                if (x0 >= -REAL_HALF_X && x1 <= REAL_HALF_X &&
                    z0 >= -REAL_HALF_Z && z1 <= REAL_HALF_Z
                ) {
                    continue
                }

                // 格级视口剔除（含旋转/缩放后的格心与半对角半径）
                val cxW = x0 + HALF_BLOCK
                val czW = z0 + HALF_BLOCK
                val vu = tx + curZoom * (cxW * curCy + czW * curSy)
                val vw = tz + curZoom * (-cxW * curSy + czW * curCy)
                val vRad = BLOCK_DIAG * curZoom + 2f
                if (curCircle) {
                    val lim = curRadius + vRad
                    if (vu * vu + vw * vw > lim * lim) continue
                } else {
                    if (abs(vu) > curHx + vRad || abs(vw) > curHz + vRad) continue
                }

                lastBlocks++
                emitBlock(bx, bz, x0, z0, x1, z1)
            }
        }
        lastComputeMs = (System.nanoTime() - t0) / 1_000_000f
    }

    private fun setupPlanes() {
        if (curCircle) {
            planeCount = CIRCLE_SEGMENTS
            for (k in 0 until CIRCLE_SEGMENTS) {
                val a0 = (2.0 * Math.PI * k / CIRCLE_SEGMENTS).toFloat()
                val a1 = (2.0 * Math.PI * (k + 1) / CIRCLE_SEGMENTS).toFloat()
                val ax = kotlin.math.cos(a0) * curRadius
                val az = kotlin.math.sin(a0) * curRadius
                val bx = kotlin.math.cos(a1) * curRadius
                val bz = kotlin.math.sin(a1) * curRadius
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
            planeNx[0] = 1f; planeNz[0] = 0f; planeD[0] = curHx
            planeNx[1] = -1f; planeNz[1] = 0f; planeD[1] = curHx
            planeNx[2] = 0f; planeNz[2] = 1f; planeD[2] = curHz
            planeNx[3] = 0f; planeNz[3] = -1f; planeD[3] = curHz
        }
    }

    // ================= 街区生成 =================

    /** 矩形到真实烘焙城市范围的最近距离（米）；相交或内部为 0。 */
    private fun boundaryDistance(x0: Float, z0: Float, x1: Float, z1: Float): Float {
        val dx = maxOf(-REAL_HALF_X - x1, x0 - REAL_HALF_X, 0f)
        val dz = maxOf(-REAL_HALF_Z - z1, z0 - REAL_HALF_Z, 0f)
        return sqrt(dx * dx + dz * dz)
    }

    private fun emitBlock(bx: Int, bz: Int, x0: Float, z0: Float, x1: Float, z1: Float) {
        val blockHash = hash(bx, bz, 7)
        val typeRoll = (blockHash ushr 8) and 255
        val edgeDist = boundaryDistance(x0, z0, x1, z1)
        val greenBelt = edgeDist < GREEN_BELT_M

        // 整格铺沥青（格子内缩部分由地块覆盖，格与格之间形成 28m 道路网）
        val tileCol = if ((blockHash and 7) == 7) GROUND_ASPHALT2 else GROUND_ASPHALT
        emitRectOutsideReal(
            x0, z0, x1, z1, GROUND_Y,
            x0, z0, x1, z1,
            cellU0(tileCol), cellU1(tileCol), cellV0(ROW_GROUND), cellV1(ROW_GROUND),
            flipU = (blockHash and 1) != 0, flipV = (blockHash and 2) != 0
        )

        val padX0 = x0 + ROAD_HALF
        val padZ0 = z0 + ROAD_HALF
        val padX1 = x1 - ROAD_HALF
        val padZ1 = z1 - ROAD_HALF

        val padHash = hash(bx, bz, 23)
        val padRoll = (padHash ushr 8) and 255
        val isPark = typeRoll < 12                       // ~4.7% 公园
        val isPlaza = !isPark && typeRoll < 26           // ~5.5% 广场
        val padCol = when {
            greenBelt -> when ((padHash ushr 4) and 3) {
                0 -> GROUND_PARK
                1 -> GROUND_PARK2
                else -> GROUND_SIDEWALK
            }
            isPark -> if ((padHash and 1) == 0) GROUND_PARK else GROUND_PARK2
            isPlaza -> GROUND_PLAZA
            else -> when ((padHash ushr 4) and 3) {
                0 -> GROUND_SIDEWALK
                1 -> GROUND_MODERN
                2 -> GROUND_RESIDENTIAL
                else -> GROUND_SIDEWALK
            }
        }
        emitRectOutsideReal(
            padX0, padZ0, padX1, padZ1, PAD_Y,
            padX0, padZ0, padX1, padZ1,
            cellU0(padCol), cellU1(padCol), cellV0(ROW_GROUND), cellV1(ROW_GROUND),
            flipU = (padHash and 1) != 0, flipV = (padHash and 2) != 0
        )

        // 特殊地标塔楼（约 1/128 街区）：整块挑高做城市天际线，让无限地图更有辨识度；
        // 过渡带内不生成地标塔楼，避免真实城市边缘突然立起 260~420m 高塔。
        val landmarkHash = hash(bx, bz, 901)
        if (!isPark && !greenBelt && edgeDist >= TRANSITION_FULL_M && (landmarkHash and 0xFF) < 2) {
            emitLandmarkBlock(bx, bz, padX0, padZ0, padX1, padZ1, landmarkHash, padRoll)
            return
        }
        if (isPark) return

        // 2×2 地块位
        val padW = padX1 - padX0
        val padD = padZ1 - padZ0
        val lotW = (padW - ROAD_GAP) * 0.5f
        val lotD = (padD - ROAD_GAP) * 0.5f
        val maxLots = if (isPlaza) 1 else 4
        for (slot in 0 until maxLots) {
            val ix = if (isPlaza) 0 else slot and 1
            val iz = if (isPlaza) 0 else (slot shr 1) and 1
            val lh = hash(bx, bz, 100 + slot)
            if (isPlaza) {
                // 广场：中心只留一栋低层展馆/塔楼
                if ((lh and 3) == 0) {
                    emitLotBuilding(
                        bx, bz, slot,
                        padX0 + padW * 0.25f, padZ0 + padD * 0.25f,
                        padX1 - padW * 0.25f, padZ1 - padD * 0.25f,
                        lh, lowRise = true
                    )
                }
                continue
            }
            // 约 12% 空地块（庭院/绿地）
            if (((lh ushr 4) and 255) < 30) continue
            val lotX0 = padX0 + ix * (lotW + ROAD_GAP)
            val lotZ0 = padZ0 + iz * (lotD + ROAD_GAP)
            val lotX1 = lotX0 + lotW
            val lotZ1 = lotZ0 + lotD
            val mx0 = 2.5f + rand01(hash(bx, bz, 200 + slot), 8) * 8f
            val mz0 = 2.5f + rand01(hash(bx, bz, 300 + slot), 8) * 8f
            val mx1 = 2.5f + rand01(hash(bx, bz, 400 + slot), 8) * 8f
            val mz1 = 2.5f + rand01(hash(bx, bz, 500 + slot), 8) * 8f
            emitLotBuilding(
                bx, bz, slot,
                lotX0 + mx0, lotZ0 + mz0,
                lotX1 - mx1, lotZ1 - mz1,
                lh,
                // 绿化过渡带内只生成低层建筑，让城市天际线从烘焙边界向外逐渐升高
                lowRise = greenBelt
            )
        }
    }

    private fun emitLotBuilding(
        bx: Int, bz: Int, slot: Int,
        wx0: Float, wz0: Float, wx1: Float, wz1: Float,
        lotHash: Int, lowRise: Boolean
    ) {
        if (wx1 - wx0 < 10f || wz1 - wz0 < 10f) return
        // 跳过与真实陆家嘴区域相交的建筑，避免盖在真实模型上
        if (wx1 > -REAL_HALF_X && wx0 < REAL_HALF_X && wz1 > -REAL_HALF_Z && wz0 < REAL_HALF_Z) return

        val rh = hash(bx, bz, 700 + slot)
        val roll = rand01(lotHash, 8)
        val height = if (lowRise) {
            14f + rand01(rh, 8) * 18f
        } else when {
            roll < 0.40f -> 12f + (roll / 0.40f) * 20f
            roll < 0.74f -> 32f + ((roll - 0.40f) / 0.34f) * 46f
            roll < 0.92f -> 78f + ((roll - 0.74f) / 0.18f) * 82f
            else -> 165f + ((roll - 0.92f) / 0.08f) * 155f
        }
        // 边缘高度缓升：离真实烘焙城市越近越矮（0.30→1.0），避免边界处出现突兀的高楼墙与穿帮
        val edge = boundaryDistance(wx0, wz0, wx1, wz1)
        val t = (edge / TRANSITION_FULL_M).coerceIn(0f, 1f)
        val ramp = EDGE_MIN_SCALE + (1f - EDGE_MIN_SCALE) * t
        val scaledHeight = height * ramp
        val style = pickStyle(rh, scaledHeight)
        val roof = (rh ushr 16) and 7
        emitBox(wx0, wz0, wx1, wz1, PAD_Y, PAD_Y + scaledHeight, style, roof)
    }

    /** 地标街区：中央阶梯式玻璃塔楼（两级体块 + 基座），高度 260~420m。 */
    private fun emitLandmarkBlock(
        bx: Int, bz: Int,
        padX0: Float, padZ0: Float, padX1: Float, padZ1: Float,
        landmarkHash: Int, padRoll: Int
    ) {
        val cx = (padX0 + padX1) * 0.5f
        val cz = (padZ0 + padZ1) * 0.5f
        val half = 26f + rand01(landmarkHash, 16) * 14f
        val height = 260f + rand01(landmarkHash, 20) * 160f
        val styleRoll = (landmarkHash ushr 4) and 3
        val style = when (styleRoll) {
            0 -> 0   // blue glass
            1 -> 7   // dark glass
            2 -> 13  // navy glass
            else -> 8 // light blue glass
        }
        val roof = if (padRoll and 1 == 0) 6 else 2
        val hx0 = cx - half
        val hz0 = cz - half
        val hx1 = cx + half
        val hz1 = cz + half
        if (!intersectsReal(hx0, hz0, hx1, hz1)) {
            // 基座（低层裙楼）
            emitBox(
                cx - half * 1.35f, cz - half * 1.35f,
                cx + half * 1.35f, cz + half * 1.35f,
                PAD_Y, PAD_Y + 14f, style, 0
            )
            // 塔身下段（72% 高度）
            val h1 = PAD_Y + height * 0.72f
            emitBox(hx0, hz0, hx1, hz1, PAD_Y + 14f, h1, style, roof)
            // 塔身上段（收分）
            val s = half * 0.62f
            val upX0 = cx - s
            val upZ0 = cz - s
            val upX1 = cx + s
            val upZ1 = cz + s
            emitBox(upX0, upZ0, upX1, upZ1, h1, PAD_Y + height, style, roof)
            // 顶部细桅杆
            emitBox(cx - 3f, cz - 3f, cx + 3f, cz + 3f, PAD_Y + height, PAD_Y + height + 32f, style, 6)
        }
    }

    private fun intersectsReal(x0: Float, z0: Float, x1: Float, z1: Float): Boolean =
        x1 > -REAL_HALF_X && x0 < REAL_HALF_X && z1 > -REAL_HALF_Z && z0 < REAL_HALF_Z

    private fun pickStyle(h: Int, height: Float): Int {
        val roll = (h ushr 24) and 15
        if (height >= 120f) {
            // 高层优先玻璃幕墙：0/1/7/8/11/13
            return when (roll % 6) {
                0 -> 0
                1 -> 7
                2 -> 13
                3 -> 8
                4 -> 1
                else -> 11
            }
        }
        return roll
    }

    /** 轴对齐建筑盒体：4 面墙（UV 映射到图集立面格）+ 屋顶，共 20 顶点 / 10 三角。 */
    private fun emitBox(
        x0: Float, z0: Float, x1: Float, z1: Float,
        y0: Float, y1: Float, style: Int, roof: Int
    ) {
        val styleCol = style and 7
        val styleRow = if (style < 8) ROW_FACADE_A else ROW_FACADE_B
        val uL = cellU0(styleCol)
        val uR = cellU1(styleCol)
        val vB = cellV0(styleRow)
        val vT = cellV1(styleRow)

        // +X 面 (x1, z0→z1)，法线 +X
        emitFace(x1, z0, x1, z1, y0, y1, 1f, 0f, uL, uR, vB, vT)
        // -X 面 (x0, z1→z0)，法线 -X
        emitFace(x0, z1, x0, z0, y0, y1, -1f, 0f, uL, uR, vB, vT)
        // +Z 面 (x1→x0, z1)，法线 +Z
        emitFace(x1, z1, x0, z1, y0, y1, 0f, 1f, uL, uR, vB, vT)
        // -Z 面 (x0→x1, z0)，法线 -Z
        emitFace(x0, z0, x1, z0, y0, y1, 0f, -1f, uL, uR, vB, vT)

        // 屋顶
        val roofCol = roof and 7
        val ruL = cellU0(roofCol)
        val ruR = cellU1(roofCol)
        val rvB = cellV0(ROW_ROOF)
        val rvT = cellV1(ROW_ROOF)
        val q = quadAttr
        setWorldVertex(q, 0, x0, y1, z0, 0f, 1f, 0f, ruL, rvB)
        setWorldVertex(q, 1, x1, y1, z0, 0f, 1f, 0f, ruR, rvB)
        setWorldVertex(q, 2, x1, y1, z1, 0f, 1f, 0f, ruR, rvT)
        setWorldVertex(q, 3, x0, y1, z1, 0f, 1f, 0f, ruL, rvT)
        emitQuadClipped()
        lastBuildings++
    }

    /** 建筑立面：从 (ax,az) 到 (bx,bz) 的竖直矩形，法线 (nx,0,nz) 为世界方向。 */
    private fun emitFace(
        ax: Float, az: Float, bx: Float, bz: Float,
        y0: Float, y1: Float,
        nx: Float, nz: Float,
        uL: Float, uR: Float, vB: Float, vT: Float
    ) {
        // 法线随 contentYaw 旋转
        val nxV = nx * curCy + nz * curSy
        val nzV = -nx * curSy + nz * curCy
        val q = quadAttr
        setWorldVertex(q, 0, ax, y0, az, nxV, 0f, nzV, uL, vB)
        setWorldVertex(q, 1, bx, y0, bz, nxV, 0f, nzV, uR, vB)
        setWorldVertex(q, 2, bx, y1, bz, nxV, 0f, nzV, uR, vT)
        setWorldVertex(q, 3, ax, y1, az, nxV, 0f, nzV, uL, vT)
        emitQuadClipped()
    }

    // ================= 地面矩形（世界轴对齐） =================

    /**
     * 发射世界轴对齐矩形地面，先减去真实陆家嘴区域再裁剪到视口。
     * 参数化的 UV 由原始单元边界 (cellX0..cellX1, cellZ0..cellZ1) 线性映射，
     * 拆分后的子矩形仍保持原贴图坐标连续。
     */
    private fun emitRectOutsideReal(
        x0: Float, z0: Float, x1: Float, z1: Float,
        y: Float,
        cellX0: Float, cellZ0: Float, cellX1: Float, cellZ1: Float,
        cuL: Float, cuR: Float, cvB: Float, cvT: Float,
        flipU: Boolean, flipV: Boolean
    ) {
        val uL = if (flipU) cuR else cuL
        val uR = if (flipU) cuL else cuR
        val vB = if (flipV) cvT else cvB
        val vT = if (flipV) cvB else cvT

        if (!rectOverlapsReal(x0, z0, x1, z1)) {
            emitGroundPart(x0, z0, x1, z1, y, cellX0, cellZ0, cellX1, cellZ1, uL, uR, vB, vT)
            return
        }
        // 左条
        if (x0 < -REAL_HALF_X) {
            emitGroundPart(x0, z0, minOf(x1, -REAL_HALF_X), z1, y, cellX0, cellZ0, cellX1, cellZ1, uL, uR, vB, vT)
        }
        // 右条
        if (x1 > REAL_HALF_X) {
            emitGroundPart(maxOf(x0, REAL_HALF_X), z0, x1, z1, y, cellX0, cellZ0, cellX1, cellZ1, uL, uR, vB, vT)
        }
        // 中间 x 与真实区域重叠的部分：再按 z 上下拆分
        val mx0 = maxOf(x0, -REAL_HALF_X)
        val mx1 = minOf(x1, REAL_HALF_X)
        if (mx1 - mx0 > 0.01f) {
            if (z0 < -REAL_HALF_Z) {
                emitGroundPart(mx0, z0, mx1, minOf(z1, -REAL_HALF_Z), y, cellX0, cellZ0, cellX1, cellZ1, uL, uR, vB, vT)
            }
            if (z1 > REAL_HALF_Z) {
                emitGroundPart(mx0, maxOf(z0, REAL_HALF_Z), mx1, z1, y, cellX0, cellZ0, cellX1, cellZ1, uL, uR, vB, vT)
            }
        }
    }

    private fun rectOverlapsReal(x0: Float, z0: Float, x1: Float, z1: Float): Boolean =
        x1 > -REAL_HALF_X && x0 < REAL_HALF_X && z1 > -REAL_HALF_Z && z0 < REAL_HALF_Z

    private fun emitGroundPart(
        x0: Float, z0: Float, x1: Float, z1: Float, y: Float,
        cellX0: Float, cellZ0: Float, cellX1: Float, cellZ1: Float,
        uL: Float, uR: Float, vB: Float, vT: Float
    ) {
        if (x1 - x0 < 0.05f || z1 - z0 < 0.05f) return
        val invW = 1f / (cellX1 - cellX0).coerceAtLeast(1e-3f)
        val invD = 1f / (cellZ1 - cellZ0).coerceAtLeast(1e-3f)
        val q = quadAttr
        val u0 = uL + (uR - uL) * ((x0 - cellX0) * invW)
        val u1 = uL + (uR - uL) * ((x1 - cellX0) * invW)
        val v0 = vB + (vT - vB) * ((z0 - cellZ0) * invD)
        val v1 = vB + (vT - vB) * ((z1 - cellZ0) * invD)
        setWorldVertex(q, 0, x0, y, z0, 0f, 1f, 0f, u0, v0)
        setWorldVertex(q, 1, x1, y, z0, 0f, 1f, 0f, u1, v0)
        setWorldVertex(q, 2, x1, y, z1, 0f, 1f, 0f, u1, v1)
        setWorldVertex(q, 3, x0, y, z1, 0f, 1f, 0f, u0, v1)
        emitQuadClipped()
    }

    // ================= 视口裁剪与输出 =================

    /** 写入世界坐标顶点（自动变换到 frame 本地视口坐标）。 */
    private fun setWorldVertex(
        buf: FloatArray, idx: Int,
        wx: Float, wy: Float, wz: Float,
        nx: Float, ny: Float, nz: Float,
        u: Float, v: Float
    ) {
        val o = idx * FLOATS_PER_VERTEX
        val cy = curCy
        val sy = curSy
        val s = curZoom
        buf[o] = curTx + s * (wx * cy + wz * sy)
        buf[o + 1] = s * wy
        buf[o + 2] = curTz + s * (-wx * sy + wz * cy)
        buf[o + 3] = nx
        buf[o + 4] = ny
        buf[o + 5] = nz
        buf[o + 6] = u
        buf[o + 7] = v
        buf[o + 8] = WHITE_COLOR_BITS
    }

    /** 裁剪 quadAttr 中的 4 顶点凸四边形到视口并追加输出。 */
    private fun emitQuadClipped() {
        val q = quadAttr
        var allIn = true
        var i = 0
        if (curCircle) {
            val r2 = curR2
            while (i < 4) {
                val o = i * FLOATS_PER_VERTEX
                val x = q[o]
                val z = q[o + 2]
                if (x * x + z * z > r2) {
                    allIn = false
                    break
                }
                i++
            }
        } else {
            val hx = curHx
            val hz = curHz
            while (i < 4) {
                val o = i * FLOATS_PER_VERTEX
                val x = q[o]
                val z = q[o + 2]
                if (x > hx || x < -hx || z > hz || z < -hz) {
                    allIn = false
                    break
                }
                i++
            }
        }
        if (allIn) {
            lastFaces++
            appendPoly(q, 4)
            return
        }

        // 快速剔除
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var sumX = 0f
        var sumZ = 0f
        i = 0
        while (i < 4) {
            val o = i * FLOATS_PER_VERTEX
            val x = q[o]
            val z = q[o + 2]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (z < minZ) minZ = z
            if (z > maxZ) maxZ = z
            sumX += x
            sumZ += z
            i++
        }
        if (!curCircle) {
            if (minX > curHx || maxX < -curHx || minZ > curHz || maxZ < -curHz) return
        } else {
            val cx = sumX * 0.25f
            val cz = sumZ * 0.25f
            var maxR2 = 0f
            i = 0
            while (i < 4) {
                val o = i * FLOATS_PER_VERTEX
                val dx = q[o] - cx
                val dz = q[o + 2] - cz
                val d = dx * dx + dz * dz
                if (d > maxR2) maxR2 = d
                i++
            }
            val distCenter = sqrt(cx * cx + cz * cz) - sqrt(maxR2)
            if (distCenter > curRadius) return
        }

        // 复制到裁剪缓冲
        var n = 4
        copyVerts(q, 0, aAttr, 4)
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
                    copyOneVertex(srcBuf, oa, dstBuf, m * FLOATS_PER_VERTEX)
                    m++
                }
                if (ina != inb) {
                    val denom = da - db
                    val tt = if (abs(denom) > 1e-9f) da / denom else 0f
                    val od = m * FLOATS_PER_VERTEX
                    var k = 0
                    // 第 8 槽是白色顶点色（位模式 NaN），不能做浮点插值，否则变成蓝色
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
        if (n < 3) return
        lastFaces++
        appendPoly(srcBuf, n)
    }

    private fun appendPoly(poly: FloatArray, n: Int) {
        val triIdx = (n - 2) * 3
        if (vCount + n > VMAX || iCount + triIdx > IMAX) {
            lastOverflow++
            return
        }
        val base = vCount
        System.arraycopy(poly, 0, outAttr, vCount * FLOATS_PER_VERTEX, n * FLOATS_PER_VERTEX)
        for (k in 0 until n) {
            outAttr[(vCount + k) * FLOATS_PER_VERTEX + 8] = WHITE_COLOR_BITS
        }
        vCount += n
        var k = 1
        val baseShort = base.toShort()
        while (k < n - 1) {
            outIdx[iCount++] = baseShort
            outIdx[iCount++] = (base + k).toShort()
            outIdx[iCount++] = (base + k + 1).toShort()
            k++
        }
    }

    private fun copyVerts(from: FloatArray, fromOff: Int, to: FloatArray, count: Int) {
        System.arraycopy(from, fromOff, to, 0, count * FLOATS_PER_VERTEX)
    }

    private fun copyOneVertex(from: FloatArray, fo: Int, to: FloatArray, to0: Int) {
        var k = 0
        while (k < FLOATS_PER_VERTEX) {
            to[to0 + k] = from[fo + k]
            k++
        }
    }

    private fun upload(res: MeshResource): Boolean {
        val vertFloats = vCount * FLOATS_PER_VERTEX
        val okV = res.updateRawMeshVertexBuffer(0) { buffer ->
            buffer.position(0)
            val fb = buffer.asFloatBuffer()
            fb.put(outAttr, 0, vertFloats)
            true
        }
        // 每帧完整上传整段索引缓冲（未用尾部清零），避免共享内存残留旧索引产生残影
        java.util.Arrays.fill(outIdx, iCount, IMAX, 0.toShort())
        val okI = res.updateRawMeshIndicesBuffer { buffer ->
            buffer.position(0)
            val sb = buffer.asShortBuffer()
            sb.put(outIdx, 0, IMAX)
            true
        }
        if (okI) lastIdxCount = iCount
        if (!okV || !okI) {
            Log.w(TAG, "raw mesh upload failed okV=$okV okI=$okI")
        }
        return okV && okI
    }

    // ================= 图集 UV / 噪声工具 =================

    private fun cellU0(col: Int): Float = col.toFloat() / UV_COLS
    private fun cellU1(col: Int): Float = (col + 1).toFloat() / UV_COLS

    /** runtime v=0 对应 PNG 底部，因此 rowFromTop 的底边 = 1 - (row+1)/ROWS。 */
    private fun cellV0(row: Int): Float = 1f - (row + 1).toFloat() / UV_ROWS
    private fun cellV1(row: Int): Float = 1f - row.toFloat() / UV_ROWS

    private fun rand01(h: Int, shift: Int): Float = ((h ushr shift) and 0xFF).toFloat() / 255f

    /** 确定性整数哈希（世界坐标 -> 街区外观永远一致）。 */
    private fun hash(bx: Int, bz: Int, salt: Int): Int {
        var h = bx * 374761393 + bz * 668265263 + salt * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return h
    }
}
