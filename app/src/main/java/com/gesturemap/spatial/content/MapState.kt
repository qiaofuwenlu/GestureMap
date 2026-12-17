package com.gesturemap.spatial.content

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromEulerUnity
import com.gesturemap.spatial.gesture.rotate
import com.gesturemap.spatial.gesture.slot.SlotProperty
import com.gesturemap.spatial.gesture.slot.yawOnlyAnchorRotation
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PolygonFillMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.cos
import kotlin.math.sin

/** 渲染风格选项（材质层在 ClippedMapMesh / ProceduralCityMesh / 底座材质中实际切换）。 */
enum class RenderStyle(val label: String) {
    CLASSIC("经典"),
    NIGHT("夜景"),
    WIREFRAME("线框")
}

/** 城市场景选项：每个城市各自烘焙了同尺寸（±1142.2m × ±1105.4m）的真实 OSM 地图。 */
enum class CityOption(
    val id: String,
    val label: String,
    val binAsset: String,
    val atlasAsset: String,
    /** 地图本地坐标原点 (0,0) 对应的经纬度（与 tools/mapgen 烘焙中心一致）。 */
    val centerLat: Double,
    val centerLon: Double
) {
    LUJIAZUI("lujiazui", "上海 · 陆家嘴", "maps/lujiazui_mesh.bin", "maps/lujiazui_atlas.png", 31.2370, 121.5010),
    GUOMAO("guomao", "北京 · 国贸", "maps/guomao_mesh.bin", "maps/guomao_atlas.png", 39.9088, 116.4595),
    FUTIAN("futian", "深圳 · 福田", "maps/futian_mesh.bin", "maps/futian_atlas.png", 22.5400, 114.0570),
    ZHUJIANG("zhujiang", "广州 · 珠江新城", "maps/zhujiang_mesh.bin", "maps/zhujiang_atlas.png", 23.1150, 113.3215),
    QIANJIANG("qianjiang", "杭州 · 钱江新城", "maps/qianjiang_mesh.bin", "maps/qianjiang_atlas.png", 30.2460, 120.2120);

    val available: Boolean get() = true
}

/**
 * 地区（地标定位）选项；坐标为地图烘焙坐标（米，X=东，Y=北）。
 * 主界面只展示当前城市对应的一组地标（见 [forCity]）；[ALL] 所有城市通用。
 */
enum class RegionOption(val label: String, val x: Float, val y: Float, val height: Float = 0f) {
    ALL("全景", 0f, 0f, 0f),

    // 上海 · 陆家嘴
    SHANGHAI_TOWER("上海中心", 25.75f, -159.76f, 0f),
    SWFC("环球金融中心", 194.22f, -46.78f, 0f),
    JINMAO("金茂大厦", 38.65f, 27.72f, 0f),
    ORIENTAL_PEARL("东方明珠", -546.14f, 540.95f, 0f),

    // 北京 · 国贸
    CITIC_TOWER("中国尊", 153.70f, 386.89f),
    CCTV_HQ("央视总部", -85.39f, 718.51f),
    GUOMAO_3("国贸三期", -85.39f, 198.97f),
    YINTAI_CENTER("银泰中心", 42.69f, 44.22f),

    // 深圳 · 福田
    PING_AN("平安金融中心", -174.79f, -729.56f),
    SZ_CONVENTION("深圳会展中心", 390.70f, -420.05f),
    EXCELLENCE_CENTER("卓越世纪中心", 20.56f, 77.38f),
    SZ_CIVIC("市民中心", 308.45f, 353.73f),

    // 广州 · 珠江新城
    CANTON_TOWER("广州塔", 307.15f, -939.59f),
    CTF_CENTER("周大福金融中心", 71.67f, 431.11f),
    GZ_IFC("广州国际金融中心", -255.96f, 309.51f),
    FLOWER_SQUARE("花城广场", 133.10f, 187.92f),

    // 杭州 · 钱江新城
    HZ_CIVIC("市民中心", -96.17f, 0.00f),
    HZ_GRAND_THEATRE("杭州大剧院", 461.60f, -187.92f),
    MIXC("万象城", 144.25f, 718.51f),
    CITY_BALCONY("城市阳台", 384.66f, -442.16f);

