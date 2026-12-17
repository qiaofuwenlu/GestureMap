package com.gesturemap.spatial.window

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gesturemap.spatial.platform.AppContext
import com.pico.spatial.ui.design.Text

/**
 * 操作说明窗体（纯本地 UI，不参与联机同步）。
 * 与联机说明窗体同尺寸（700×600dp，实体缩放 0.64），多页翻页；
 * 默认第一页为「双手合拢」操作说明。
 */
private val GuidePlate = Color(0xFF1A1D21).copy(alpha = 0.93f)
private val GuideStroke = Color.White.copy(alpha = 0.16f)
private val GuideText = Color(0xFFF2EDE4)
private val GuideMuted = Color(0xFFF2EDE4).copy(alpha = 0.66f)
private val GuideAccent = Color(0xFF6FD6DF)
private val GuideGold = Color(0xFFE8C07A)

private data class GuideSection(val title: String, val lines: List<String>)
private data class GuidePage(
    val title: String,
    val imageAsset: String,
    val sections: List<GuideSection>
)

private val GUIDE_PAGES: List<GuidePage> = listOf(
    GuidePage(
        title = "第 1 页 · 双手合拢（打开 / 关闭主界面）",
        imageAsset = "guide/01_two_palms_close.png",
        sections = listOf(
            GuideSection(
                "动作要领",
                listOf(
                    "1. 双手掌心相对、四指自然伸直并相互靠近；",
                    "2. 双掌根（中指掌指关节）距离 ≤ 18cm，拇指/食指/中指指尖距离 ≤ 5cm，手指伸直角 ≥ 120°；",
                    "3. 连续保持约 0.12 秒即触发一次，保持不动不会重复触发。"
                )
            ),
            GuideSection(
                "触发效果",
                listOf(
                    "· 合拢一次：打开地图配置主界面；再次合拢：收起主界面。",
                    "· 主界面显示时：所有手势地图控制停用，可捏住标题栏拖动窗口，点击各按钮操作。",
                    "· 主界面未打开时：视野下方会显示“双掌合拢打开配置窗体”提示。"
                )
            )
        )
    ),
    GuidePage(
        title = "第 2 页 · 左手手势（缩放 / 旋转 / 摇杆 / 位置）",
        imageAsset = "guide/02_left_hand_controls.png",
        sections = listOf(
            GuideSection(
                "左手四指环与掌心",
                listOf(
                    "· 左手四指环 + 左拇指：比例尺（内容缩放，0.5x–2.5x）。",
                    "· 左手四指环 + 右食指：内容绕中心水平旋转。",
                    "· 左手掌心环 + 右食指：虚拟摇杆，按推动方向平移地图内容，速度约每秒当前显示尺寸的 15%。"
                )
            ),
            GuideSection(
                "左手三条直滑条（右手食指操作）",
                listOf(
                    "· 大鱼际条：地图垂直位置（Y）；小鱼际条：地图水平位置（X）；虎口条：地图深度位置（Z）。"
                )
            ),
            GuideSection(
                "左手两次开合",
                listOf(
                    "· 快速张开再握拳两次：把地图基座移回用户面前（前方 1.5m、低于设备 50cm、朝向对齐用户）。"
                )
            )
        )
    ),
    GuidePage(
        title = "第 3 页 · 右手手势（大小 / 范围 / 旋转 / 基座 / 跟随）",
        imageAsset = "guide/03_right_hand_controls.png",
        sections = listOf(
            GuideSection(
                "右手四指环与掌心",
                listOf(
                    "· 右手四指环 + 右拇指：整图大小（含底座一起缩放）。",
                    "· 右手四指环 + 左食指：显示内容范围（底座长宽/半径 35%–100%）。",
                    "· 右手掌心环 + 左食指单击：地图基座在方形 / 圆形之间切换。"
                )
            ),
            GuideSection(
                "右手三条直滑条（左手食指操作）",
                listOf(
                    "· 大鱼际条：整图绕 Y 轴旋转；小鱼际条：整图绕 X 轴俯仰；虎口条：整图绕 Z 轴翻滚。"
                )
            ),
            GuideSection(
                "右手两次开合",
                listOf(
                    "· 快速张开再握拳两次：切换“跟随锁定”。开启后地图随头显 6DoF 移动，右上角显示提示；关闭后固定在当前空间位置。"
                )
            )
        )
    ),
    GuidePage(
        title = "第 4 页 · 主界面按钮与联机",
        imageAsset = "guide/04_main_panel.png",
        sections = listOf(
            GuideSection(
                "地图配置",
                listOf(
                    "· 城市：切换 5 个真实 OSM 城市；地区：选择当前城市的地标并聚焦到视口中心。",
                    "· 比例尺 / 显示范围：内容缩放与底座显示范围；渲染风格：经典 / 夜景 / 线框。",
                    "· 地图基座：方形 / 圆形；跟随开关与“复位视图”：复位全部视图并移到面前。"
                )
            ),
            GuideSection(
                "空间标识与联机",
                listOf(
                    "· 定位标识点：按提示用右手拇指/食指与左手食指完成本地标识点对齐（10 秒内）。",
                    "· 联机：同一局域网 UDP 6650；一台设备点“创建主机”，其他设备点“搜索主机”加入成为观察者。",
                    "· 观察者只读；点“退出联机”恢复本地操作。"
                )
            )
        )
    ),
    GuidePage(
        title = "第 5 页 · 同步规则、定位标识点与手势小贴士",
        imageAsset = "guide/05_marker_sync.png",
        sections = listOf(
            GuideSection(
                "联机同步范围",
                listOf(
                    "· 主机操作 1:1 同步给观察者（含跟随）；只同步 3D 内容，不同步 UI、窗口、HUD 和标识点本身。",
                    "· 各端分别用手势把标识点对齐到现实同一位置与朝向；单台主机最多连接 8 个观察者。",
                    "· 主机退出或连接 3 秒无状态时，观察者会自动退出联机并恢复可编辑。"
                )
            ),
            GuideSection(
                "定位标识点手势",
                listOf(
                    "· 右手拇指尖 = 标识点位置；右拇指向右食指方向 = 正方向（仅水平朝向）；左食指尖靠近右拇指尖确认。",
                    "· 定位期间暂停主界面开关和手部控件控制；超时 10 秒会保留最后有效位姿。"
                )
            ),
            GuideSection(
                "防误触与操作提示",
                listOf(
                    "· 握拳门：同一只手有 2 根以上手指明显弯曲（DIP+PIP > 80°）时，该手四指环暂停，避免握拳误触。",
                    "· 直滑条需沿条方向滑动，到边界即停止；所有控件可视化会在掌心/手背显示环、条与触点。"
                )
            )
        )
    )
)

