package com.gesturemap.spatial.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
 * 地标标签 / POI 信息卡片（纯本地 UI，不参与联机同步）。
 *
 * 当主界面或手势把地区聚焦到某个地标（region != ALL）时，卡片显示在对应地标上方，
 * 给出地标名、所属城市、经纬度与地图局部坐标；region=ALL 时内容为空（实体被 park）。
 */
private val PoiPlate = Color(0xFF1A1512).copy(alpha = 0.90f)
private val PoiBorder = Color(0xFFFFC18A).copy(alpha = 0.85f)
private val PoiText = Color(0xFFF2EDE4)
private val PoiMuted = Color(0xFFF2EDE4).copy(alpha = 0.62f)
private val PoiAccent = Color(0xFFFF8A3D)
private val PoiCyan = Color(0xFF6FD6DF)

@Composable
internal fun LandmarkCardPanel(state: MapState) {
    val r = state.region
    if (r == RegionOption.ALL) return
    val (lat, lon) = geoFromMapLocal(state.city, r.x.toDouble(), r.y.toDouble())
    Column(
        modifier = Modifier
            .width(320.dp)
            .background(PoiPlate, RoundedCornerShape(18.dp))
            .border(1.4.dp, PoiBorder, RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(PoiAccent, CircleShape)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = r.label,
                color = PoiText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "POI",
                color = PoiAccent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
        Text(
            text = "${state.city.label} · 地标定位",
            color = PoiMuted,
            fontSize = 11.sp,
            maxLines = 1
        )
        Text(
            text = formatGeo(lat, lon),
            color = PoiCyan,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
        Text(
            text = "地图坐标  E %+.0f m · N %+.0f m".format(r.x, r.y),
            color = PoiMuted,
            fontSize = 11.sp,
            maxLines = 1
        )
    }
}