    companion object {
        fun forCity(city: CityOption): List<RegionOption> = when (city) {
            CityOption.LUJIAZUI -> listOf(ALL, SHANGHAI_TOWER, SWFC, JINMAO, ORIENTAL_PEARL)
            CityOption.GUOMAO -> listOf(ALL, CITIC_TOWER, CCTV_HQ, GUOMAO_3, YINTAI_CENTER)
            CityOption.FUTIAN -> listOf(ALL, PING_AN, SZ_CONVENTION, EXCELLENCE_CENTER, SZ_CIVIC)
            CityOption.ZHUJIANG -> listOf(ALL, CANTON_TOWER, CTF_CENTER, GZ_IFC, FLOWER_SQUARE)
            CityOption.QIANJIANG -> listOf(ALL, HZ_CIVIC, HZ_GRAND_THEATRE, MIXC, CITY_BALCONY)
        }
    }
}

/** 场景实体引用：frame（整图，含位置/整图旋转/整图大小）→ base（固定底座）+ content（渲染出的地图内容）。 */
class MapEntities {
    var frame: Entity? = null
    var content: Entity? = null

    /** 方形 / 圆形底座各一个实体，通过 ModelComponent.isVisible 切换，避免运行时替换 mesh 的兼容问题。 */
    var baseSquareEntity: Entity? = null
    var baseRoundEntity: Entity? = null

    /** 方形 / 圆形底座共享的单一材质（渲染风格变化时原地改属性）。 */
    var baseMaterial: PhysicallyBasedMaterial? = null
    var appliedStyle: RenderStyle? = null
}

/**
 * 地图交互状态（业务权威源）：手势槽位运行时与主界面按钮共同读写这里，
 * 每帧由 [applyMapTransform] 应用到场景实体。
 *
 * 坐标约定（地图本地坐标，单位米，烘焙比例）：
 * - X = 东，Y = 上，Z = -北；地图宽 2284m（X ∈ [-1142, 1142]），高 2211m（Z ∈ [-1105, 1105]）。
 * - 内容平移 [panX]/[panZ]、比例尺 [zoom]、内容旋转 [contentYawDeg] 只作用于 content 子实体；
 *   base 子实体（底座）在这些操作下保持不动。
 */
class MapState {
    /**
     * 只读门禁：观察者联机时为 true，所有地图编辑入口在此直接忽略（UI 置灰 + 本门禁双保险）。
     * 主机快照应用走 [applySnapshot]（不受只读限制）。
     */
    var readOnly: Boolean = false

    /** 比例尺（左手四指环 + 拇指）：底座/视口不变，仅内容缩放。 */
    var zoom by mutableFloatStateOf(1f)

    /** 内容绕基座中心 Y 轴旋转（左手四指环 + 右食指），度（只作用于内容，不动底座）；改 yaw 时按 Δyaw 同步旋转 pan，始终保持基座中心为轴。 */
    var contentYawDeg by mutableFloatStateOf(0f)

    /** 摇杆平移「渲染出的地图内容」（左手掌心 + 右食指），地图本地坐标米；底座不动。 */
    var panX by mutableFloatStateOf(0f)
    var panZ by mutableFloatStateOf(0f)

    /** 地图位置（左手三条直滑条 + 右食指），世界米（整图含底座一起移动）。 */
    var posX by mutableFloatStateOf(0f)
    var posY by mutableFloatStateOf(0f)
    var posDepth by mutableFloatStateOf(0f)

    /** 整图大小（右手四指环 + 拇指，含底座与内容）。 */
    var mapScale by mutableFloatStateOf(1f)

    /** 显示内容范围（右手四指环 + 左食指）：控制底座半径/长宽，0..1 映射到 [RANGE_MIN..RANGE_MAX]。 */
    var range01 by mutableFloatStateOf(1f)

    /** 整图（含底座）旋转（右手三条直滑条 + 左食指），度。 */
    var rotYDeg by mutableFloatStateOf(0f)
    var rotXDeg by mutableFloatStateOf(0f)
    var rotZDeg by mutableFloatStateOf(0f)

