package com.gesturemap.spatial.window

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gesturemap.spatial.content.CityOption
import com.gesturemap.spatial.content.MapState
import com.gesturemap.spatial.content.RegionOption
import com.gesturemap.spatial.content.RenderStyle
import com.gesturemap.spatial.gesture.slot.SlotProperty
import com.gesturemap.spatial.net.NetRole
import com.pico.spatial.ui.design.Text

/**
 * 主界面（空间窗体），设计网格 732 × 577 dp，实体缩放 0.62（见 [WindowPose]）。
 *
 * 外观与窗口骨架（暗色底板、30dp 圆角、64dp 标题栏、44dp 圆形关闭按钮、26dp 状态栏、
 * 标题栏拖动换算比例）沿用 GestureItv 的 WindowHost；内容改为地图控制。
 *
 * 2026-12-17 联机定案：
 * - 新增「联机」区（创建主机 / 搜索主机 / 退出联机 + 状态）与「空间标识」区（定位标识点）；
 * - 观察者模式 canEdit=false：所有地图操作控件置灰不可点；本地主界面开关/拖动/定位/退出不受影响。
 */
/** 地图场景底色比 GestureItv 视频背景亮，底板不透明度从 0.68 提到 0.86 保证文字可读。 */
private val Plate = Color(0xFF24211F).copy(alpha = 0.86f)
private val Stroke = Color.White.copy(alpha = 0.16f)
private val TextPrimary = Color(0xFFF2EDE4)
private val TextSecondary = Color(0xFFF2EDE4).copy(alpha = 0.62f)
private val Gold = Color(0xFFE8C07A)
private val Card = Color.White.copy(alpha = 0.06f)
private val CardBorder = Color.White.copy(alpha = 0.12f)

@Composable
fun MapWindowHost(
    state: MapState,
    canEdit: Boolean,
    netRole: NetRole,
    netStatus: String,
    locating: Boolean,
    markerLocalized: Boolean,
    onClose: () -> Unit,
    onDrag: (fractionX: Float, fractionY: Float) -> Unit,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
    onToggleFollow: () -> Unit = {},
    onStartHost: () -> Unit = {},
    onSearchHost: () -> Unit = {},
    onExitNet: () -> Unit = {},
    onLocateMarker: () -> Unit = {},
    onShowOperationGuide: () -> Unit = {},
    onShowHelp: () -> Unit = {},
    onResetView: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(732.dp)
            .height(577.dp)
            .clip(RoundedCornerShape(30.dp))
            .background(Plate)
            .border(1.4.dp, Stroke, RoundedCornerShape(30.dp))
    ) {
        val density = LocalDensity.current
        val panelWpx = with(density) { 732.dp.toPx() }
        val panelHpx = with(density) { 577.dp.toPx() }
        Column(modifier = Modifier.fillMaxSize()) {
            TitleBar(
                state = state,
                onClose = onClose,
                onShowOperationGuide = onShowOperationGuide,
                onShowHelp = onShowHelp,
                onDrag = onDrag,
                onDragStart = onDragStart,
                onDragEnd = onDragEnd,
                panelWpx = panelWpx,
                panelHpx = panelHpx
            )
            Box(modifier = Modifier.weight(1f).padding(horizontal = 22.dp, vertical = 10.dp)) {
                MapControlsPage(
                    state = state,
                    canEdit = canEdit,
                    netRole = netRole,
                    netStatus = netStatus,
                    locating = locating,
                    markerLocalized = markerLocalized,
                    onToggleFollow = onToggleFollow,
                    onStartHost = onStartHost,
                    onSearchHost = onSearchHost,
                    onExitNet = onExitNet,
                    onLocateMarker = onLocateMarker,
                    onResetView = onResetView
                )
            }
            StatusBar(state = state, netRole = netRole, netStatus = netStatus)
        }
    }
}

