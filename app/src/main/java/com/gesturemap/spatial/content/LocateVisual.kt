package com.gesturemap.spatial.content

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gesturemap.spatial.platform.AppContext
import com.pico.spatial.ui.design.Text

/**
 * 标识点手势定位的可视化图片（本地 UI，不参与同步）：
 * - 提示面板里的右手手背示意图（拇指/食指与锚点箭头高亮，说明「拇指=标识点、食指=方向」）；
 * - 3D 空间中代表锚点的右手手背定位标识：水平放置并随锚点位置/旋转移动（不再实时朝向用户）。
 * 图片资源 `assets/ring/locate_hand_back.png`（1024×1024 透明底右手手背）。
 */
private const val LOCATE_HAND_ASSET = "ring/locate_hand_back.png"

@Composable
private fun rememberLocateHandBitmap(): Bitmap? = remember {
    runCatching {
        AppContext.app.assets.open(LOCATE_HAND_ASSET).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}

/** 定位提示面板：右侧文字说明 + 左侧右手掌定位图。 */
@Composable
internal fun LocateNoticePanel(show: Boolean, text: String) {
    val bitmap = rememberLocateHandBitmap()
    Box(
        modifier = Modifier.width(820.dp).height(160.dp),
        contentAlignment = Alignment.Center
    ) {
        if (show) {
            Row(
                modifier = Modifier
                    .background(
                        Color(0xFF0A0F14).copy(alpha = 0.62f),
                        RoundedCornerShape(12.dp)
                    )
                    .border(1.dp, Color(0xFFD9B877), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "右手手背定位图",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(132.dp)
                    )
                }
                Column(
                    modifier = Modifier.padding(start = 12.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = "正在使用手势定位（右手手背定位图）",
                        color = Color(0xFFD9B877),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Text(
                        text = text,
                        color = Color(0xFFE5E5E5),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 4
                    )
                }
            }
        }
    }
}

/** 3D 空间中的右手手背定位标识（透明底 PNG，水平放置）；无内容时由宿主 park 到远处。 */
@Composable
internal fun LocateMarkerHandPanel() {
    val bitmap = rememberLocateHandBitmap() ?: return
    Box(
        modifier = Modifier
            .width(220.dp)
            .height(220.dp),
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "标识点右手手背定位图",
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(220.dp)
        )
    }
}
