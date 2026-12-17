package com.gesturemap.spatial.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text

/**
 * 地图状态窗体（纯本地 UI，不参与联机同步）：
 * 固定在基座上方 50cm，实时显示当前城市、视口中心经纬度、渲染风格、基座风格、比例尺/范围、跟随状态。
 *
 * 链路上的 3D 网格均挂了 SortAsUIElementComponent(-0.5f)，保证本 2D 面板不会被 3D 地图/建筑遮挡。
 */
private val StatusPlate = Color(0xFF10161C).copy(alpha = 0.88f)
private val StatusStroke = Color(0xFF6FD6DF).copy(alpha = 0.70f)
private val StatusText = Color(0xFFF2EDE4)
private val StatusMuted = Color(0xFFF2EDE4).copy(alpha = 0.62f)
private val StatusAccent = Color(0xFF6FD6DF)

@Composable
internal fun MapStatusPanel(state: MapState) {
    val (lat, lon) = state.currentViewGeo()
    Column(
        modifier = Modifier
            .width(WindowSizes.STATUS_W.dp)
            .height(WindowSizes.STATUS_H.dp)
            .background(StatusPlate, RoundedCornerShape(20.dp))
            .border(1.4.dp, StatusStroke, RoundedCornerShape(20.dp))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(18.dp)
                    .background(StatusAccent, RoundedCornerShape(2.dp))
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "地图状态 · ${state.city.label}",
                color = StatusText,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "本地 UI",
                color = StatusMuted,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.12f))
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "当前经纬度", color = StatusMuted, fontSize = 12.sp, modifier = Modifier.width(96.dp))
            Text(
                text = formatGeo(lat, lon),
                color = StatusAccent,
                fontSize = 19.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
        StatusRow("渲染风格", state.renderStyle.label)
        StatusRow("地图基座", if (state.circle) "圆形" else "方形")
        StatusRow("比例尺 / 范围", "%.2fx · %d%%".format(state.zoom, (state.rangeFraction * 100f).toInt()))
        StatusRow("跟随锁定", if (state.followHead) "开" else "关")
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, color = StatusMuted, fontSize = 12.sp, modifier = Modifier.width(96.dp))
        Text(text = value, color = StatusText, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 状态面板设计尺寸（dp）；与 WindowPose.STATUS_DP_W/H 保持一致。 */
private object WindowSizes {
    const val STATUS_W = 460
    const val STATUS_H = 280
}