    /**
     * 3D 内容基准位姿（**标识点局部空间**）：默认水平放在眼前桌面上方；跟随/复位会改写它。
     * 标识点本身由各端手势定位到现实同一处，不参与同步；本值作为局部数据随快照同步。
     */
    var basePos: Vec3 = Vec3(0f, MAP_BASE_Y, MAP_BASE_Z)
    var baseRot: Quat4 = Quat4(0f, 0f, 0f, 1f)

    /** 跟随锁定（右手两次开合切换，与 GestureItv 右手两次开合=跟随一致）：开启后地图随头部 6DoF 移动。 */
    var followHead by mutableStateOf(false)

    /** 跟随开启瞬间冻结的「头部局部坐标下的地图基准位姿」（调用方传入的头部位姿必须已在标识点局部空间）。 */
    private var followOffset: Vec3 = Vec3.ZERO
    private var followRelRot: Quat4 = Quat4(0f, 0f, 0f, 1f)

    /** 开启跟随：冻结当前相对头部的位置/朝向（与 GestureItv 跟随语义一致）。 */
    fun enableFollow(headPos: Vec3, headRot: Quat4) {
        if (readOnly) return
        val inv = headRot.normalized().conjugate()
        followOffset = rotate(inv, basePos - headPos)
        followRelRot = (inv * baseRot).normalized()
        followHead = true
        lastAction = "跟随已开启：地图随头部移动"
    }

    /** 关闭跟随：地图冻结在当前世界位姿（basePos/baseRot 已是当前值）。 */
    fun disableFollow() {
        if (readOnly) return
        followHead = false
        lastAction = "跟随已关闭：地图固定在当前空间位置"
    }

    /** 每帧调用（仅跟随开启时生效；头部位姿为标识点局部坐标）。 */
    fun updateFollow(headPos: Vec3, headRot: Quat4) {
        if (readOnly || !followHead) return
        val h = headRot.normalized()
        basePos = headPos + rotate(h, followOffset)
        baseRot = (h * followRelRot).normalized()
    }

    /** 地图基座形状：false=方形，true=圆形（右手掌心环单击 / 主界面切换）。 */
    var circle by mutableStateOf(false)

    var renderStyle by mutableStateOf(RenderStyle.CLASSIC)
    var city by mutableStateOf(CityOption.LUJIAZUI)
    var region by mutableStateOf(RegionOption.ALL)

    /** 最近一次操作提示（窗口状态栏/调试用）。 */
    var lastAction by mutableStateOf("")

    fun valueOf(p: SlotProperty): Float = when (p) {
        SlotProperty.MAP_ZOOM -> zoom
        SlotProperty.MAP_CONTENT_YAW -> contentYawDeg
        SlotProperty.MAP_JOYSTICK -> 0f
        SlotProperty.MAP_POS_X -> posX
        SlotProperty.MAP_POS_Y -> posY
        SlotProperty.MAP_POS_DEPTH -> posDepth
        SlotProperty.MAP_SCALE -> mapScale
        SlotProperty.MAP_RANGE -> range01
        SlotProperty.MAP_ROT_Y -> rotYDeg
        SlotProperty.MAP_ROT_X -> rotXDeg
        SlotProperty.MAP_ROT_Z -> rotZDeg
    }

    fun rangeOf(p: SlotProperty): SlotRange = when (p) {
        SlotProperty.MAP_ZOOM -> SlotRange(ZOOM_MIN, ZOOM_MAX)
        SlotProperty.MAP_CONTENT_YAW -> SlotRange(-180f, 180f)
        SlotProperty.MAP_JOYSTICK -> SlotRange(0f, 1f)
        SlotProperty.MAP_POS_X, SlotProperty.MAP_POS_Y, SlotProperty.MAP_POS_DEPTH ->
            SlotRange(-POS_RANGE_M, POS_RANGE_M)
        SlotProperty.MAP_SCALE -> SlotRange(SCALE_MIN, SCALE_MAX)
        SlotProperty.MAP_RANGE -> SlotRange(0f, 1f)
        SlotProperty.MAP_ROT_Y -> SlotRange(-180f, 180f)
        SlotProperty.MAP_ROT_X -> SlotRange(-TILT_RANGE_DEG, TILT_RANGE_DEG)
        SlotProperty.MAP_ROT_Z -> SlotRange(-ROLL_RANGE_DEG, ROLL_RANGE_DEG)
    }