@Composable
private fun rememberGuideBitmap(assetPath: String): Bitmap? = remember(assetPath) {
    runCatching {
        AppContext.app.assets.open(assetPath).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}

@Composable
fun OperationGuideWindowHost(
    open: Boolean,
    onClose: () -> Unit,
    onDrag: (fractionX: Float, fractionY: Float) -> Unit,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 每次重新打开都回到第 1 页（双手合拢）
    var page by remember(open) { mutableStateOf(0) }
    val safePage = page.coerceIn(0, GUIDE_PAGES.lastIndex)
    val current = GUIDE_PAGES[safePage]

    Box(
        modifier = modifier
            .width(WindowPose.HELP_DP_W.dp)
            .height(WindowPose.HELP_DP_H.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(GuidePlate)
            .border(1.4.dp, GuideStroke, RoundedCornerShape(28.dp))
    ) {
        val density = LocalDensity.current
        val panelWpx = with(density) { WindowPose.HELP_DP_W.dp.toPx() }
        val panelHpx = with(density) { WindowPose.HELP_DP_H.dp.toPx() }
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .pointerInput(panelWpx, panelHpx) {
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
                    .padding(start = 22.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(6.dp)
                        .height(24.dp)
                        .background(GuideAccent, RoundedCornerShape(3.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "操作说明 · 手势与界面指南",
                        color = GuideText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Text(
                        text = "本地说明窗口（不同步）· 捏住标题栏可拖动",
                        color = GuideMuted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                        .windowHoverFeedback()
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "×", color = GuideText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.15f))
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = current.title,
                    color = GuideGold,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${safePage + 1} / ${GUIDE_PAGES.size}",
                    color = GuideMuted,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            val bitmap = rememberGuideBitmap(current.imageAsset)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(296.dp)
                        .aspectRatio(4f / 3f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0B131C))
                        .border(1.dp, GuideStroke, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = current.title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    current.sections.forEach { section ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = section.title,
                                color = GuideAccent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                            section.lines.forEach { line ->
                                Text(
                                    text = line,
                                    color = GuideText,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GuideNavButton(
                    text = "上一页",
                    enabled = safePage > 0,
                    onClick = { if (page > 0) page-- }
                )
                Text(
                    text = "第 ${safePage + 1} / ${GUIDE_PAGES.size} 页",
                    color = GuideMuted,
                    fontSize = 11.sp,
                    maxLines = 1
                )
                GuideNavButton(
                    text = "下一页",
                    enabled = safePage < GUIDE_PAGES.lastIndex,
                    onClick = { if (page < GUIDE_PAGES.lastIndex) page++ }
                )
            }
        }
    }
}

@Composable
private fun GuideNavButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.40f)
            .clip(RoundedCornerShape(12.dp))
            .background(GuideAccent.copy(alpha = 0.16f))
            .border(1.dp, GuideAccent.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
            .windowHoverFeedback()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = GuideAccent,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}
