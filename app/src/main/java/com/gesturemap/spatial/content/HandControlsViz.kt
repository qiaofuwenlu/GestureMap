package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.RingGeometry
import com.gesturemap.spatial.gesture.RingPhase
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromBasis
import com.gesturemap.spatial.gesture.slot.BarGeometry
import com.gesturemap.spatial.gesture.slot.ControlId
import com.gesturemap.spatial.gesture.slot.barDisplayLift
import com.gesturemap.spatial.gesture.slot.slotRingRadius
import com.gesturemap.spatial.mesh.RoundedCurvedRectMesh
import com.gesturemap.spatial.mesh.RoundedCurvedRectParams
import com.gesturemap.spatial.mesh.discMesh
import com.gesturemap.spatial.mesh.texturedRingMesh
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.cos
import kotlin.math.sin

/**
 * 槽位路径的空间可视化：每手 5 个控件（环 ×2 + 条 ×3）。
 *
 * 测试期 10 个控件常显（阶段 2 只启用左手 5 个）；只有 owner 才有高光弧/亮块，
 * 共享浮动标签由 [SlotControlRuntime] 每帧给出位置/朝向。
 * 旧路径的 [PalmRingViz] / [DualLeftHandViz] 完全不动。
 */
internal class HandControlsViz {

    private var root: Entity? = null
    private var labelPanel: Entity? = null

    private class RingViz {
        var base: Entity? = null
        var progress: Entity? = null
        var dot: Entity? = null
        var baseMat: UnlitMaterial? = null
        var progressMat: UnlitMaterial? = null
        var dotMat: UnlitMaterial? = null
        var phase: RingPhase? = null
    }

    private class BarViz {
        var bg: Entity? = null
        var light: Entity? = null
        var dot: Entity? = null
        var bgMat: UnlitMaterial? = null
        var lightMat: UnlitMaterial? = null
        var dotMat: UnlitMaterial? = null
        var phase: RingPhase? = null
    }

    private val rings = HashMap<ControlId, RingViz>()
    private val bars = HashMap<ControlId, BarViz>()
    private var visible = false

    fun create(root: Entity, park: Vector3, labelPanel: Entity?) {
        this.root = root
        this.labelPanel = labelPanel
        labelPanel?.let {
            it.components[TransformComponent::class.java]?.position = park
            root.addChild(it)
        }

        val texScale = loadRingTexture("ring/scale.png")
        val texArc = loadRingTexture("ring/progerss.png")
        val texDot = loadRingTexture("ring/round.png")
        val texLineBg = loadRingTexture("ring/progerss5.png")
        val texLineLight = loadRingTexture("ring/LindSdScroll.png")
        val texLinePoint = loadRingTexture("ring/round1.png")

        // 四指环（2.7cm）与掌心环（3.0cm）半径不同，按实际半径分别建网格并复用。
        val ringDotMesh = buildRingMeshResource(
            discMesh(SLOT_DOT_RADIUS, uvHalfExtent = SLOT_DOT_RADIUS),
            SLOT_DOT_RADIUS
        )
        val ringMeshes = HashMap<Float, Pair<MeshResource, MeshResource>>()
        for (id in RING_CONTROLS) {
            val radius = slotRingRadius(id)
            val (baseMesh, progressMesh) = ringMeshes.getOrPut(radius) {
                buildRingMeshResource(
                    texturedRingMesh(
                        radius,
                        radius - SLOT_RING_THICKNESS,
                        texInner = 0.93f,
                        texOuter = 1f
                    ),
                    radius
                ) to buildRingMeshResource(
                    texturedRingMesh(
                        radius,
                        radius * SLOT_ARC_INNER_RATIO,
                        texInner = 0.978f,
                        texOuter = 1f
                    ),
                    radius
                )
            }
            val viz = RingViz()
            viz.baseMat = createRingMaterial(SLOT_IDLE_COLOR, texScale)
            viz.progressMat = createRingMaterial(SLOT_ACTIVE_COLOR, texArc)
            viz.dotMat = createRingMaterial(SLOT_ACTIVE_COLOR, texDot)
            viz.base = addModel(root, baseMesh, viz.baseMat!!, park)
            viz.progress = addModel(root, progressMesh, viz.progressMat!!, park)
            viz.dot = addModel(root, ringDotMesh, viz.dotMat!!, park)
            rings[id] = viz
        }

        val barBgMesh = buildRoundedBarMesh(SLOT_BAR_LENGTH, SLOT_BAR_THICKNESS)
        val barLightMesh = buildRoundedBarMesh(SLOT_BAR_LIGHT_LENGTH, SLOT_BAR_LIGHT_THICKNESS)
        val barDotMesh = buildRingMeshResource(
            discMesh(SLOT_BAR_POINT_RADIUS, uvHalfExtent = SLOT_BAR_POINT_RADIUS),
            SLOT_BAR_POINT_RADIUS
        )

        for (id in BAR_CONTROLS) {
            val viz = BarViz()
            viz.bgMat = createRingMaterial(SLOT_BAR_IDLE_COLOR, texLineBg)
            viz.lightMat = createRingMaterial(SLOT_ACTIVE_COLOR, texLineLight)
            viz.dotMat = createRingMaterial(SLOT_ACTIVE_COLOR, texLinePoint)
            viz.bg = addModel(root, barBgMesh, viz.bgMat!!, park)
            viz.light = addModel(root, barLightMesh, viz.lightMat!!, park)
            viz.dot = addModel(root, barDotMesh, viz.dotMat!!, park)
            bars[id] = viz
        }
    }

