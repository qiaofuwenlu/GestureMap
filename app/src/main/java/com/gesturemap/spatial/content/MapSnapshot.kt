package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3

/**
 * 3D 内容的完整可同步状态（标识点局部坐标系下的局部数据）。
 *
 * 约束（2026-12-17 联机定案）：
 * - 只含 3D 可见状态；不包含 UI 窗口/HUD/提示/手部可视化/标识点自身位姿/定位状态等本地状态；
 * - 后续任何新增或修改的「地图/3D 内容」功能，必须同步扩展本快照、协议与主机/观察者应用逻辑。
 */
data class MapSnapshot(
    val basePosX: Float,
    val basePosY: Float,
    val basePosZ: Float,
    val baseRotX: Float,
    val baseRotY: Float,
    val baseRotZ: Float,
    val baseRotW: Float,
    val zoom: Float,
    val contentYawDeg: Float,
    val panX: Float,
    val panZ: Float,
    val posX: Float,
    val posY: Float,
    val posDepth: Float,
    val mapScale: Float,
    val range01: Float,
    val rotXDeg: Float,
    val rotYDeg: Float,
    val rotZDeg: Float,
    val followHead: Boolean,
    val circle: Boolean,
    val renderStyle: RenderStyle,
    val city: CityOption,
    val region: RegionOption
)

/** 捕获当前 3D 状态（主机端每帧调用，写 @Volatile 供发送协程读取）。 */
fun MapState.captureSnapshot(): MapSnapshot = MapSnapshot(
    basePosX = basePos.x,
    basePosY = basePos.y,
    basePosZ = basePos.z,
    baseRotX = baseRot.x,
    baseRotY = baseRot.y,
    baseRotZ = baseRot.z,
    baseRotW = baseRot.w,
    zoom = zoom,
    contentYawDeg = contentYawDeg,
    panX = panX,
    panZ = panZ,
    posX = posX,
    posY = posY,
    posDepth = posDepth,
    mapScale = mapScale,
    range01 = range01,
    rotXDeg = rotXDeg,
    rotYDeg = rotYDeg,
    rotZDeg = rotZDeg,
    followHead = followHead,
    circle = circle,
    renderStyle = renderStyle,
    city = city,
    region = region
)

/** 观察者端应用主机快照：直接写入全部 3D 状态（绕过 readOnly，不改 lastAction / UI 本地状态）。 */
fun MapState.applySnapshot(s: MapSnapshot) {
    basePos = Vec3(s.basePosX, s.basePosY, s.basePosZ)
    baseRot = Quat4(s.baseRotX, s.baseRotY, s.baseRotZ, s.baseRotW).normalized()
    zoom = s.zoom
    contentYawDeg = s.contentYawDeg
    panX = s.panX
    panZ = s.panZ
    posX = s.posX
    posY = s.posY
    posDepth = s.posDepth
    mapScale = s.mapScale
    range01 = s.range01
    rotXDeg = s.rotXDeg
    rotYDeg = s.rotYDeg
    rotZDeg = s.rotZDeg
    followHead = s.followHead
    circle = s.circle
    renderStyle = s.renderStyle
    city = s.city
    region = s.region
}