    /**
     * 设置内容水平旋转角（度），并始终以当前基座中心（frame 原点）为轴旋转整个已平移内容。
     *
     * 视口变换为 v = pan + zoom·R(yaw)·p，单独改 yaw 时旋转轴在 pan（内容自身中心）；
     * 为满足「无论内容如何平移到哪里，都在当前基座中心为轴旋转」，yaw 变化 Δ 时同步把 pan
     * 旋转 Δ：v_new = R(Δ)·v_old，旋转轴固定在基座中心；摇杆平移增量仍按视口/world 方向累加。
     */
    fun setContentYaw(newYawDeg: Float) {
        if (readOnly) return
        val delta = newYawDeg - contentYawDeg
        if (delta != 0f) {
            val rad = Math.toRadians(delta.toDouble())
            val c = cos(rad).toFloat()
            val s = sin(rad).toFloat()
            // 与 ClippedMapMesh 的 R(yaw) 一致：x' = x*cos + z*sin；z' = -x*sin + z*cos
            val nx = panX * c + panZ * s
            val nz = -panX * s + panZ * c
            panX = nx
            panZ = nz
        }
        contentYawDeg = newYawDeg
    }

    fun apply(p: SlotProperty, v: Float) {
        if (readOnly) return
        when (p) {
            SlotProperty.MAP_ZOOM -> zoom = v
            SlotProperty.MAP_CONTENT_YAW -> setContentYaw(v)
            SlotProperty.MAP_JOYSTICK -> Unit
            SlotProperty.MAP_POS_X -> posX = v
            SlotProperty.MAP_POS_Y -> posY = v
            SlotProperty.MAP_POS_DEPTH -> posDepth = v
            SlotProperty.MAP_SCALE -> mapScale = v
            SlotProperty.MAP_RANGE -> range01 = v
            SlotProperty.MAP_ROT_Y -> rotYDeg = v
            SlotProperty.MAP_ROT_X -> rotXDeg = v
            SlotProperty.MAP_ROT_Z -> rotZDeg = v
        }
    }

    /** 显示范围比例：0.35..1.0（底座长宽/半径按此缩放）。 */
    val rangeFraction: Float
        get() = RANGE_MIN + (RANGE_MAX - RANGE_MIN) * range01.coerceIn(0f, 1f)

    /** 当前底座显示宽度（世界米）。 */
    val displaySizeM: Float
        get() = BASE_FULL_WIDTH_LOCAL_M * MAP_SCALE * mapScale * rangeFraction

    /** 摇杆每秒平移的内容本地距离（米/秒）：每秒移动当前地图显示尺寸的 15%（2026-12-17 由 10% 提到 1.5 倍）。 */
    val joystickSpeedLocalM: Float
        get() = JOYSTICK_SPEED_FRACTION_PER_S * BASE_FULL_WIDTH_LOCAL_M * rangeFraction

    fun toggleShape() {
        if (readOnly) return
        circle = !circle
        lastAction = if (circle) "地图基座：圆形" else "地图基座：方形"
    }

    /** 切换城市：重置内容平移/缩放/旋转/地标聚焦，让新城市居中完整显示（主机端操作，随快照同步）。 */
    fun selectCity(c: CityOption) {
        if (readOnly) return
        if (!c.available) {
            lastAction = "${c.label}：暂不可用"
            return
        }
        city = c
        region = RegionOption.ALL
        panX = 0f
        panZ = 0f
        contentYawDeg = 0f
        zoom = 1f
        lastAction = "已切换：${c.label}"
    }

    /** 切换渲染风格（3D 材质随之切换，随快照同步）。 */
    fun selectRenderStyle(s: RenderStyle) {
        if (readOnly) return
        renderStyle = s
        lastAction = "渲染风格：${s.label}"
    }

