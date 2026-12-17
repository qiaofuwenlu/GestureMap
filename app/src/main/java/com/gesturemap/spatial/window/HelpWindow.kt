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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** 联机说明窗体（纯本地 UI，不参与联机同步）。设计 700×600dp，实体缩放 0.64。 */
private val HelpPlate = Color(0xFF1B1A19).copy(alpha = 0.92f)
private val HelpStroke = Color.White.copy(alpha = 0.16f)
private val HelpText = Color(0xFFF2EDE4)
private val HelpMuted = Color(0xFFF2EDE4).copy(alpha = 0.66f)
private val HelpOrange = Color(0xFFFF8A3D)
private val HelpAccent = Color(0xFF6FD6DF)

/** 联机说明中的定位示意图（与操作说明共用的本地图示资源）。 */
private const val HELP_GUIDE_ASSET = "guide/05_marker_sync.png"

@Composable
private fun rememberHelpBitmap(): Bitmap? = remember {
    runCatching {
        AppContext.app.assets.open(HELP_GUIDE_ASSET).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}

@Composable
fun HelpWindowHost(
    onClose: () -> Unit,
    onDrag: (fractionX: Float, fractionY: Float) -> Unit,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(WindowPose.HELP_DP_W.dp)
            .height(WindowPose.HELP_DP_H.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(HelpPlate)
            .border(1.4.dp, HelpStroke, RoundedCornerShape(28.dp))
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
                        .background(HelpOrange, RoundedCornerShape(3.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "联机说明 · 坐标同步与联机步骤",
                        color = HelpText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Text(
                        text = "本地说明窗口（不同步）· 捏住标题栏可拖动",
                        color = HelpMuted,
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
                    Text(text = "×", color = HelpText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.15f))
            )
            val bitmap = rememberHelpBitmap()
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.width(240.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(4f / 3f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0B131C))
                            .border(1.dp, HelpStroke, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "标识点定位示意图",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Text(
                        text = "定位示意：右拇指=标识点位置，右食指=正方向",
                        color = HelpMuted,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 2
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HelpSection(
                        title = "一、如何联机（同一局域网 UDP 6650）",
                        lines = listOf(
                            "1. 所有设备连接同一个 Wi-Fi / 局域网；",
                            "2. 一台设备作为主机：主界面「联机」区点击「创建主机」；",
                            "3. 其他设备点击「搜索主机」，自动发现并加入，成为观察者；",
                            "4. 观察者只读；任何一端点击「退出联机」即可恢复本地操作。"
                        )
                    )
                    HelpSection(
                        title = "二、如何同步坐标（各端本地对齐「标识点」）",
                        lines = listOf(
                            "1. 主界面「空间标识」区点击「定位标识点」（10 秒内完成）；",
                            "2. 右手拇指尖放到现实中约定的同一参照点，右手食指指向约定的正方向；",
                            "3. 左手食指尖靠近右手拇指尖完成确认；每台设备分别对齐到现实同一位置与朝向；",
                            "4. 标识点本身不同步（各自本地对齐）；所有 3D 内容都挂在标识点下，只同步局部数据。"
                        )
                    )
                    HelpSection(
                        title = "三、同步范围与只读规则",
                        lines = listOf(
                            "同步（主机 → 观察者 1:1）：地图位置/旋转/大小/范围、内容平移与缩放旋转、地标聚焦、",
                            "跟随锁定、城市切换、渲染风格、地图基座（方形/圆形）；",
                            "不同步：「UI」主界面、状态窗体、联机说明窗体、提示条、手部控件可视化、标识点自身；",
                            "观察者：地图编辑按钮置灰、手势控制停用；仍可开关/拖动本地窗体、重新定位标识点、退出联机。"
                        )
                    )
                    HelpSection(
                        title = "四、常见问题",
                        lines = listOf(
                            "· 搜索不到主机：确认同一网段并允许局域网/应用网络访问；",
                            "· 提示主机人数已满：单台主机最多连接 8 个观察者，请等待有人退出；",
                            "· 两边地图没有对齐：各端重新定位同一个现实参照点与同一朝向；",
                            "· 观察者不能操作：属预期设计，退出联机即恢复；",
                            "· 跟随同步：主机右开合两次开/关跟随，观察者端看到地图随主机头显平滑同步移动。"
                        )
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "提示：双手合十开/关主界面；本说明窗口不参与网络同步。",
                    color = HelpMuted,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun HelpSection(title: String, lines: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = title,
            color = HelpAccent,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        for (line in lines) {
            Text(
                text = line,
                color = HelpText,
                fontSize = 11.sp,
                maxLines = 3,
                lineHeight = 14.sp
            )
        }
    }
}
