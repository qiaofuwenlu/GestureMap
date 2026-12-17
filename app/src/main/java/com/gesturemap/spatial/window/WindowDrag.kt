package com.gesturemap.spatial.window

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.rotate
import com.gesturemap.spatial.gesture.slot.SlotPanelPose
import kotlin.math.abs

/**
 * 空间窗体拖动控制器（移植自 GestureItv 的防抖方案，2026-12-17）。
 *
 * 真机抖动根因与解法（与 GestureItv 一致）：
 * 1. **锚点冻结**：打开窗体时固定 `anchor`，拖动目标只在锚点外公平面内平移；不再每帧用
 *    当前头显位姿重算锚点（头追抖动会被逐帧放大成窗体抖动）。
 * 2. **拖动会话基准**：onDragStart 时记录当前目标 `sessionBase`，指针给出的偏移从 0 起算；
 *    PICO 指针经常 start/end 反复重建，也不会把窗体吸回原位或积分出跳变。
 * 3. **输入滤波**：offsets 经「3 帧中位数 + 0.5 低通」压掉推远/掠射造成的单帧巨跳，
 *    夹在 ±0.6，异常坐标（>2 块面板）直接丢弃。
 * 4. **运动限幅**：每帧向目标插值 0.32、单帧步长 ≤1.2cm；到位死区 0.6mm。
 * 5. 不拖动时位置固定在空间里；只有实际移动时才调用 faceHead 重新朝向用户。
 */
class WindowDragController(
    private val panelWidthM: Float,
    private val panelHeightM: Float,
    private val maxPlanarX: Float = 0.40f,
    private val maxPlanarY: Float = 0.22f
) {
    var pose: SlotPanelPose? = null
        private set

    private var anchor: SlotPanelPose? = null
    private var sessionBase: Vec3 = Vec3.ZERO
    private var target: Vec3 = Vec3.ZERO
    private var offsetX = 0f
    private var offsetY = 0f
    private val samples = ArrayDeque<Pair<Float, Float>>()
    private var smoothed: Pair<Float, Float>? = null

    var dragging: Boolean = false
        private set

    var dragEvents: Int = 0
        private set
    var droppedEvents: Int = 0
        private set

    /** 打开窗体：以打开瞬间的头部位姿作为固定锚点。 */
    fun open(pose: SlotPanelPose) {
        this.pose = pose
        anchor = pose
        sessionBase = pose.position
        target = pose.position
        offsetX = 0f
        offsetY = 0f
        samples.clear()
        smoothed = null
        dragging = false
        dragEvents = 0
        droppedEvents = 0
    }

    /** 关闭窗体：清空全部拖动状态。 */
    fun clear() {
        pose = null
        anchor = null
        dragging = false
        offsetX = 0f
        offsetY = 0f
        samples.clear()
        smoothed = null
    }

    /** 标题栏开始拖动：当前目标成为本次拖动会话的基准点（偏移从 0 起算）。 */
    fun onDragStart() {
        val p = pose ?: return
        sessionBase = target
        offsetX = 0f
        offsetY = 0f
        samples.clear()
        smoothed = null
        dragging = true
        dragEvents = 0
        droppedEvents = 0
        // 保证 sessionBase 落在锚点相对坐标下可用的基准位置
        if (sessionBase.length() < 0.001f) sessionBase = p.position
    }

    /** 标题栏拖动：fx/fy 是「相对本次起点的绝对偏移 / 整块面板尺寸」。 */
    fun onDrag(fx: Float, fy: Float) {
        if (abs(fx) > 2f || abs(fy) > 2f) {
            droppedEvents++
            return
        }
        if (anchor == null) anchor = pose ?: return
        samples.addLast(fx to fy)
        while (samples.size > 3) samples.removeFirst()
        val xs = samples.map { it.first }.sorted()
        val ys = samples.map { it.second }.sorted()
        val mid = samples.size / 2
        val mx = xs[mid]
        val my = ys[mid]
        val prev = smoothed
        val sx = if (prev == null) mx else prev.first + (mx - prev.first) * 0.5f
        val sy = if (prev == null) my else prev.second + (my - prev.second) * 0.5f
        smoothed = sx to sy
        offsetX = sx.coerceIn(-0.6f, 0.6f)
        offsetY = sy.coerceIn(-0.6f, 0.6f)
        recomputeTarget()
        dragEvents++
    }

    fun onDragEnd() {
        dragging = false
    }

    /** 每帧调用：平滑逼近目标，必要时朝向头部；返回新的位姿（无变化返回当前位姿）。 */
    fun step(headPosition: Vec3, headRotation: Quat4): SlotPanelPose? {
        val cur = pose ?: return null
        if (dragging) recomputeTarget()
        // 仅在拖动（或目标未到位）时推进；到位后不再重新朝向，窗体固定在空间里不随头抖。
        val delta = target - cur.position
        if (delta.length() < 0.0006f) return cur
        // 单帧步长上限 1.2cm：推远/遮挡导致的指针巨跳只会平滑滑过去，不会来回抖。
        val stepLen = (delta.length() * 0.32f).coerceAtMost(0.012f)
        val next = cur.position + delta.normalized() * stepLen
        val rot = WindowPose.faceHead(next, headPosition, cur.rotation)
        val forward = rotate(rot, Vec3(0f, 0f, -1f))
        val right = rotate(rot, Vec3(1f, 0f, 0f))
        val up = rotate(rot, Vec3(0f, 1f, 0f))
        val nextPose = SlotPanelPose(next, rot, forward, right, up)
        pose = nextPose
        return nextPose
    }

    private fun recomputeTarget() {
        val a = anchor ?: return
        val raw = sessionBase +
            a.right * (offsetX * panelWidthM) +
            a.up * (-offsetY * panelHeightM)
        val d = raw - a.position
        val rx = d.dot(a.right).coerceIn(-maxPlanarX, maxPlanarX)
        val ry = d.dot(a.up).coerceIn(-maxPlanarY, maxPlanarY)
        target = a.position + a.right * rx + a.up * ry
    }
}