    /**
     * 每帧同步。
     *
     * @param visuals runtime 算出的控件状态（阶段 2 只含左手）
     * @param labelAnchor 共享标签位置；null=无 owner
     * @param labelBasis 共享标签朝向；null=无 owner
     * @param labelText 共享标签文字；空=隐藏
     */
    fun update(
        visuals: List<ControlVisual>,
        labelAnchor: Vec3?,
        labelBasis: SlotBasis?,
        labelText: String
    ) {
        val r = root ?: return
        if (visuals.isEmpty()) {
            park()
            return
        }
        visible = true

        val present = HashSet<ControlId>(visuals.size)
        for (v in visuals) {
            present.add(v.control)
            if (v.ring != null) {
                updateRing(v.control, v.ring, v.phase, v.contactAngleRad, v.joystick, v.joyX, v.joyY, r)
            } else {
                parkRing(v.control)
            }
            if (v.bar != null) updateBar(v.control, v.bar, v.phase, v.alongM, r)
            else parkBar(v.control)
        }
        for ((id, _) in rings) if (!present.contains(id)) parkRing(id)
        for ((id, _) in bars) if (!present.contains(id)) parkBar(id)

        val panel = labelPanel
        if (panel != null) {
            if (labelAnchor != null && labelBasis != null && labelText.isNotEmpty()) {
                panel.setPose(
                    r.convertPositionFrom(labelAnchor.toVector(), null),
                    r.toLocalRotation(labelBasis.x, labelBasis.y, labelBasis.z)
                )
                panel.setScale(1f)
            } else {
                panel.park()
            }
        }
    }

    fun park() {
        if (!visible && root == null) return
        rings.keys.forEach { parkRing(it) }
        bars.keys.forEach { parkBar(it) }
        labelPanel?.park()
        visible = false
    }

    // ================= 环 =================