@Composable
private fun TitleBar(
    state: MapState,
    onClose: () -> Unit,
    onShowOperationGuide: () -> Unit,
    onShowHelp: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    panelWpx: Float,
    panelHpx: Float
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .pointerInput(panelWpx, panelHpx) {
                    // 捏合起点（面板本地像素）；传「相对起点的绝对偏移 / 整块面板尺寸」，不传每帧 delta。
                    var startX = 0f
                    var startY = 0f
                    detectDragGestures(
                        onDragStart = { at ->
                            startX = at.x
                            startY = at.y
                            onDragStart()
                        },
                        onDragEnd = { onDragEnd() },
                        onDragCancel = { onDragEnd() }
                    ) { change, _ ->
                        change.consume()
                        if (panelWpx > 0f && panelHpx > 0f) {
                            onDrag(
                                (change.position.x - startX) / panelWpx,
                                (change.position.y - startY) / panelHpx
                            )
                        }
                    }
                }
                .padding(start = 20.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DragGrip()
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "掌驭城境 · 地图控制",
                    color = TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "${state.city.label} · 3D 城市地图",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
            // 操作说明入口：位于联机说明左侧（本地 UI，不参与同步）
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF6FD6DF))
                    .border(1.dp, Color(0xFFB8F1F5), RoundedCornerShape(12.dp))
                    .windowHoverFeedback()
                    .clickable(onClick = onShowOperationGuide)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "操作说明",
                    color = Color(0xFF0C2529),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            // 联机说明入口：橙色醒目按钮，点击在面前打开说明窗体（本地 UI，不参与同步）
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFFF8A3D))
                    .border(1.dp, Color(0xFFFFC18A), RoundedCornerShape(12.dp))
                    .windowHoverFeedback()
                    .clickable(onClick = onShowHelp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "联机说明",
                    color = Color(0xFF24140A),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            RoundButton(text = "×", onClick = onClose, size = 44)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.15f))
        )
    }
}

