package com.gesturemap.spatial.content

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import com.gesturemap.spatial.gesture.HandFrame
import com.gesturemap.spatial.gesture.HandJointId
import com.gesturemap.spatial.gesture.MarkerLocator
import com.gesturemap.spatial.gesture.PalmRingHandSource
import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.RealHandSource
import com.gesturemap.spatial.gesture.RealHeadPoseSource
import com.gesturemap.spatial.gesture.TrackedHand
import com.gesturemap.spatial.gesture.TwoPalmCloseGesture
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromBasis
import com.gesturemap.spatial.gesture.quatFromEulerUnity
import com.gesturemap.spatial.gesture.rotate
import com.gesturemap.spatial.gesture.slot.BindingKey
import com.gesturemap.spatial.gesture.slot.ControlId
import com.gesturemap.spatial.gesture.slot.Operator
import com.gesturemap.spatial.gesture.slot.SlotPanelPose
import com.gesturemap.spatial.net.LanCoopSession
import com.gesturemap.spatial.net.NetRole
import com.gesturemap.spatial.platform.AppContext
import com.gesturemap.spatial.window.HelpWindowHost
import com.gesturemap.spatial.window.MapWindowHost
import com.gesturemap.spatial.window.OperationGuideWindowHost
import com.gesturemap.spatial.window.WindowDragController
import com.gesturemap.spatial.window.WindowPose
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlinx.coroutines.delay

private const val TAG = "GestureMap"
private const val MAP_ASSET = "asset://maps/lujiazui.glb"

private const val WINDOW_ID = "main_window"
private const val HELP_WINDOW_ID = "help_window"
private const val OPERATION_GUIDE_ID = "operation_guide"
private const val STATUS_ID = "map_status"
private const val POI_ID = "poi_card"
private const val MARKER_HAND_ID = "marker_hand"
private const val HUD_ID = "hud"

/** 地标 POI 卡片显示缩放与离地高度（地图本地米）。 */
private const val POI_SCALE = 0.55f
private const val POI_LABEL_HEIGHT_LOCAL = 460f
private const val LOCATED_MARKER_HAND_SCALE = 0.58f
private const val LOCATING_MARKER_HAND_SCALE = 0.78f

/**
 * 标识点手背定位图的「水平放置」姿态（相对标识点锚点 local 空间）：
 * - 面板 +Y（图片顶部/指尖/箭头方向）→ 锚点 -Z（锚点正向/前方，定位时 = 拇指→食指方向）；
 * - 面板 +Z（面板法线）→ 锚点 +Y（朝上，水平放置，不再竖直朝向用户）；
 * - 面板 +X → 锚点 +X（保持右手系 x×y=z）。
 * 因为面板挂在 markerRoot 下并使用固定局部姿态，它会随锚点位置移动、随锚点旋转而旋转。
 */
private val MARKER_HAND_FLAT_ROT: Quat4 = quatFromBasis(
    Vec3(1f, 0f, 0f),
    Vec3(0f, 0f, -1f),
    Vec3(0f, 1f, 0f)
).normalized()
private const val LABEL_ID = "slot_label"
private const val FOLLOW_HINT_ID = "follow_hint"
private const val BOTTOM_HINT_ID = "bottom_hint"
private const val LOCATE_NOTICE_ID = "locate_notice"

/** 调试用：启动即打开主界面（布局/截图验证），提交前改回 false。 */
private const val DEBUG_OPEN_WINDOW_AT_START = false

/** 调试用：启动即偏移到陆家嘴以外查看无限程序化城市（验证截图用），提交前必须改回 false。 */
private const val DEBUG_VIEW_PROC_CITY = false

/** 调试用：强制显示右上角跟随提示（验证截图用），提交前必须改回 false。 */
private const val DEBUG_SHOW_FOLLOW_HINT = false

/** 手部帧持有器（数据源回调线程写，帧循环读）。 */
private class HandHolder {
    @Volatile var left: TrackedHand? = null
    @Volatile var right: TrackedHand? = null
}

/** 帧循环内部使用的可变标记（windowOpen 供本地 UI 观察，其余不需要触发 Compose 重组）。 */
private class PageFlags {
    var windowOpen by mutableStateOf(false)
    var controlsHidden = false
    var markerDefaultPlaced = false
    var initialBasePlaced = false
    var operationGuideAutoOpened = false
}