    fun resetView() {
        if (readOnly) return
        zoom = 1f
        contentYawDeg = 0f
        panX = 0f
        panZ = 0f
        posX = 0f
        posY = 0f
        posDepth = 0f
        mapScale = 1f
        range01 = 1f
        rotYDeg = 0f
        rotXDeg = 0f
        rotZDeg = 0f
        circle = false
        region = RegionOption.ALL
        followHead = false
        basePos = Vec3(0f, MAP_BASE_Y, MAP_BASE_Z)
        baseRot = Quat4(0f, 0f, 0f, 1f)
        lastAction = "视图已复位"
    }

    /**
     * 默认摆放与「重置到用户面前」共用：
     * - 传入的头部位姿必须已在标识点局部空间（与 basePos/baseRot 同坐标系）；
     * - 基座放到头部水平前方 [USER_FRONT_DISTANCE_M]（1.5m）、低于头部 [BASE_BELOW_HEAD_M]（50cm），
     *   基座朝向与用户水平朝向一致（北朝前）；清空位置偏移并关闭跟随；
     * - **只重置位置与基座朝向**：缩放（zoom/mapScale/range）、旋转（rotX/Y/Z/contentYaw）、
     *   内容平移与基座形状保持当前值（主界面「复位视图」才会额外重置这些）。
     */
    fun placeBaseAtUserFront(headPos: Vec3, headRot: Quat4) {
        if (readOnly) return
        val rot = yawOnlyAnchorRotation(headRot)
        val fwd = rotate(rot, Vec3(0f, 0f, -1f))
        basePos = Vec3(
            headPos.x + fwd.x * USER_FRONT_DISTANCE_M,
            headPos.y + BASE_BELOW_HEAD_M,
            headPos.z + fwd.z * USER_FRONT_DISTANCE_M
        )
        baseRot = rot
        posX = 0f
        posY = 0f
        posDepth = 0f
        followHead = false
    }

    /** 左手两次开合：把地图基座重置到用户面前（1.5m、低于设备 50cm）。 */
    fun resetBaseToUserFront(headPos: Vec3, headRot: Quat4) {
        if (readOnly) return
        placeBaseAtUserFront(headPos, headRot)
        lastAction = "地图基座已重置到面前"
    }

    /**
     * 主界面「复位视图」（2026-12-17）：在 [resetBaseToUserFront] 基础上**额外**重置缩放与旋转等全部视图状态。
     */
    fun resetViewToUserFront(headPos: Vec3, headRot: Quat4) {
        if (readOnly) return
        resetBaseToUserFront(headPos, headRot)
        zoom = 1f
        contentYawDeg = 0f
        panX = 0f
        panZ = 0f
        mapScale = 1f
        range01 = 1f
        rotXDeg = 0f
        rotYDeg = 0f
        rotZDeg = 0f
        circle = false
        region = RegionOption.ALL
        lastAction = "视图已复位：地图基座已移至面前"
    }

    /** 地标聚焦：把对应地区移到显示中心（内容局部偏移由 [applyMapTransform] 计算）。 */
    fun focusRegion(r: RegionOption) {
        if (readOnly) return
        region = r
        lastAction = if (r == RegionOption.ALL) "显示全景" else "定位：${r.label}"
    }

    /** 显示范围步进（主界面「显示范围 −/+」）：受只读门禁保护，观察者不可修改。 */
    fun adjustRange(delta: Float) {
        if (readOnly) return
        range01 = (range01 + delta).coerceIn(0f, 1f)
        lastAction = "显示范围 %d%%".format((rangeFraction * 100f).toInt())
    }