    private fun updateRing(
        id: ControlId,
        g: RingGeometry,
        phase: RingPhase,
        contactAngle: Float?,
        joystick: Boolean,
        joyX: Float,
        joyY: Float,
        r: Entity
    ) {
        val viz = rings[id] ?: return
        val q = r.toLocalRotation(g.right, g.up, g.normal)
        val center = r.convertPositionFrom(g.center.toVector(), null)
        viz.base?.setPose(center, q)
        viz.base?.setScale(1f)

        // 左手掌心 = 虚拟摇杆：底盘环常显 + 盘内触点（随推动方向偏移，无推动时停中心），
        // 不画环带高光弧（那是环形滑条的形态）。
        if (joystick) {
            viz.progress?.park()
            val ox = joyX * g.radius * SLOT_JOY_DOT_TRAVEL_RATIO
            val oy = joyY * g.radius * SLOT_JOY_DOT_TRAVEL_RATIO
            viz.dot?.setPose(
                r.convertPositionFrom(
                    (g.center + g.right * ox + g.up * oy + g.normal * 0.002f).toVector(),
                    null
                ),
                q
            )
            viz.dot?.setScale(1f)
            if (viz.phase != phase) {
                val active = phase == RingPhase.ACTIVE
                viz.baseMat?.setBaseColor(if (active) SLOT_ACTIVE_COLOR else SLOT_IDLE_COLOR)
                viz.dotMat?.setBaseColor(if (active) SLOT_ACTIVE_COLOR else SLOT_JOY_DOT_IDLE_COLOR)
                viz.phase = phase
            }
            return
        }

        if (phase == RingPhase.ACTIVE && contactAngle != null) {
            val c = cos(contactAngle)
            val s = sin(contactAngle)
            val rightRot = g.right * c + g.up * s
            val upRot = g.right * (-s) + g.up * c
            val qRot = r.toLocalRotation(rightRot, upRot, g.normal)
            viz.progress?.setPose(
                r.convertPositionFrom((g.center + g.normal * 0.0015f).toVector(), null),
                qRot
            )
            viz.progress?.setScale(1f)
            viz.dot?.setPose(
                r.convertPositionFrom(
                    (g.center + rightRot * (g.radius * SLOT_DOT_RADIUS_RATIO) +
                        g.normal * 0.002f).toVector(),
                    null
                ),
                qRot
            )
            viz.dot?.setScale(1f)
        } else {
            viz.progress?.park()
            viz.dot?.park()
        }

        if (viz.phase != phase) {
            viz.baseMat?.setBaseColor(if (phase == RingPhase.ACTIVE) SLOT_ACTIVE_COLOR else SLOT_IDLE_COLOR)
            viz.phase = phase
        }
    }

    private fun parkRing(id: ControlId) {
        val viz = rings[id] ?: return
        viz.base?.park()
        viz.progress?.park()
        viz.dot?.park()
    }

    // ================= 条 =================

    private fun updateBar(
        id: ControlId,
        b: BarGeometry,
        phase: RingPhase,
        alongM: Float,
        r: Entity
    ) {
        val viz = bars[id] ?: return
        // 条网格的长边在局部 X，因此 X 必须给长轴（旧双手路径同样是 X=frame.z）；
        // Z=法线朝掌外，Y=Z×X 补齐右手系 X×Y=Z。此前把 X 给了 lateralAxis，整条被转了 90°。
        val q = r.toLocalRotation(b.longAxis, b.normal.cross(b.longAxis), b.normal)
        // 显示专用外抬：虎口条整体远离掌心 5mm，但 b.center（触发基准）不动。
        val lift = barDisplayLift(id)
        viz.bg?.setPose(
            r.convertPositionFrom((b.center + b.normal * (0.0025f + lift)).toVector(), null),
            q
        )
        // 网格长度固定 52mm；按控件实际可视长度做 X 非均匀缩放，让“看得到的条”和“按得到的条”一致
        // （虎口条可视长度由两关节距离决定，通常比 52mm 短）。
        viz.bg?.setScaleX((b.visualHalfLen * 2f / SLOT_BAR_LENGTH).coerceIn(0.2f, 1.5f))

        if (phase == RingPhase.ACTIVE) {
            val along = alongM.coerceIn(-b.visualHalfLen, b.visualHalfLen)
            val p = b.center + b.longAxis * along
            viz.light?.setPose(
                r.convertPositionFrom((p + b.normal * (0.0045f + lift)).toVector(), null),
                q
            )
            viz.light?.setScale(1f)
            viz.dot?.setPose(
                r.convertPositionFrom((p + b.normal * (0.0055f + lift)).toVector(), null),
                q
            )
            viz.dot?.setScale(1f)
        } else {
            viz.light?.park()
            viz.dot?.park()
        }

        if (viz.phase != phase) {
            viz.bgMat?.setBaseColor(if (phase == RingPhase.ACTIVE) SLOT_ACTIVE_COLOR else SLOT_BAR_IDLE_COLOR)
            viz.phase = phase
        }
    }

    private fun parkBar(id: ControlId) {
        val viz = bars[id] ?: return
        viz.bg?.park()
        viz.light?.park()
        viz.dot?.park()
    }

    // ================= 小工具 =================