@Composable
fun GestureMapPage() {
    val mapState = remember { MapState() }
    val coop = remember { LanCoopSession() }
    /** 观察者端主机快照平滑（基座位姿；消除 30Hz STATE 的跟随时阶梯感）。 */
    val observerSmoother = remember { ObserverInterpolator() }
    val locator = remember { MarkerLocator() }
    var locating by remember { mutableStateOf(false) }
    var markerLocalized by remember { mutableStateOf(false) }
    var locateNotice by remember { mutableStateOf("") }
    val realSource = remember { RealHandSource() }
    val headSource = remember { RealHeadPoseSource() }
    val handHolder = remember { HandHolder() }
    val flags = remember { PageFlags() }
    /** 主界面拖动：移植 GestureItv 的防抖方案（锚点冻结 + 中位数/低通 + 单帧限幅）。 */
    val mainDrag = remember { WindowDragController(WindowPose.PANEL_W_M, WindowPose.PANEL_H_M, 0.40f, 0.22f) }
    /** 联机说明窗体拖动（独立控制器，局部偏移范围稍大）。 */
    val helpDrag = remember { WindowDragController(WindowPose.HELP_PANEL_W_M, WindowPose.HELP_PANEL_H_M, 0.45f, 0.25f) }
    /** 操作说明窗体拖动（与联机说明同尺寸，独立控制器）。 */
    val operationDrag = remember { WindowDragController(WindowPose.HELP_PANEL_W_M, WindowPose.HELP_PANEL_H_M, 0.45f, 0.25f) }
    var helpOpen by remember { mutableStateOf(false) }
    var operationOpen by remember { mutableStateOf(false) }
    val twoPalmClose = remember { TwoPalmCloseGesture(minHoldNs = 120_000_000L) }
    val slotRuntime = remember {
        SlotControlRuntime(showAllControls = true) { msg -> Log.i("SlotCtr", msg) }
    }
    val slotHud = remember { SlotHudState() }
    val slotViz = remember { HandControlsViz() }
    /** 右手两次开合触发的「跟随锁定」切换请求，由帧循环拿到头显位姿后执行。 */
    val pendingFollowToggle = remember { booleanArrayOf(false) }
    /** 左手两次开合（仅把地图基座移回用户面前）与主界面「复位视图」（额外重置缩放/旋转）请求。 */
    val pendingResetFront = remember { booleanArrayOf(false) }
    val pendingResetViewFront = remember { booleanArrayOf(false) }
    val slotActions = remember(mapState) {
        SlotActions(
            value = { p -> mapState.valueOf(p) },
            range = { p -> mapState.rangeOf(p) },
            apply = { p, v -> mapState.apply(p, v) },
            tap = { action -> if (action == com.gesturemap.spatial.gesture.slot.TapAction.TOGGLE_SHAPE) mapState.toggleShape() },
            leftReset = { pendingResetFront[0] = true },
            toggleFollow = { pendingFollowToggle[0] = true }
        )
    }

    var slotLabelText by remember { mutableStateOf("") }
    val rootHolder = remember { arrayOfNulls<Entity>(1) }
    /** 标识点根节点：所有 3D 内容的父节点（本地对齐到现实同一处，不参与同步）。 */
    val markerRootHolder = remember { arrayOfNulls<Entity>(1) }
    val locateNoticeHolder = remember { arrayOfNulls<Entity>(1) }
    /** 主界面 / 联机说明 / 地图状态 三个面板的实体（状态面板本地 UI，不参与同步）。 */
    val mainWindowHolder = remember { arrayOfNulls<Entity>(1) }
    val helpWindowHolder = remember { arrayOfNulls<Entity>(1) }
    val operationGuideHolder = remember { arrayOfNulls<Entity>(1) }
    val statusHolder = remember { arrayOfNulls<Entity>(1) }
    val poiHolder = remember { arrayOfNulls<Entity>(1) }
    /** 右手手背定位标识面板（挂在 markerRoot 下，水平放置并随锚点位置/旋转；本地 UI 不同步）。 */
    val markerHandHolder = remember { arrayOfNulls<Entity>(1) }
    val mapEntities = remember { MapEntities() }
    /** 当前城市的 3×3 真实地图瓦片（中心瓦片立即加载，周边 8 块逐帧错峰预加载；切换城市销毁旧瓦片）。 */
    val activeTiles = remember { ArrayList<ClippedMapMesh>() }
    val tileQueue = remember { ArrayDeque<Pair<CityOption, Pair<Int, Int>>>() }
    val lastPreloadAtMs = remember { longArrayOf(0L) }
    val activeCityHolder = remember { arrayOfNulls<CityOption>(1) }
    /** 无限程序化城市（陆家嘴烘焙区域之外持续生成新街区/建筑）。 */
    val procCityHolder = remember { arrayOfNulls<ProceduralCityMesh>(1) }
    val hudHolder = remember { arrayOfNulls<Entity>(1) }
    val followHintHolder = remember { arrayOfNulls<Entity>(1) }
    val bottomHintHolder = remember { arrayOfNulls<Entity>(1) }

    // ---------------- 窗口/头部位姿工具（帧循环与 UI 回调共用） ----------------

    fun readHeadLocal(): Pair<Vec3, Quat4>? {
        val root = rootHolder[0] ?: return null
        val hmd = headSource.latest() ?: return null
        val p = root.convertPositionFrom(Vector3(hmd.first.x, hmd.first.y, hmd.first.z), null)
        val q = root.convertRotationFrom(Quat(hmd.second.x, hmd.second.y, hmd.second.z, hmd.second.w), null)
        val pos = Vec3(p.x, p.y, p.z)
        if (pos.length() < 0.2f) return null
        return pos to Quat4(q.x, q.y, q.z, q.w)
    }

    fun applyEntityPose(entity: Entity, pose: SlotPanelPose, scale: Float) {
        entity.components[TransformComponent::class.java]?.apply {
            position = Vector3(pose.position.x, pose.position.y, pose.position.z)
            quaternion = Quat(pose.rotation.x, pose.rotation.y, pose.rotation.z, pose.rotation.w)
            scaleVector = Vector3(scale, scale, scale)
        }
    }

    fun parkEntity(entity: Entity?) {
        entity?.components?.get(TransformComponent::class.java)?.position =
            Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
    }

    /** 给 3D 网格挂「按 UI 元素排序」负偏置，保证 2D 面板（状态面板/主界面/说明窗体）不被 3D 遮挡。 */
    fun markBehindUi(entity: Entity?) {
        entity ?: return
        runCatching {
            entity.components.set(SortAsUIElementComponent(-0.5f))
        }.onFailure { Log.w(TAG, "SortAsUIElement attach failed", it) }
    }

    /** 首次摆放窗体（以当前头部位姿为固定锚点）；头显位姿不可用返回 false。 */
    fun placeWindowAtHead(
        drag: WindowDragController,
        entity: Entity?,
        compute: (Vec3, Quat4) -> SlotPanelPose,
        scale: Float
    ): Boolean {
        entity ?: return false
        val head = readHeadLocal() ?: return false
        val pose = compute(head.first, head.second)
        drag.open(pose)
        applyEntityPose(entity, pose, scale)
        return true
    }

    /** 每帧推进窗体拖动（含单帧限幅与到位死区）；未移动时保持固定位姿。 */
    fun stepWindowDrag(drag: WindowDragController, entity: Entity?, scale: Float) {
        entity ?: return
        val head = readHeadLocal() ?: return
        val pose = drag.step(head.first, head.second) ?: return
        applyEntityPose(entity, pose, scale)
    }

    /** 操作说明窗体：主界面关闭时也常驻可见/可拖，未摆放时按当前头显位姿补摆。 */
    fun stepOperationGuideWindow() {
        if (!operationOpen) return
        if (operationDrag.pose == null) {
            placeWindowAtHead(
                operationDrag, operationGuideHolder[0], WindowPose::computeHelp, WindowPose.HELP_SCALE
            )
        }
        stepWindowDrag(operationDrag, operationGuideHolder[0], WindowPose.HELP_SCALE)
    }

    /** 关闭联机说明窗体（只收起说明窗，不影响主界面）。 */
    fun closeHelp() {
        if (!helpOpen) return
        helpOpen = false
        helpDrag.clear()
        parkEntity(helpWindowHolder[0])
        Log.i(TAG, "help window closed")
    }

    /** 打开联机说明窗体（纯本地 UI，不参与联机同步；仅主界面打开时可打开）。 */
    fun openHelp() {
        if (!flags.windowOpen) return
        if (operationOpen) {
            operationOpen = false
            operationDrag.clear()
            parkEntity(operationGuideHolder[0])
        }
        val placed = placeWindowAtHead(
            helpDrag, helpWindowHolder[0], WindowPose::computeHelp, WindowPose.HELP_SCALE
        )
        helpOpen = true
        mapState.lastAction = if (placed) "联机说明已打开" else "联机说明已打开，等待头显位姿"
        Log.i(TAG, "help window open placed=$placed")
    }

    /** 关闭操作说明窗体（纯本地 UI，不参与联机同步）。 */
    fun closeOperationGuide() {
        if (!operationOpen) return
        operationOpen = false
        operationDrag.clear()
        parkEntity(operationGuideHolder[0])
        Log.i(TAG, "operation guide closed")
    }

    /** 打开操作说明窗体（主界面按钮或启动默认展示；纯本地 UI，不参与联机同步）。 */
    fun openOperationGuide(announce: Boolean = true) {
        if (helpOpen) {
            helpOpen = false
            helpDrag.clear()
            parkEntity(helpWindowHolder[0])
        }
        val placed = placeWindowAtHead(
            operationDrag, operationGuideHolder[0], WindowPose::computeHelp, WindowPose.HELP_SCALE
        )
        operationOpen = true
        if (announce) {
            mapState.lastAction = if (placed) "操作说明已打开" else "操作说明已打开，等待头显位姿"
        }
        Log.i(TAG, "operation guide open placed=$placed")
    }

    fun openWindow(nowMs: Long) {
        flags.operationGuideAutoOpened = true
        closeOperationGuide()
        flags.windowOpen = true
        val placed = placeWindowAtHead(
            mainDrag, mainWindowHolder[0], WindowPose::compute, WindowPose.SCALE
        )
        slotRuntime.reset()
        slotViz.update(emptyList(), null, null, "")
        mapState.lastAction = if (placed) "主界面已打开（手部控制暂停）" else "主界面已打开，等待头显位姿"
        slotHud.update(nowMs, realSource.handAvailable)
        Log.i(TAG, "window open placed=$placed")
    }

    fun closeWindow(nowMs: Long) {
        flags.windowOpen = false
        mainDrag.clear()
        parkEntity(mainWindowHolder[0])
        closeHelp()
        closeOperationGuide()
        mapState.lastAction = "主界面已收起（手部控制恢复）"
        slotRuntime.reset()
        slotHud.showTransient("主界面已收起：双手合十可再打开", nowMs)
        Log.i(TAG, "window closed")
    }

    /**
     * 地图状态面板：固定在地图基座顶面中心上方 [WindowPose.STATUS_ABOVE_M]（世界竖直上方），
     * 每帧朝向用户；纯本地 UI，不参与联机同步。
     */
    fun placeStatusPanel() {
        val status = statusHolder[0] ?: return
        val tf = status.components[TransformComponent::class.java] ?: return
        val frameTf = mapEntities.frame?.components?.get(TransformComponent::class.java) ?: return
        val markerTf = markerRootHolder[0]?.components?.get(TransformComponent::class.java)
        val mp = if (markerTf != null) {
            Vec3(markerTf.position.x, markerTf.position.y, markerTf.position.z)
        } else {
            Vec3.ZERO
        }
        val mq = if (markerTf != null) {
            Quat4(
                markerTf.quaternion.x, markerTf.quaternion.y,
                markerTf.quaternion.z, markerTf.quaternion.w
            ).normalized()
        } else {
            Quat4(0f, 0f, 0f, 1f)
        }
        // 基座顶面中心 = frame 原点（base 在 frame 原点、顶面 y=0），经标识点旋转移到 content 根空间
        val framePos = Vec3(frameTf.position.x, frameTf.position.y, frameTf.position.z)
        val baseCenter = mp + rotate(mq, framePos)
        val pos = baseCenter + Vec3(0f, WindowPose.STATUS_ABOVE_M, 0f)
        val fallback = Quat4(0f, 0f, 0f, 1f)
        val rot = readHeadLocal()?.let { WindowPose.faceHead(pos, it.first, fallback) } ?: fallback
        tf.position = Vector3(pos.x, pos.y, pos.z)
        tf.quaternion = Quat(rot.x, rot.y, rot.z, rot.w)
        tf.scaleVector = Vector3(WindowPose.STATUS_SCALE, WindowPose.STATUS_SCALE, WindowPose.STATUS_SCALE)
    }

    /**
     * 地标 POI 卡片：显示在当前聚焦地标正上方（本地 UI，不参与同步；region=ALL 时 park）。
     * 地标聚焦把地标移到视口中心（仅受 panX/panZ 影响），因此卡片位置 =
     * frame 局部 (panX, zoom·POI_LABEL_HEIGHT_LOCAL, panZ) 经 frame 缩放/位姿与标识点变换到 content 空间。
     */
    fun placePoiCard() {
        val card = poiHolder[0] ?: return
        val tf = card.components[TransformComponent::class.java] ?: return
        val region = mapState.region
        val frameTf = mapEntities.frame?.components?.get(TransformComponent::class.java)
        if (region == RegionOption.ALL || frameTf == null) {
            parkEntity(card)
            return
        }
        val frameScale = MapState.MAP_SCALE * mapState.mapScale
        val localPoint = Vec3(
            mapState.panX * frameScale,
            mapState.zoom * POI_LABEL_HEIGHT_LOCAL * frameScale,
            mapState.panZ * frameScale
        )
        val frameQ = Quat4(
            frameTf.quaternion.x, frameTf.quaternion.y,
            frameTf.quaternion.z, frameTf.quaternion.w
        ).normalized()
        val framePos = Vec3(frameTf.position.x, frameTf.position.y, frameTf.position.z)
        val markerTf = markerRootHolder[0]?.components?.get(TransformComponent::class.java)
        val mp = if (markerTf != null) {
            Vec3(markerTf.position.x, markerTf.position.y, markerTf.position.z)
        } else {
            Vec3.ZERO
        }
        val mq = if (markerTf != null) {
            Quat4(
                markerTf.quaternion.x, markerTf.quaternion.y,
                markerTf.quaternion.z, markerTf.quaternion.w
            ).normalized()
        } else {
            Quat4(0f, 0f, 0f, 1f)
        }
        val pos = mp + rotate(mq, framePos + rotate(frameQ, localPoint))
        val fallback = Quat4(0f, 0f, 0f, 1f)
        val rot = readHeadLocal()?.let { WindowPose.faceHead(pos, it.first, fallback) } ?: fallback
        tf.position = Vector3(pos.x, pos.y, pos.z)
        tf.quaternion = Quat(rot.x, rot.y, rot.z, rot.w)
        tf.scaleVector = Vector3(POI_SCALE, POI_SCALE, POI_SCALE)
    }

    /** Stage 全局坐标下的方向向量 → SpatialView content 根局部空间（用两点差值消除平移）。 */
    fun stageDirToContent(v: Vec3): Vec3 {
        val root = rootHolder[0] ?: return v
        if (v.isNearZero()) return Vec3.ZERO
        val a = root.convertPositionFrom(Vector3(0f, 0f, 0f), null)
        val b = root.convertPositionFrom(Vector3(v.x, v.y, v.z), null)
        return Vec3(b.x - a.x, b.y - a.y, b.z - a.z)
    }

    /** frame 本地 → content 根空间的旋转（标识点旋转 × frame 整图旋转）。 */
    fun frameWorldRotation(): Quat4 {
        val markerTf = markerRootHolder[0]?.components?.get(TransformComponent::class.java)
        val frameTf = mapEntities.frame?.components?.get(TransformComponent::class.java)
        val mq = if (markerTf != null) {
            Quat4(
                markerTf.quaternion.x, markerTf.quaternion.y,
                markerTf.quaternion.z, markerTf.quaternion.w
            ).normalized()
        } else {
            Quat4(0f, 0f, 0f, 1f)
        }
        val fq = if (frameTf != null) {
            Quat4(
                frameTf.quaternion.x, frameTf.quaternion.y,
                frameTf.quaternion.z, frameTf.quaternion.w
            ).normalized()
        } else {
            Quat4(0f, 0f, 0f, 1f)
        }
        return (mq * fq).normalized()
    }

    fun placeHud() {
        val hud = hudHolder[0] ?: return
        val head = readHeadLocal() ?: return
        val localOffset = rotate(head.second, Vec3(-0.20f, 0.16f, -0.55f))
        val p = head.first + localOffset
        hud.components[TransformComponent::class.java]?.apply {
            position = Vector3(p.x, p.y, p.z)
            quaternion = Quat(head.second.x, head.second.y, head.second.z, head.second.w)
            scaleVector = Vector3(1f, 1f, 1f)
        }
    }

    /** 跟随提示（右上角，与 GestureItv 同构）：跟随开启时显示，挂在头部右上方随头移动。 */
    fun placeFollowHint() {
        val hint = followHintHolder[0] ?: return
        val head = readHeadLocal() ?: return
        val localOffset = rotate(head.second, Vec3(0.20f, 0.16f, -0.55f))
        val p = head.first + localOffset
        hint.components[TransformComponent::class.java]?.apply {
            position = Vector3(p.x, p.y, p.z)
            quaternion = Quat(head.second.x, head.second.y, head.second.z, head.second.w)
            scaleVector = Vector3(1f, 1f, 1f)
        }
    }

    /** 视野下方提示：主界面未打开且不在定位时显示「双掌合拢打开配置窗体」。 */
    fun placeBottomHint() {
        val hint = bottomHintHolder[0] ?: return
        val tf = hint.components[TransformComponent::class.java] ?: return
        if (flags.windowOpen || locating) {
            tf.position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
            return
        }
        val head = readHeadLocal() ?: return
        val p = head.first + rotate(head.second, Vec3(0f, -0.30f, -0.55f))
        tf.position = Vector3(p.x, p.y, p.z)
        tf.quaternion = Quat(head.second.x, head.second.y, head.second.z, head.second.w)
        tf.scaleVector = Vector3(1f, 1f, 1f)
    }

    /** 把 Stage 全局坐标的手部关节位置转换到 SpatialView content 局部（标识点父空间）。 */
    fun stageToContent(v: Vec3?): Vec3? {
        v ?: return null
        val root = rootHolder[0] ?: return null
        val p = root.convertPositionFrom(Vector3(v.x, v.y, v.z), null)
        return Vec3(p.x, p.y, p.z)
    }

    /**
     * 读取"标识点局部坐标系"下的头部位姿：跟随（follow）在标识点局部空间内计算，
     * 保证标识点被手势定位到非恒等位姿后，跟随移动仍然正确。
     */
    fun readHeadInMarkerLocal(): Pair<Vec3, Quat4>? {
        val head = readHeadLocal() ?: return null
        val marker = markerRootHolder[0] ?: return head
        val tf = marker.components[TransformComponent::class.java] ?: return head
        val mp = Vec3(tf.position.x, tf.position.y, tf.position.z)
        val mq = Quat4(tf.quaternion.x, tf.quaternion.y, tf.quaternion.z, tf.quaternion.w).normalized()
        val inv = mq.conjugate()
        val p = rotate(inv, head.first - mp)
        val q = (inv * head.second).normalized()
        return p to q
    }

    /** 定位提示面板：定位中摆在头前，其余时间 park 到远处（本地 UI，不参与同步）。 */
    fun placeLocateNotice() {
        val notice = locateNoticeHolder[0] ?: return
        val tf = notice.components[TransformComponent::class.java] ?: return
        if (!locating) {
            tf.position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
            return
        }
        val head = readHeadLocal() ?: return
        val p = head.first + rotate(head.second, Vec3(0f, 0.36f, -0.85f))
        tf.position = Vector3(p.x, p.y, p.z)
        tf.quaternion = Quat(head.second.x, head.second.y, head.second.z, head.second.w)
        tf.scaleVector = Vector3(1f, 1f, 1f)
    }

    /**
     * 右手手背定位标识（2026-12-17 用户要求）：
     * - 它代表锚点本身：挂在 markerRoot 下、水平放置，**不再实时朝向用户**；
     * - 位置与旋转完全跟随 markerRoot（定位中 markerRoot 实时跟随右拇指位置与拇指→食指朝向；
     *   定位完成后停在标识点位姿），所以不同用户能通过它的朝向/位置判断是否对齐成功；
     * - 未定位且不在定位中时移到本地远处隐藏。本地 UI，不参与同步。
     */
    fun placeMarkerHand() {
        val panel = markerHandHolder[0] ?: return
        val tf = panel.components[TransformComponent::class.java] ?: return
        // 定位过程中 locator 首次拿到右拇指/食指就设置 markerLocalized（预览锚点）；
        // 未获得有效锚点前不显示，避免手背标识停在旧位置/原点误导。
        if (!markerLocalized) {
            tf.position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
            return
        }
        val markerTf = markerRootHolder[0]?.components?.get(TransformComponent::class.java) ?: return
        val mp = Vec3(markerTf.position.x, markerTf.position.y, markerTf.position.z)
        val mq = Quat4(
            markerTf.quaternion.x, markerTf.quaternion.y,
            markerTf.quaternion.z, markerTf.quaternion.w
        ).normalized()
        // 位置 = 锚点位置 + 锚点局部上移 2cm；旋转 = 锚点旋转 × 水平平躺姿态
        val pos = mp + rotate(mq, Vec3(0f, 0.02f, 0f))
        val rot = (mq * MARKER_HAND_FLAT_ROT).normalized()
        val scale = if (locating) LOCATING_MARKER_HAND_SCALE else LOCATED_MARKER_HAND_SCALE
        tf.position = Vector3(pos.x, pos.y, pos.z)
        tf.quaternion = Quat(rot.x, rot.y, rot.z, rot.w)
        tf.scaleVector = Vector3(scale, scale, scale)
    }

    /** 进入标识点手势定位模式（右拇指位置 + 食指方向，左食指尖靠近右拇指确认，10s 超时）。 */
    fun startLocate(nowNs: Long) {
        if (locating) return
        if (flags.windowOpen) closeWindow(SystemClock.elapsedRealtime())
        closeOperationGuide()
        locating = true
        locator.start(nowNs)
        twoPalmClose.reset()
        flags.controlsHidden = false
        slotRuntime.reset()
        slotViz.update(emptyList(), null, null, "")
        slotHud.setActive(null, "")
        slotLabelText = ""
        locateNotice = "正在使用手势定位…"
        mapState.lastAction =
            "正在定位标识点：右手拇指放标识点、食指指向正方向，左手食指尖靠近右拇指确认"
        Log.i(TAG, "marker locate start")
    }

    /** 某城市某瓦片（dx,dz ∈ {-1,0,1}）的网格/图集资源路径；中心 (0,0) 沿用原高精度资源。 */
    fun tileBinAsset(city: CityOption, dx: Int, dz: Int): String =
        if (dx == 0 && dz == 0) city.binAsset else "maps/tiles/${city.id}_t${dx}_${dz}_mesh.bin"

    fun tileAtlasAsset(city: CityOption, dx: Int, dz: Int): String =
        if (dx == 0 && dz == 0) city.atlasAsset else "maps/tiles/${city.id}_t${dx}_${dz}_atlas.png"

    /** 创建一块城市地图瓦片并挂到 frame 下（主线程）；所有瓦片共用城市中心局部坐标系。 */
    fun createTileMesh(city: CityOption, dx: Int, dz: Int): ClippedMapMesh? {
        val frame = mapEntities.frame ?: return null
        return try {
            val t0 = System.nanoTime()
            val m = ClippedMapMesh(
                AppContext.app,
                tileBinAsset(city, dx, dz),
                tileAtlasAsset(city, dx, dz),
                "ClippedMap_${city.id}_t${dx}_${dz}"
            )
            val ent = m.create() ?: return null
            markBehindUi(ent)
            frame.addChild(ent)
            Log.i(
                TAG,
                "tile loaded: ${city.id}_t${dx}_${dz} in ${(System.nanoTime() - t0) / 1_000_000L} ms"
            )
            m
        } catch (e: Exception) {
            Log.e(TAG, "tile load failed: ${city.id}_t${dx}_${dz}", e)
            null
        }
    }

    fun destroyActiveTiles() {
        for (m in activeTiles) {
            runCatching { m.entity?.destroy() }
        }
        activeTiles.clear()
        tileQueue.clear()
    }

    /** 加载指定城市的中心瓦片（立即）并把周边 8 块放入后台预加载队列。 */
    fun loadCityTiles(city: CityOption): Boolean {
        destroyActiveTiles()
        val center = createTileMesh(city, 0, 0)
        if (center != null) activeTiles.add(center)
        // 周边 8 块：按离中心由近到远排队（错峰预加载，避免一次性卡顿）
        val offsets = ArrayList<Pair<Int, Int>>()
        for (dz in -1..1) for (dx in -1..1) if (dx != 0 || dz != 0) offsets.add(dx to dz)
        offsets.sortWith(compareBy<Pair<Int, Int>> { it.first * it.first + it.second * it.second }
            .thenBy { it.first }.thenBy { it.second })
        for (o in offsets) tileQueue.add(city to o)
        activeCityHolder[0] = city
        mapEntities.content = center?.entity
        lastPreloadAtMs[0] = SystemClock.elapsedRealtime()
        return center != null
    }

    /** 每帧调用：错峰预加载下一块周边瓦片（间隔 450ms，后台预生成周边模型的同时避免主线程长时间阻塞）。 */
    fun preloadNextTile(nowMs: Long) {
        if (tileQueue.isEmpty()) return
        if (nowMs - lastPreloadAtMs[0] < 450L) return
        val city = activeCityHolder[0] ?: return
        val (qCity, off) = tileQueue.removeFirst()
        if (qCity != city) return
        lastPreloadAtMs[0] = nowMs
        createTileMesh(qCity, off.first, off.second)?.let { activeTiles.add(it) }
    }

    /** 每帧更新当前城市所有已加载瓦片的视口裁剪（离开视口的瓦片在内部快速清空跳过）。 */
    fun updateActiveCityTiles(st: MapState) {
        for (i in 0 until activeTiles.size) {
            activeTiles[i].updateIfChanged(st)
        }
    }

    /** 检测 mapState.city 变化并切换可见的裁剪地图（主机与观察者都走这里，保证同步）。 */
    fun switchCityIfNeeded() {
        val desired = mapState.city
        if (activeCityHolder[0] == desired) return
        if (mapEntities.frame == null) return
        val ok = loadCityTiles(desired)
        if (ok) {
            mapState.lastAction = "已切换：${desired.label}"
            Log.i(TAG, "city switched: ${desired.id} (3x3 tiles)")
        } else {
            mapState.lastAction = "城市加载失败：${desired.label}"
            Log.e(TAG, "city switch failed: ${desired.id}")
        }
    }

    // ---------------- 生命周期：手部 / 头部数据源 ----------------

    LaunchedEffect(Unit) {
        realSource.start { frame ->
            handHolder.left = frame.left
            handHolder.right = frame.right
        }
        try {
            while (true) {
                realSource.watchdog(SystemClock.elapsedRealtime())
                delay(500)
            }
        } finally {
            realSource.stop()
            handHolder.left = null
            handHolder.right = null
        }
    }

    DisposableEffect(Unit) {
        headSource.start()
        onDispose {
            runCatching { headSource.stop() }
            runCatching { coop.close() }
        }
    }

    // ---------------- 每帧循环：手势判定 + 地图/窗口应用 ----------------

    LaunchedEffect(Unit) {
        var lastNs = 0L
        var loggedUnavailable = false
        var lastRole: NetRole? = null
        // 调试开关：true 时启动即打开主界面（用于无手部合十时的截图/布局验证），提交前必须改回 false。
        var debugAutoOpened = false
        while (true) {
            withFrameNanos { }
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val nowMs = SystemClock.elapsedRealtime()
            val dt = if (lastNs == 0L) 0f else ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
            lastNs = nowNs

            // 联机角色：观察者只读；观察者在主线程帧循环内应用主机快照（早于本帧任何变换应用）
            val role = coop.role
            mapState.readOnly = (role == NetRole.OBSERVER)
            if (role != lastRole) {
                if (role != NetRole.OBSERVER) observerSmoother.reset()
                when (role) {
                    NetRole.OBSERVER ->
                        slotHud.showTransient("观察者模式：仅可查看（退出联机可恢复操作）", nowMs, 3200L)
                    NetRole.IDLE ->
                        if (lastRole == NetRole.OBSERVER || lastRole == NetRole.HOST || lastRole == NetRole.SEARCHING) {
                            slotHud.showTransient("已退出联机：恢复本地操作", nowMs, 2200L)
                        }
                    else -> Unit
                }
                lastRole = role
            }
            if (role == NetRole.OBSERVER) {
                coop.consumeRemoteSnapshot()?.let { observerSmoother.push(it) }
                observerSmoother.step(dt)?.let { mapState.applySnapshot(it) }
            }
            // 初始默认摆放（2026-12-17 用户要求）：
            // 1) 标识点先放到设备下方 1m、水平朝向与设备一致（defaultMarkerPose）；
            // 2) 主机再相对标识点把地图基座摆到面前 1.5m、低于设备 50cm（即标识点局部：前方 1.5m、上方 0.5m）；
            // 这样在定位标识点时，标识点跟随右手，基座仍位于右手前方 1.5m、上方 0.5m 的视野内（不会跑到身后）。
            if (!flags.markerDefaultPlaced && mapEntities.frame != null && !locating) {
                val headLocal = readHeadLocal()
                if (headLocal != null) {
                    val (markerPos, markerRot) = defaultMarkerPose(headLocal.first, headLocal.second)
                    markerRootHolder[0]?.components?.get(TransformComponent::class.java)?.apply {
                        position = Vector3(markerPos.x, markerPos.y, markerPos.z)
                        quaternion = Quat(markerRot.x, markerRot.y, markerRot.z, markerRot.w)
                    }
                    flags.markerDefaultPlaced = true
                    Log.i(TAG, "initial marker placed pos=$markerPos rot=$markerRot")
                    if (!flags.initialBasePlaced && role != NetRole.OBSERVER) {
                        val head = readHeadInMarkerLocal()
                        if (head != null) {
                            flags.initialBasePlaced = true
                            mapState.placeBaseAtUserFront(head.first, head.second)
                            Log.i(TAG, "initial base placed pos=${mapState.basePos} rot=${mapState.baseRot}")
                        }
                    }
                }
            }
            // 城市切换（主机的 selectCity 会随快照同步到观察者，这里统一切换实际渲染网格）
            switchCityIfNeeded()
            // 周边 8 块真实地图瓦片错峰预加载（每次最多一块，防止主线程卡顿）
            preloadNextTile(nowMs)

            val left = handHolder.left
            val right = handHolder.right
            headSource.watchdog(nowMs)

            if (!realSource.handAvailable && !loggedUnavailable) {
                loggedUnavailable = true
                slotHud.showTransient("手部追踪不可用：请检查 HAND_TRACKING 权限", nowMs, 4000L)
            } else if (realSource.handAvailable) {
                loggedUnavailable = false
            }

            if (DEBUG_OPEN_WINDOW_AT_START && !debugAutoOpened && mapEntities.content != null) {
                debugAutoOpened = true
                openWindow(nowMs)
            }

            // 启动时默认在用户面前展示操作说明窗体（仅一次；头显位姿未就绪时逐帧重试）
            if (!flags.operationGuideAutoOpened && !flags.windowOpen && !locating &&
                operationGuideHolder[0] != null && mapEntities.frame != null &&
                readHeadLocal() != null
            ) {
                flags.operationGuideAutoOpened = true
                openOperationGuide(announce = false)
            }
            // 操作说明窗体在主界面关闭/观察者/定位期间都可保持显示并被拖动
            stepOperationGuideWindow()

            // 0) 双手合十：开/关主界面（拖动标题栏时不触发；定位标识点期间暂停）
            if (!locating) {
                val toggle = twoPalmClose.update(HandFrame(left, right), nowNs)
                if (toggle && !mainDrag.dragging && !helpDrag.dragging && !operationDrag.dragging) {
                    if (flags.windowOpen) closeWindow(nowMs) else openWindow(nowMs)
                }
            }

            // 0.1) 右手两次开合：切换 3D 内容跟随锁定（仅非观察者；头部位姿在标识点局部空间计算）
            if (pendingFollowToggle[0]) {
                pendingFollowToggle[0] = false
                if (role != NetRole.OBSERVER && !locating) {
                    if (mapState.followHead) {
                        mapState.disableFollow()
                        slotHud.showTransient("跟随已关闭：地图固定在当前空间位置", nowMs)
                    } else {
                        val head = readHeadInMarkerLocal()
                        if (head != null) {
                            mapState.enableFollow(head.first, head.second)
                            slotHud.showTransient("跟随已开启：地图随头部移动", nowMs)
                        } else {
                            mapState.lastAction = "跟随开启失败：头显位姿不可用"
                        }
                    }
                }
            }
            if (role != NetRole.OBSERVER && !locating && mapState.followHead) {
                readHeadInMarkerLocal()?.let { mapState.updateFollow(it.first, it.second) }
            }

            // 0.2) 复位请求：左手两次开合=仅基座位置回到用户面前；主界面「复位视图」=额外重置缩放与旋转
            if (pendingResetFront[0] || pendingResetViewFront[0]) {
                val fullReset = pendingResetViewFront[0]
                pendingResetFront[0] = false
                pendingResetViewFront[0] = false
                if (role != NetRole.OBSERVER && !locating) {
                    val head = readHeadInMarkerLocal()
                    if (head != null) {
                        if (fullReset) {
                            mapState.resetViewToUserFront(head.first, head.second)
                            slotHud.showTransient("视图已复位：地图基座已移至面前", nowMs)
                        } else {
                            mapState.resetBaseToUserFront(head.first, head.second)
                            slotHud.showTransient("地图基座已重置到面前", nowMs)
                        }
                        Log.i(TAG, "reset front full=$fullReset basePos=${mapState.basePos}")
                    } else {
                        mapState.lastAction = "重置失败：头显位姿不可用"
                    }
                }
            }

            // 1) HUD / 跟随提示 / 定位提示跟随头部；地图状态面板跟随基座上方 50cm
            placeHud()
            placeFollowHint()
            placeBottomHint()
            placeLocateNotice()
            placeMarkerHand()
            placeStatusPanel()
            placePoiCard()

            // 1.5) 标识点手势定位（本地操作，不参与同步）
            if (locating) {
                if (!flags.controlsHidden) {
                    flags.controlsHidden = true
                    slotRuntime.reset()
                    slotViz.update(emptyList(), null, null, "")
                    slotHud.setActive(null, "")
                    slotLabelText = ""
                }
                val thumb = stageToContent(right?.joint(HandJointId.THUMB_TIP))
                val indexTip = stageToContent(right?.joint(HandJointId.INDEX_TIP))
                val leftIndexTip = stageToContent(left?.joint(HandJointId.INDEX_TIP))
                val res = locator.update(thumb, indexTip, leftIndexTip, nowNs)
                if (res.position != null && res.yawDeg != null) {
                    val mq = quatFromEulerUnity(0f, res.yawDeg, 0f)
                    markerRootHolder[0]?.components?.get(TransformComponent::class.java)?.apply {
                        position = Vector3(res.position.x, res.position.y, res.position.z)
                        quaternion = Quat(mq.x, mq.y, mq.z, mq.w)
                    }
                    markerLocalized = true
                }
                val notice = buildString {
                    append("跟踪右手拇指指尖，方向指向右手食指指尖；左手食指尖靠近右手拇指尖确认。")
                    if (thumb == null || indexTip == null) append("\n请抬起并保持右手可见")
                    append("\n剩余时间：").append(res.remainingSec).append(" 秒")
                }
                if (locator.active && locateNotice != notice) locateNotice = notice
                if (res.confirmed) {
                    locating = false
                    locator.stop()
                    locateNotice = ""
                    slotHud.showTransient("标识点定位完成", nowMs, 1800L)
                    mapState.lastAction = "标识点定位完成"
                    Log.i(TAG, "marker locate confirmed")
                } else if (res.timedOut) {
                    locating = false
                    locator.stop()
                    locateNotice = ""
                    slotHud.showTransient("定位超时：保留当前标识点位姿", nowMs, 2200L)
                    mapState.lastAction = "定位超时（保留最后标识点位姿）"
                    Log.i(TAG, "marker locate timeout")
                }
                slotHud.update(nowMs, realSource.handAvailable)
                placeLocateNotice()
                applyMapTransform(mapEntities, mapState)
                updateActiveCityTiles(mapState)
                procCityHolder[0]?.updateIfChanged(mapState)
                if (role == NetRole.HOST) coop.publishLocalSnapshot(mapState.captureSnapshot())
                continue
            }

            // 2) 主界面打开：手部控制停用，只做窗口位姿/拖动
            if (flags.windowOpen) {
                if (mainDrag.pose == null) {
                    placeWindowAtHead(mainDrag, mainWindowHolder[0], WindowPose::compute, WindowPose.SCALE)
                }
                stepWindowDrag(mainDrag, mainWindowHolder[0], WindowPose.SCALE)
                if (helpOpen) {
                    if (helpDrag.pose == null) {
                        placeWindowAtHead(
                            helpDrag, helpWindowHolder[0], WindowPose::computeHelp, WindowPose.HELP_SCALE
                        )
                    }
                    stepWindowDrag(helpDrag, helpWindowHolder[0], WindowPose.HELP_SCALE)
                }
                if (!flags.controlsHidden) {
                    flags.controlsHidden = true
                    slotRuntime.reset()
                    slotViz.update(emptyList(), null, null, "")
                    slotHud.setActive(null, "")
                    slotLabelText = ""
                }
                // 主界面打开期间也要推进 HUD 计时，避免瞬时提示过期后仍停留在画面上
                slotHud.update(nowMs, realSource.handAvailable)
                applyMapTransform(mapEntities, mapState)
                updateActiveCityTiles(mapState)
                procCityHolder[0]?.updateIfChanged(mapState)
                if (role == NetRole.HOST) coop.publishLocalSnapshot(mapState.captureSnapshot())
                continue
            }

            // 2.5) 观察者：禁止所有地图编辑手势（只显示只读内容）；本地 UI/定位/退出不受影响
            if (role == NetRole.OBSERVER) {
                if (!flags.controlsHidden) {
                    flags.controlsHidden = true
                    slotRuntime.reset()
                    slotViz.update(emptyList(), null, null, "")
                    slotHud.setActive(null, "")
                    slotLabelText = ""
                }
                slotHud.update(nowMs, realSource.handAvailable)
                applyMapTransform(mapEntities, mapState)
                updateActiveCityTiles(mapState)
                procCityHolder[0]?.updateIfChanged(mapState)
                continue
            }
            flags.controlsHidden = false

            // 3) 手部槽位控制
            val result = slotRuntime.tick(left, right, nowNs, nowMs, slotActions)

            // 3.1 虚拟摇杆：按手指推动的「世界坐标方向」平移内容，速度 = 每秒 15% 当前显示尺寸。
            //     推动向量经 content 根空间 → 基座平面投影 → frame 本地 panX/panZ；
            //     与基座/整图旋转、倾角、内容 Yaw 无关（推向我后方=内容朝我后方移动）。
            val joy = result.joystick
            if (joy != null && result.owner == BindingKey(ControlId.L_PALM, Operator.INDEX)) {
                val speedLocal = mapState.joystickSpeedLocalM
                val pushContent = stageDirToContent(joy.vec)
                val (px, pz) = worldPushToContentPan(pushContent, frameWorldRotation())
                mapState.panX += px * speedLocal * dt
                mapState.panZ += pz * speedLocal * dt
            }

            if (result.blockedLabel != null) {
                slotHud.showTransient("控制位被占用：${result.blockedLabel}", nowMs)
            }
            slotHud.setActive(result.property, result.valueLabel)
            slotHud.update(nowMs, realSource.handAvailable)
            slotLabelText = if (result.labelAnchor != null) result.valueLabel else ""
            slotViz.update(result.visuals, result.labelAnchor, result.labelBasis, slotLabelText)

            // 4) 把状态应用到地图实体（frame / base），内容网格按视口裁剪重建
            if (mapEntities.frame != null) {
                applyMapTransform(mapEntities, mapState)
                updateActiveCityTiles(mapState)
                procCityHolder[0]?.updateIfChanged(mapState)
                if (role == NetRole.HOST) coop.publishLocalSnapshot(mapState.captureSnapshot())
            }
        }
    }

    // ---------------- 空间内容与附件面板 ----------------

    SpatialView(
        modifier = Modifier.fillMaxSize(),
        attachments = {
            AttachmentPanel(id = WINDOW_ID) {
                MapWindowHost(
                    state = mapState,
                    canEdit = coop.role != NetRole.OBSERVER,
                    netRole = coop.role,
                    netStatus = coop.statusText,
                    locating = locating,
                    markerLocalized = markerLocalized,
                    onClose = { closeWindow(SystemClock.elapsedRealtime()) },
                    onToggleFollow = { pendingFollowToggle[0] = true },
                    onStartHost = {
                        coop.startHost(mapState.captureSnapshot())
                        mapState.lastAction = "已创建主机：等待观察者搜索加入"
                    },
                    onSearchHost = {
                        coop.searchAndJoin()
                        mapState.lastAction = "搜索主机中…"
                    },
                    onExitNet = {
                        coop.exit()
                        mapState.lastAction = "已退出联机"
                    },
                    onLocateMarker = { startLocate(SystemClock.elapsedRealtimeNanos()) },
                    onShowOperationGuide = { openOperationGuide() },
                    onShowHelp = { openHelp() },
                    onResetView = { pendingResetViewFront[0] = true },
                    onDrag = { fx, fy -> mainDrag.onDrag(fx, fy) },
                    onDragStart = {
                        twoPalmClose.reset()
                        mainDrag.onDragStart()
                    },
                    onDragEnd = { mainDrag.onDragEnd() }
                )
            }
            // 联机说明窗体（纯本地 UI，不参与联机同步）
            AttachmentPanel(id = HELP_WINDOW_ID) {
                HelpWindowHost(
                    onClose = { closeHelp() },
                    onDrag = { fx, fy -> helpDrag.onDrag(fx, fy) },
                    onDragStart = {
                        twoPalmClose.reset()
                        helpDrag.onDragStart()
                    },
                    onDragEnd = { helpDrag.onDragEnd() }
                )
            }
            // 操作说明窗体（多页翻页；启动默认展示；纯本地 UI，不参与联机同步）
            AttachmentPanel(id = OPERATION_GUIDE_ID) {
                OperationGuideWindowHost(
                    open = operationOpen,
                    onClose = { closeOperationGuide() },
                    onDrag = { fx, fy -> operationDrag.onDrag(fx, fy) },
                    onDragStart = {
                        twoPalmClose.reset()
                        operationDrag.onDragStart()
                    },
                    onDragEnd = { operationDrag.onDragEnd() }
                )
            }
            // 地图状态窗体（基座上方 50cm，显示经纬度/渲染风格/基座风格等；本地 UI 不同步）
            AttachmentPanel(id = STATUS_ID) {
                MapStatusPanel(mapState)
            }
            // 地标 POI 标签卡片（跟随当前聚焦地标；本地 UI 不同步）
            AttachmentPanel(id = POI_ID) {
                LandmarkCardPanel(mapState)
            }
            AttachmentPanel(id = HUD_ID) {
                SlotHudPanel(slotHud)
            }
            AttachmentPanel(id = LABEL_ID) {
                SlotLabelPanel(slotLabelText)
            }
            // 跟随状态提示（右上角）：仅在跟随开启时显示「右手快速开合两次关闭跟随」
            AttachmentPanel(id = FOLLOW_HINT_ID) {
                SlotFollowHintPanel(mapState.followHead || DEBUG_SHOW_FOLLOW_HINT)
            }
            // 视野下方提示：主界面未打开时显示「双掌合拢打开配置窗体」
            AttachmentPanel(id = BOTTOM_HINT_ID) {
                BottomOpenHintPanel(!flags.windowOpen && !locating)
            }
            // 标识点手势定位提示（本地 UI，不参与同步）
            AttachmentPanel(id = LOCATE_NOTICE_ID) {
                LocateNoticePanel(locating, locateNotice)
            }
            // 右手掌定位图（定位中跟随右手拇指尖 / 定位完成后固定在标识点；本地 UI 不同步）
            AttachmentPanel(id = MARKER_HAND_ID) {
                LocateMarkerHandPanel()
            }
        },
        initial = { content, attachments ->
            // 恒等变换父实体：手部关节是 Stage 全局坐标，经它转换到 SpatialView 局部坐标
            val root = Entity()
            root.components.set(
                TransformComponent(Vector3(0f, 0f, 0f), Quat.identity(), Vector3(1f, 1f, 1f))
            )
            content.addEntity(root)
            rootHolder[0] = root

            // 标识点根节点（所有 3D 内容的父节点；默认在设备下方 1m、与设备同朝向，定位后跟随右手；本地对齐、不参与同步）
            val markerRoot = Entity()
            markerRoot.components.set(
                TransformComponent(Vector3(0f, 0f, 0f), Quat.identity(), Vector3(1f, 1f, 1f))
            )
            content.addEntity(markerRoot)
            markerRootHolder[0] = markerRoot

            // 主界面面板实体：常驻场景，关闭时 park 到远处
            attachments.entity(WINDOW_ID)?.let { win ->
                mainWindowHolder[0] = win
                win.components[TransformComponent::class.java]?.apply {
                    position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
                    scaleVector = Vector3(WindowPose.SCALE, WindowPose.SCALE, WindowPose.SCALE)
                }
                content.addEntity(win)
            }

            // 联机说明窗体实体：常驻场景，未打开时 park
            attachments.entity(HELP_WINDOW_ID)?.let { help ->
                helpWindowHolder[0] = help
                help.components[TransformComponent::class.java]?.apply {
                    position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
                    scaleVector = Vector3(WindowPose.HELP_SCALE, WindowPose.HELP_SCALE, WindowPose.HELP_SCALE)
                }
                content.addEntity(help)
            }

            // 操作说明窗体实体：常驻场景，未打开时 park（与联机说明同尺寸）
            attachments.entity(OPERATION_GUIDE_ID)?.let { guide ->
                operationGuideHolder[0] = guide
                guide.components[TransformComponent::class.java]?.apply {
                    position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
                    scaleVector = Vector3(WindowPose.HELP_SCALE, WindowPose.HELP_SCALE, WindowPose.HELP_SCALE)
                }
                content.addEntity(guide)
            }

            // 地图状态窗体实体：每帧摆到地图基座上方 50cm（本地 UI，不参与同步）
            attachments.entity(STATUS_ID)?.let { status ->
                statusHolder[0] = status
                status.components[TransformComponent::class.java]?.apply {
                    position = Vector3(0f, -1000f, 0f)
                    scaleVector = Vector3(WindowPose.STATUS_SCALE, WindowPose.STATUS_SCALE, WindowPose.STATUS_SCALE)
                }
                content.addEntity(status)
            }

            // 地标 POI 标签实体：未选中具体地标时 park（本地 UI，不参与同步）
            attachments.entity(POI_ID)?.let { poi ->
                poiHolder[0] = poi
                poi.components[TransformComponent::class.java]?.apply {
                    position = Vector3(0f, -1000f, 0f)
                    scaleVector = Vector3(POI_SCALE, POI_SCALE, POI_SCALE)
                }
                content.addEntity(poi)
            }

            // HUD 面板实体（每帧摆到头侧上方）
            attachments.entity(HUD_ID)?.let { hud ->
                hudHolder[0] = hud
                hud.components[TransformComponent::class.java]?.apply {
                    position = Vector3(0f, -1000f, 0f)
                    scaleVector = Vector3(1f, 1f, 1f)
                }
                content.addEntity(hud)
            }

            // 跟随提示面板实体（每帧摆到头部右上方，隐藏时内容为空）
            attachments.entity(FOLLOW_HINT_ID)?.let { hint ->
                followHintHolder[0] = hint
                hint.components[TransformComponent::class.java]?.apply {
                    position = Vector3(0f, -1000f, 0f)
                    scaleVector = Vector3(1f, 1f, 1f)
                }
                content.addEntity(hint)
            }

            // 视野下方提示面板实体（主界面未打开时摆到视野下方）
            attachments.entity(BOTTOM_HINT_ID)?.let { hint ->
                bottomHintHolder[0] = hint
                hint.components[TransformComponent::class.java]?.apply {
                    position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
                    scaleVector = Vector3(1f, 1f, 1f)
                }
                content.addEntity(hint)
            }

            // 定位提示面板实体（定位中摆到头前，其余时间 park）
            attachments.entity(LOCATE_NOTICE_ID)?.let { notice ->
                locateNoticeHolder[0] = notice
                notice.components[TransformComponent::class.java]?.apply {
                    position = Vector3(0f, -1000f, 0f)
                    scaleVector = Vector3(1f, 1f, 1f)
                }
                content.addEntity(notice)
            }

            // 右手手背定位标识：每帧按锚点位置/旋转摆放，水平平躺（代表锚点本身）
            attachments.entity(MARKER_HAND_ID)?.let { hand ->
                markerHandHolder[0] = hand
                hand.components[TransformComponent::class.java]?.apply {
                    position = Vector3(WindowPose.PARK.x, WindowPose.PARK.y, WindowPose.PARK.z)
                    quaternion = Quat(
                        MARKER_HAND_FLAT_ROT.x, MARKER_HAND_FLAT_ROT.y,
                        MARKER_HAND_FLAT_ROT.z, MARKER_HAND_FLAT_ROT.w
                    )
                    scaleVector = Vector3(
                        LOCATED_MARKER_HAND_SCALE, LOCATED_MARKER_HAND_SCALE, LOCATED_MARKER_HAND_SCALE
                    )
                }
                content.addEntity(hand)
            }

            // 掌上控件可视化 + 共享浮动标签（label 由 viz 挂到 root 下）
            slotViz.create(
                root = root,
                park = Vector3(0f, 100f, 0f),
                labelPanel = attachments.entity(LABEL_ID)
            )

            // 搭建地图场景三层：frame（整图位姿）→ base（独立底座，固定不动）+ content（RawMesh 视口裁剪地图）。
            val t0 = System.nanoTime()
            Log.i(TAG, "map load start (RawMesh clipped viewport)")
            try {
                val frame = Entity()
                frame.components.set(
                    TransformComponent(Vector3(0f, 0f, 0f), Quat.identity(), Vector3(1f, 1f, 1f))
                )
                // 所有 3D 内容都是标识点子物体（只同步标识点局部坐标下的局部数据）
                markerRoot.addChild(frame)

                val baseMat = buildBaseMaterial()
                val squareMesh = buildBaseSlabMesh(round = false)
                val roundMesh = buildBaseSlabMesh(round = true)
                val baseSquare = Entity()
                baseSquare.components.set(ModelComponent(squareMesh, baseMat))
                baseSquare.components.set(
                    TransformComponent(Vector3(0f, 0f, 0f), Quat.identity(), Vector3(1f, 1f, 1f))
                )
                frame.addChild(baseSquare)

                val baseRound = Entity()
                baseRound.components.set(ModelComponent(roundMesh, baseMat))
                baseRound.components.set(
                    TransformComponent(Vector3(0f, 0f, 0f), Quat.identity(), Vector3(1f, 1f, 1f))
                )
                baseRound.components[ModelComponent::class.java]?.isVisible = false
                frame.addChild(baseRound)
                // 3D 网格统一挂负偏置，保证 2D 状态面板/窗体不被 3D 遮挡
                markBehindUi(baseSquare)
                markBehindUi(baseRound)

                mapEntities.frame = frame
                // content：3×3 真实地图瓦片（中心瓦片立即加载，周边 8 块逐帧错峰预加载）
                val initialCity = mapState.city
                val tileOk = loadCityTiles(initialCity)
                val contentEntity = mapEntities.content
                if (!tileOk) Log.e(TAG, "initial city tile load failed: ${initialCity.id}")

                // 无限程序化城市：烘焙真实区域之外按世界网格确定性生成（推多远都有新模型）
                try {
                    val proc = ProceduralCityMesh(AppContext.app)
                    val cityEntity = proc.create()
                    if (cityEntity != null) {
                        markBehindUi(cityEntity)
                        frame.addChild(cityEntity)
                        procCityHolder[0] = proc
                        Log.i(TAG, "procedural infinite city attached")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "procedural city init failed", e)
                }
                val loadMs = (System.nanoTime() - t0) / 1_000_000L
                Log.i(TAG, "clipped map created in $loadMs ms")

                mapEntities.baseSquareEntity = baseSquare
                mapEntities.baseRoundEntity = baseRound
                mapEntities.baseMaterial = baseMat
                if (DEBUG_VIEW_PROC_CITY) {
                    mapState.panX = 1400f
                    mapState.panZ = 350f
                }
                applyMapTransform(mapEntities, mapState)
                updateActiveCityTiles(mapState)
                procCityHolder[0]?.updateIfChanged(mapState)
                mapState.lastAction = "地图加载完成 · $loadMs ms"
            } catch (e: Exception) {
                val ms = (System.nanoTime() - t0) / 1_000_000L
                Log.e(TAG, "map load failed after $ms ms", e)
                mapState.lastAction = "地图加载失败: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    )
}