    companion object {
        const val MAP_SCALE = 0.00037f

        /** 默认水平显示（倾角 0°）；整图俯仰由右手小鱼际滑条（MAP_ROT_X）调节。 */
        const val MAP_TILT_DEG = 0f

        /** Full Space 下 Stage 原点在地面时的默认兜底位置（实际启动会按头显位姿摆到面前 1.5m、低 50cm）。 */
        const val MAP_BASE_Y = 1.10f
        const val MAP_BASE_Z = -1.50f
        const val MAP_REFERENCE_WIDTH_M = 2284.3654f

        /** 重置到用户面前：水平前方 1.5 米、低于设备 50cm。 */
        const val USER_FRONT_DISTANCE_M = 1.5f
        const val BASE_BELOW_HEAD_M = -0.50f

        /**
         * 默认标识点：位于设备下方 1 米、水平朝向与设备一致。
         * 基座默认在设备前方 1.5m/下方 0.5m，折算到标识点局部空间即前方 1.5m、上方 0.5m；
         * 定位时标识点跟随右手移动，基座仍保持在手前方 1.5m、上方 0.5m 的视野内。
         */
        const val DEFAULT_MARKER_BELOW_HEAD_M = 1.0f

        /** 底座（BaseSlab）本地尺寸：与烘焙 GLB 的 BaseSlab 一致（地图边界外扩 64m 边距、厚 38m）。 */
        const val BASE_HALF_X = 1206.18f
        const val BASE_HALF_Z = 1169.40f
        const val BASE_RADIUS = 1169.40f
        const val BASE_THICKNESS_M = 38f
        const val BASE_FULL_WIDTH_LOCAL_M = BASE_HALF_X * 2f

        const val ZOOM_MIN = 0.5f
        const val ZOOM_MAX = 2.5f
        const val SCALE_MIN = 0.5f
        const val SCALE_MAX = 1.8f
        const val POS_RANGE_M = 0.35f
        const val TILT_RANGE_DEG = 75f
        const val ROLL_RANGE_DEG = 45f
        const val RANGE_MIN = 0.35f
        const val RANGE_MAX = 1.0f

        /** 摇杆平移速度：每秒移动当前地图显示尺寸的 15%（2026-12-17 用户要求：10% × 1.5）。 */
        const val JOYSTICK_SPEED_FRACTION_PER_S = 0.15f
    }
}

/**
 * 默认标识点位姿（内容局部空间，2026-12-17 用户要求）：
 * 位于设备正下方 [MapState.DEFAULT_MARKER_BELOW_HEAD_M]（1m），朝向取头显水平 yaw（与设备朝向一致，局部 -Z 为前方）。
 * 基座默认摆放到用户面前后，相对标识点就是「前方 1.5m、上方 0.5m」；
 * 定位时标识点跟随右手，基座随锚点移动后仍落在手前方 1.5m、上方 0.5m，处于视野内。
 */
fun defaultMarkerPose(headPos: Vec3, headRot: Quat4): Pair<Vec3, Quat4> {
    val rot = yawOnlyAnchorRotation(headRot)
    return Vec3(
        headPos.x,
        headPos.y - MapState.DEFAULT_MARKER_BELOW_HEAD_M,
        headPos.z
    ) to rot
}

/**
 * 把 [MapState] 应用到场景实体（每帧调用；无变化时开销极小）：
 * - frame：整图位姿（位置/整图旋转/整图大小），底座与内容都挂在其下；
 * - base：固定底座（方形/圆形两种网格，按显示范围缩放长宽/半径）；
 * - content：渲染出的地图 GLB（摇杆平移、内容旋转、比例尺缩放、地标聚焦都只改它）。
 */
fun applyMapTransform(ents: MapEntities, st: MapState) {
    val bp = st.basePos

    // ---- 1) frame：整图位姿 ----
    ents.frame?.components[TransformComponent::class.java]?.let { tf ->
        val wholeRot = (st.baseRot * quatFromEulerUnity(st.rotXDeg, st.rotYDeg, st.rotZDeg)).normalized()
        val frameScale = MapState.MAP_SCALE * st.mapScale
        tf.position = Vector3(bp.x + st.posX, bp.y + st.posY, bp.z + st.posDepth)
        tf.quaternion = Quat(wholeRot.x, wholeRot.y, wholeRot.z, wholeRot.w)
        tf.scaleVector = Vector3(frameScale, frameScale, frameScale)
    }

    // ---- 2) base：方形 / 圆形两个底座实体按形状切换可见性（不随摇杆/比例尺/内容旋转移动）----
    ents.baseSquareEntity?.let { e ->
        applyBasePose(e, st)
        e.components[ModelComponent::class.java]?.isVisible = !st.circle
    }
    ents.baseRoundEntity?.let { e ->
        applyBasePose(e, st)
        e.components[ModelComponent::class.java]?.isVisible = st.circle
    }

    // ---- 2.5) 底座材质随渲染风格切换（原地改属性）----
    if (ents.appliedStyle != st.renderStyle) {
        ents.appliedStyle = st.renderStyle
        ents.baseMaterial?.let { applyBaseRenderStyle(it, st.renderStyle) }
    }

    // ---- 3) content：由 ClippedMapMesh 以 RawMesh 动态网格在 frame 本地空间内重建 ----
    // content 实体自身保持恒等变换（顶点已烘到 frame 本地视口坐标并裁剪）。
}