@Composable
private fun MapControlsPage(
    state: MapState,
    canEdit: Boolean,
    netRole: NetRole,
    netStatus: String,
    locating: Boolean,
    markerLocalized: Boolean,
    onToggleFollow: () -> Unit,
    onStartHost: () -> Unit,
    onSearchHost: () -> Unit,
    onExitNet: () -> Unit,
    onLocateMarker: () -> Unit,
    onResetView: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 主界面打开期间禁止手势操作提示（纯本地 UI）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(13.dp)
                    .background(Gold, RoundedCornerShape(2.dp))
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "本窗体显示时禁用手势操作",
                color = Gold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }

        // 城市
        SectionLabel("城市")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CityOption.entries.forEach { c ->
                Chip(
                    text = c.label,
                    selected = state.city == c,
                    enabled = c.available && canEdit,
                    onClick = {
                        if (canEdit && c.available) {
                            state.selectCity(c)
                        }
                    }
                )
            }
        }

        // 地区（当前城市的地标定位）
        SectionLabel("地区（耳熟能详的地标）")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RegionOption.forCity(state.city).forEach { r ->
                Chip(
                    text = r.label,
                    selected = state.region == r,
                    enabled = canEdit,
                    onClick = { if (canEdit) state.focusRegion(r) }
                )
            }
        }

        // 比例尺 / 显示范围
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            InfoCard(
                modifier = Modifier.weight(1f),
                title = "比例尺（内容缩放）",
                value = "%.2fx".format(state.zoom),
                enabled = canEdit,
                onMinus = {
                    if (canEdit) {
                        state.apply(
                            SlotProperty.MAP_ZOOM,
                            (state.zoom - 0.1f).coerceIn(MapState.ZOOM_MIN, MapState.ZOOM_MAX)
                        )
                    }
                },
                onPlus = {
                    if (canEdit) {
                        state.apply(
                            SlotProperty.MAP_ZOOM,
                            (state.zoom + 0.1f).coerceIn(MapState.ZOOM_MIN, MapState.ZOOM_MAX)
                        )
                    }
                }
            )
            InfoCard(
                modifier = Modifier.weight(1f),
                title = "显示范围（底座）",
                value = "%d%%".format((state.rangeFraction * 100f).toInt()),
                enabled = canEdit,
                onMinus = {
                    if (canEdit) {
                        state.adjustRange(-0.05f)
                    }
                },
                onPlus = {
                    if (canEdit) {
                        state.adjustRange(0.05f)
                    }
                }
            )
        }

        // 渲染风格
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("渲染风格", Modifier.width(110.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RenderStyle.entries.forEach { s ->
                    Chip(
                        text = s.label,
                        selected = state.renderStyle == s,
                        enabled = canEdit,
                        onClick = {
                            if (canEdit) {
                                state.selectRenderStyle(s)
                            }
                        }
                    )
                }
            }
        }

        // 地图基座 + 复位
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("地图基座", Modifier.width(110.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(
                    text = "方形",
                    selected = !state.circle,
                    enabled = canEdit,
                    onClick = { if (canEdit && state.circle) state.toggleShape() }
                )
                Chip(
                    text = "圆形",
                    selected = state.circle,
                    enabled = canEdit,
                    onClick = { if (canEdit && !state.circle) state.toggleShape() }
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Chip(
                text = if (state.followHead) "跟随：开" else "跟随：关",
                selected = state.followHead,
                enabled = canEdit,
                onClick = { if (canEdit) onToggleFollow() }
            )
            Spacer(modifier = Modifier.width(8.dp))
            ActionButton(text = "复位视图", onClick = { if (canEdit) onResetView() }, enabled = canEdit)
        }

        // 联机（主机 / 搜索主机 / 退出联机）
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("联机", Modifier.width(110.dp))
            Text(
                text = if (netRole == NetRole.IDLE) "未联机" else netStatus,
                color = TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (netRole == NetRole.IDLE) {
                ActionButton(text = "创建主机", onClick = onStartHost)
                Spacer(modifier = Modifier.width(8.dp))
                ActionButton(text = "搜索主机", onClick = onSearchHost)
            } else {
                ActionButton(text = "退出联机", onClick = onExitNet)
            }
        }

        // 空间标识（标识点手势定位；不参与网络同步）
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("空间标识", Modifier.width(110.dp))
            Text(
                text = when {
                    locating -> "手势定位中…"
                    markerLocalized -> "标识点：已定位"
                    else -> "标识点：未定位"
                },
                color = if (markerLocalized) Color(0xFF8FD3A0) else TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            ActionButton(
                text = if (locating) "定位中…" else "定位标识点",
                onClick = onLocateMarker,
                enabled = !locating
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = modifier
    )
}

@Composable
private fun Chip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    val bg = if (selected) Gold.copy(alpha = 0.24f) else Card
    val bd = if (selected) Gold.copy(alpha = 0.85f) else CardBorder
    val fg = when {
        !enabled -> TextSecondary.copy(alpha = 0.45f)
        selected -> Gold
        else -> TextPrimary
    }
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, bd, RoundedCornerShape(12.dp))
            .windowHoverFeedback()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun InfoCard(
    title: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(14.dp))
            .background(Card)
            .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = TextSecondary, fontSize = 11.sp, maxLines = 1)
            Text(text = value, color = Gold, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        RoundButton(text = "−", onClick = onMinus, size = 38, enabled = enabled)
        Spacer(modifier = Modifier.width(6.dp))
        RoundButton(text = "+", onClick = onPlus, size = 38, enabled = enabled)
    }
}

/** 拖拽提示：两列三点。 */
@Composable
private fun DragGrip() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .size(3.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.35f))
                )
                Box(
                    modifier = Modifier
                        .size(3.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.35f))
                )
            }
        }
    }
}

@Composable
private fun ActionButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(12.dp))
            .background(Gold.copy(alpha = 0.18f))
            .border(1.dp, Gold.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
            .windowHoverFeedback()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, color = Gold, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun RoundButton(text: String, onClick: () -> Unit, size: Int, enabled: Boolean = true) {
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .size(size.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
            .windowHoverFeedback()
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StatusBar(state: MapState, netRole: NetRole, netStatus: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(if (netRole == NetRole.OBSERVER) Color(0xFFE8C07A) else Color(0xFF8FD3A0))
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = state.lastAction.ifBlank { "捏住标题栏可拖动窗口" },
            color = TextSecondary,
            fontSize = 10.5.sp,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        if (netRole != NetRole.IDLE) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = netStatus, color = TextSecondary, fontSize = 10.5.sp, maxLines = 1)
        } else {
            Text(text = "双手合十 开/关 · 右手两次开合 跟随锁定", color = TextSecondary, fontSize = 10.5.sp, maxLines = 1)
        }
    }
}
