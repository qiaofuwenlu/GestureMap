package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.rotate
import kotlin.math.cos
import kotlin.math.sin

/**
 * 当前地图视口中心对应的经纬度（状态面板用；本地 UI 展示，不参与联机同步）。
 *
 * 坐标约定与 ClippedMapMesh 完全一致：
 * - 地图本地坐标：X=东，Z=-北（米），烘焙地图范围统一 ±1142.2m × ±1105.4m；
 * - 视口坐标 v = t + zoom · R(yaw) · p，其中 t = pan + 地标聚焦偏移；
 * - contentYaw 变化时 pan 按 R(Δyaw) 同步旋转（旋转轴固定在基座中心），故视口中心对应的
 *   地图坐标在旋转前后保持不变；
 * - 视口中心 v=(0,0) 反解出地图本地坐标 p，再按城市中心经纬度与米/度换算。
 */
fun MapState.currentViewGeo(): Pair<Double, Double> {
    val yawRad = Math.toRadians(contentYawDeg.toDouble())
    val cy = cos(yawRad)
    val sy = sin(yawRad)
    var tx = panX.toDouble()
    var tz = panZ.toDouble()
    if (region != RegionOption.ALL) {
        val lx = region.x.toDouble()
        val lz = -region.y.toDouble()
        tx -= zoom * (lx * cy + lz * sy)
        tz -= zoom * (-lx * sy + lz * cy)
    }
    val z = zoom.coerceAtLeast(0.01f).toDouble()
    val u = -tx / z
    val v = -tz / z
    // R(yaw) = [[cy, sy], [-sy, cy]]，逆变换 R(-yaw)
    val px = u * cy - v * sy // 东向米
    val pz = u * sy + v * cy // -北向米
    return geoFromMapLocal(city, px, -pz)
}

/** 地图本地坐标（米，eastM=东，northM=北）→ 经纬度（按城市中心与近似米/度换算）。 */
fun geoFromMapLocal(city: CityOption, eastM: Double, northM: Double): Pair<Double, Double> {
    val lat = city.centerLat + northM / 110540.0
    val lon = city.centerLon + eastM / (111320.0 * cos(Math.toRadians(city.centerLat)))
    return lat to lon
}

/**
 * 世界推动向量 → 地图内容平移系数（frame 本地 XZ 平面）。
 *
 * 摇杆推动方向取手指在世界坐标（Stage / content 根空间）中的实际方向；
 * 用户要求「推向我的后方 → 内容朝我的后方移动、推向我的左侧 → 内容朝我的左侧移动」，
 * 与基座/整图旋转、倾角、内容 Yaw 无关：
 * 1. 把世界推动向量用 frame 世界旋转的逆旋转转到 frame 本地；
 * 2. 投影到基座平面（frame 本地 XZ，丢弃垂直于基座的本地 Y 分量）；
 * 3. 结果直接加到 [MapState.panX]/[MapState.panZ]（ClippedMapMesh 中 t = pan + ... 与内容 Yaw 无关，
 *    因此无论内容旋转多少度，内容在基座平面内的位移方向始终等于推动方向在基座平面上的投影）。
 */
fun worldPushToContentPan(pushWorld: Vec3, frameWorldRot: Quat4): Pair<Float, Float> {
    val local = rotate(frameWorldRot.normalized().conjugate(), pushWorld)
    return local.x to local.z
}

/** 经纬度格式化（例：31.237000°N 121.501000°E）。 */
fun formatGeo(lat: Double, lon: Double): String {
    val ns = if (lat >= 0.0) "N" else "S"
    val ew = if (lon >= 0.0) "E" else "W"
    return "%.6f°%s  %.6f°%s".format(kotlin.math.abs(lat), ns, kotlin.math.abs(lon), ew)
}