private fun applyBasePose(e: Entity, st: MapState) {
    e.components[TransformComponent::class.java]?.apply {
        position = Vector3(0f, 0f, 0f)
        quaternion = Quat.identity()
        scaleVector = Vector3(st.rangeFraction, 1f, st.rangeFraction)
    }
}

/** 三种渲染风格统一应用到 PBR 材质（原地修改属性，支持来回切换）。 */
fun applyRenderStyleToMaterial(mat: PhysicallyBasedMaterial, style: RenderStyle) {
    when (style) {
        RenderStyle.CLASSIC -> {
            mat.setPolygonFillMode(PolygonFillMode.FILL)
            mat.setBaseColor(Color4(1f, 1f, 1f, 1f))
            mat.setMetallic(0f)
            mat.setRoughness(0.80f)
            mat.setEmissiveColor(Color4(0f, 0f, 0f, 0f))
        }
        RenderStyle.NIGHT -> {
            mat.setPolygonFillMode(PolygonFillMode.FILL)
            mat.setBaseColor(Color4(0.28f, 0.34f, 0.55f, 1f))
            mat.setMetallic(0.30f)
            mat.setRoughness(0.38f)
            mat.setEmissiveColor(Color4(0.16f, 0.22f, 0.46f, 1f))
        }
        RenderStyle.WIREFRAME -> {
            mat.setPolygonFillMode(PolygonFillMode.LINE)
            mat.setBaseColor(Color4(0.92f, 0.98f, 1f, 1f))
            mat.setMetallic(0f)
            mat.setRoughness(1f)
            mat.setEmissiveColor(Color4(0.42f, 0.82f, 0.92f, 1f))
        }
    }
}

/** 底座材质（无贴图）的渲染风格参数。 */
fun applyBaseRenderStyle(mat: PhysicallyBasedMaterial, style: RenderStyle) {
    when (style) {
        RenderStyle.CLASSIC -> {
            mat.setPolygonFillMode(PolygonFillMode.FILL)
            mat.setBaseColor(Color4(0.80f, 0.84f, 0.90f, 1f))
            mat.setMetallic(0f)
            mat.setRoughness(0.65f)
            mat.setEmissiveColor(Color4(0f, 0f, 0f, 0f))
        }
        RenderStyle.NIGHT -> {
            mat.setPolygonFillMode(PolygonFillMode.FILL)
            mat.setBaseColor(Color4(0.12f, 0.16f, 0.26f, 1f))
            mat.setMetallic(0.15f)
            mat.setRoughness(0.50f)
            mat.setEmissiveColor(Color4(0.03f, 0.05f, 0.11f, 1f))
        }
        RenderStyle.WIREFRAME -> {
            mat.setPolygonFillMode(PolygonFillMode.LINE)
            mat.setBaseColor(Color4(0.95f, 0.95f, 1f, 1f))
            mat.setMetallic(0f)
            mat.setRoughness(1f)
            mat.setEmissiveColor(Color4(0.45f, 0.80f, 0.92f, 1f))
        }
    }
}

/** 创建底座共享材质（方形 / 圆形底座实体共用，风格切换时原地改属性）。 */
fun buildBaseMaterial(): PhysicallyBasedMaterial =
    PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        applyBaseRenderStyle(this, RenderStyle.CLASSIC)
    }