    private fun addModel(
        parent: Entity,
        mesh: MeshResource,
        mat: UnlitMaterial,
        park: Vector3
    ): Entity {
        val e = Entity()
        e.components.set(ModelComponent(mesh, mat))
        e.components.set(TransformComponent(park, EulerAngles(0f, 0f, 0f), Vector3(1f, 1f, 1f)))
        parent.addChild(e)
        return e
    }

    private fun Entity.toLocalRotation(x: Vec3, y: Vec3, z: Vec3): Quat {
        val q4 = quatFromBasis(x, y, z)
        return convertRotationFrom(Quat(q4.x, q4.y, q4.z, q4.w), null)
    }

    private fun Vec3.toVector(): Vector3 = Vector3(x, y, z)

    private fun Entity.setPose(position: Vector3, q: Quat) {
        components[TransformComponent::class.java]?.let { tf ->
            tf.position = position
            tf.quaternion = q
        }
    }

    private fun Entity.setScale(s: Float) {
        components[TransformComponent::class.java]?.scaleVector = Vector3(s, s, s)
    }

    /** 只沿条长轴（局部 X）缩放底条，用于把固定 52mm 网格对到各控件的实际可视长度。 */
    private fun Entity.setScaleX(x: Float) {
        components[TransformComponent::class.java]?.scaleVector = Vector3(x, 1f, 1f)
    }

    private fun Entity.park() {
        components[TransformComponent::class.java]?.position = Vector3(0f, 100f, 0f)
    }

    private fun buildRoundedBarMesh(length: Float, thickness: Float): MeshResource {
        val md = RoundedCurvedRectMesh.build(
            RoundedCurvedRectParams(
                xLength = length,
                yLength = thickness,
                radius = thickness * 0.5f,
                segRad = 4,
                segX = 2,
                angCre = 0f
            )
        )
        val (center, half) = RoundedCurvedRectMesh.computeBoundingBox(md.positions)
        return MeshResource.createWithMeshModel(
            MeshModel(
                positions = md.positions,
                triangleIndices = md.triangleIndices,
                uv0 = md.uv0
            ),
            BoundingBox(center, half),
            "slot-bar-mesh"
        )
    }

    companion object {
        /** 阶段 3：双手 10 个控件。 */
        private val RING_CONTROLS = listOf(
            ControlId.L_RING4, ControlId.L_PALM,
            ControlId.R_RING4, ControlId.R_PALM
        )
        private val BAR_CONTROLS = listOf(
            ControlId.L_THENAR, ControlId.L_HYPO, ControlId.L_WEB,
            ControlId.R_THENAR, ControlId.R_HYPO, ControlId.R_WEB
        )

        private const val SLOT_RING_THICKNESS = 0.004f
        private const val SLOT_ARC_INNER_RATIO = 0.94f
        private const val SLOT_DOT_RADIUS = 0.004f
        private const val SLOT_DOT_RADIUS_RATIO = 0.97f

        /** 摇杆触点在盘内的最大偏移占环半径比例（对应 SlotControlRuntime.JOY_MAX_TRAVEL_M / 环半径）。 */
        private const val SLOT_JOY_DOT_TRAVEL_RATIO = 0.80f

        /** 摇杆未推动时触点颜色（比 ACTIVE 暗，但比底盘亮，保证静止时能看到中心旋钮）。 */
        private val SLOT_JOY_DOT_IDLE_COLOR = Color4(0.85f, 0.85f, 0.85f, 0.65f)

        private const val SLOT_BAR_LENGTH = 0.052f
        private const val SLOT_BAR_THICKNESS = 0.0040f
        private const val SLOT_BAR_LIGHT_LENGTH = 0.018f
        private const val SLOT_BAR_LIGHT_THICKNESS = 0.009f
        private const val SLOT_BAR_POINT_RADIUS = 0.00375f

        private val SLOT_IDLE_COLOR = Color4(0.6f, 0.6f, 0.6f, 0.5f)
        private val SLOT_ACTIVE_COLOR = Color4(0.9f, 0.9f, 0.9f, 0.8f)
        private val SLOT_BAR_IDLE_COLOR = Color4(0.85f, 0.85f, 0.85f, 0.7f)
    }
}
