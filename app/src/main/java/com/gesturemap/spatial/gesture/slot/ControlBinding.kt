package com.gesturemap.spatial.gesture.slot

/**
 * 操作者：同一控件由“本手拇指”还是“对侧食指尖”操作，决定它绑定到哪个属性。
 * 这是取消全局单手/双手模式的实现基础。
 */
enum class Operator { THUMB, INDEX }

/** 控件 + 操作者 = 一条绑定的身份；槽位记录的就是它。 */
data class BindingKey(val control: ControlId, val operator: Operator)

/** 持续控制属性：占用全局控制位，同一时间只能有一个。 */
enum class SlotProperty {
    /** 左手四指环 + 左手拇指：地图比例尺（视口/显示区域不变，内容缩放）。 */
    MAP_ZOOM,

    /** 左手四指环 + 右手食指：地图显示内容绕中心 Y 轴旋转。 */
    MAP_CONTENT_YAW,

    /** 左手掌心环 + 右手食指：虚拟摇杆（平移地图显示内容，非标量属性）。 */
    MAP_JOYSTICK,

    /** 左手三条直滑条 + 右手食指：地图位置（水平 / 垂直 / 深度）。 */
    MAP_POS_Y,
    MAP_POS_X,
    MAP_POS_DEPTH,

    /** 右手四指环 + 右手拇指：整个地图（含底座）大小。 */
    MAP_SCALE,

    /** 右手四指环 + 左手食指：地图显示内容范围（底座半径/长宽）。 */
    MAP_RANGE,

    /** 右手三条直滑条 + 左手食指：整个地图（含底座）旋转（Y / X / Z）。 */
    MAP_ROT_Y,
    MAP_ROT_X,
    MAP_ROT_Z
}

/** 点击动作：不占控制位，随点击立即生效。 */
enum class TapAction {
    /** 右手掌心环点击：切换地图显示形状（方形 / 圆形）。 */
    TOGGLE_SHAPE
}

/**
 * 权威绑定表（映射自 GestureItv 的控制位布局，功能按 GestureMap 重新定义）。
 *
 * 持续绑定和点击绑定分两张表：同一个 (控件, 操作者) 可以同时有“滑动=属性”和
 * “点击=切换”，用一张 Map 会互相覆盖；槽位只查 [continuous]，点击只查 [taps]。
 */
object ControlBindings {

    val continuous: Map<BindingKey, SlotProperty> = mapOf(
        // 左手四指环：拇指（单手）= 地图比例尺；对侧食指（双手）= 内容绕 Y 轴旋转
        key(ControlId.L_RING4, Operator.THUMB) to SlotProperty.MAP_ZOOM,
        key(ControlId.L_RING4, Operator.INDEX) to SlotProperty.MAP_CONTENT_YAW,
        // 左手掌心：右手食指推动虚拟摇杆（平移显示内容）
        key(ControlId.L_PALM, Operator.INDEX) to SlotProperty.MAP_JOYSTICK,
        // 左手三条直滑条（右手食指）：地图位置
        key(ControlId.L_THENAR, Operator.INDEX) to SlotProperty.MAP_POS_Y,
        key(ControlId.L_HYPO, Operator.INDEX) to SlotProperty.MAP_POS_X,
        key(ControlId.L_WEB, Operator.INDEX) to SlotProperty.MAP_POS_DEPTH,
        // 右手四指环：拇指（单手）= 整个地图大小；对侧食指（双手）= 显示内容范围
        key(ControlId.R_RING4, Operator.THUMB) to SlotProperty.MAP_SCALE,
        key(ControlId.R_RING4, Operator.INDEX) to SlotProperty.MAP_RANGE,
        // 右手三条直滑条（左手食指）：整个地图（含底座）旋转
        key(ControlId.R_THENAR, Operator.INDEX) to SlotProperty.MAP_ROT_Y,
        key(ControlId.R_HYPO, Operator.INDEX) to SlotProperty.MAP_ROT_X,
        key(ControlId.R_WEB, Operator.INDEX) to SlotProperty.MAP_ROT_Z
    )

    /** 点击动作：右手掌心环单击（或双击，按 TapDetector 当前语义）切换方形/圆形。 */
    val taps: Map<BindingKey, TapAction> = mapOf(
        key(ControlId.R_PALM, Operator.INDEX) to TapAction.TOGGLE_SHAPE
    )

    fun continuousOf(control: ControlId, operator: Operator): SlotProperty? =
        continuous[key(control, operator)]

    fun tapOf(control: ControlId, operator: Operator): TapAction? =
        taps[key(control, operator)]

    fun hasContinuous(key: BindingKey): Boolean = continuous.containsKey(key)

    private fun key(control: ControlId, operator: Operator) = BindingKey(control, operator)
}