/**
 * 生成静态底座网格（地图本地米制坐标，顶面 y=0，向下厚 [MapState.BASE_THICKNESS_M]）。
 * 方形与圆形各一份；缩放由实体 transform 的 X/Z 完成。
 */
fun buildBaseSlabMesh(round: Boolean): MeshResource {
    val pos = ArrayList<Vector3>()
    val idx = ArrayList<Int>()

    fun addQuad(a: Vector3, b: Vector3, c: Vector3, d: Vector3) {
        val s = pos.size
        pos.add(a); pos.add(b); pos.add(c); pos.add(d)
        idx.add(s); idx.add(s + 1); idx.add(s + 2)
        idx.add(s); idx.add(s + 2); idx.add(s + 3)
    }

    val th = MapState.BASE_THICKNESS_M
    val hx: Float
    val hz: Float
    if (round) {
        hx = MapState.BASE_RADIUS
        hz = MapState.BASE_RADIUS
        val n = 64
        val topCenter = pos.size
        pos.add(Vector3(0f, 0f, 0f))
        val topStart = pos.size
        for (i in 0 until n) {
            val a = (2.0 * Math.PI * i / n).toFloat()
            pos.add(Vector3(cos(a) * hx, 0f, sin(a) * hz))
        }
        for (i in 0 until n) {
            idx.add(topCenter); idx.add(topStart + i); idx.add(topStart + (i + 1) % n)
        }
        val botCenter = pos.size
        pos.add(Vector3(0f, -th, 0f))
        val botStart = pos.size
        for (i in 0 until n) {
            val a = (2.0 * Math.PI * i / n).toFloat()
            pos.add(Vector3(cos(a) * hx, -th, sin(a) * hz))
        }
        for (i in 0 until n) {
            idx.add(botCenter); idx.add(botStart + (i + 1) % n); idx.add(botStart + i)
        }
        for (i in 0 until n) {
            val j = (i + 1) % n
            // 侧壁绕序必须与方形底座一致（外法线朝外）；此前顺序相反导致圆形侧壁被背面剔除、
            // 从外侧看像是镂空/穿帮。
            addQuad(
                pos[topStart + i], pos[botStart + i],
                pos[botStart + j], pos[topStart + j]
            )
        }
    } else {
        hx = MapState.BASE_HALF_X
        hz = MapState.BASE_HALF_Z
        val t0 = Vector3(-hx, 0f, -hz)
        val t1 = Vector3(hx, 0f, -hz)
        val t2 = Vector3(hx, 0f, hz)
        val t3 = Vector3(-hx, 0f, hz)
        val b0 = Vector3(-hx, -th, -hz)
        val b1 = Vector3(hx, -th, -hz)
        val b2 = Vector3(hx, -th, hz)
        val b3 = Vector3(-hx, -th, hz)
        addQuad(t0, t1, t2, t3) // 顶
        addQuad(b3, b2, b1, b0) // 底
        addQuad(b0, b1, t1, t0) // -Z
        addQuad(b1, b2, t2, t1) // +X
        addQuad(b2, b3, t3, t2) // +Z
        addQuad(b3, b0, t0, t3) // -X
    }

    val bb = BoundingBox(Vector3(0f, -th * 0.5f, 0f), Vector3(hx + 1f, th * 0.5f + 1f, hz + 1f))
    return MeshResource.createWithMeshModel(
        MeshModel(positions = pos, triangleIndices = idx),
        bb,
        if (round) "base-round" else "base-square"
    )
}

/** 调试用状态摘要。 */
fun MapState.debugSummary(): String =
    "zoom=%.2f yaw=%.0f panLocal=(%.0f,%.0f) pos=(%.2f,%.2f,%.2f) scale=%.2f range=%.2f " +
        "rot=(%.0f,%.0f,%.0f) shape=%s follow=%s".format(
            zoom, contentYawDeg, panX, panZ, posX, posY, posDepth, mapScale,
            rangeFraction, rotXDeg, rotYDeg, rotZDeg, if (circle) "circle" else "square", followHead
        )
