package com.gesturemap.spatial.content

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gesturemap.spatial.gesture.slot.SlotProperty
import com.pico.spatial.ui.design.Text

/**
 * 槽位路径的 HUD 状态（数据驱动）。
 *
 * 优先级（2026-12-06 用户裁决）：瞬时提示（0.5~0.9s）> 控制中（属性名|值）> 隐藏。
 * “手部权限未授权”是常显状态行，不随控制位隐藏；右上角标识在新路径不再挂载。
 */
class SlotHudState {

    var title by mutableStateOf("")
        private set
    var detail by mutableStateOf("")
        private set
    var status by mutableStateOf("")
        private set

    /** 控制中/瞬时提示时点亮（与环的 ACTIVE 配色一致）。 */
    var active by mutableStateOf(false)
        private set

    val visible: Boolean
        get() = title.isNotEmpty() || status.isNotEmpty()

    private var activeProp: SlotProperty? = null
    private var activeLabel = ""
    private var transientText = ""
    private var transientUntilMs = 0L

    /** 由 runtime 每帧同步当前 owner；null=没有控制位。 */
    fun setActive(prop: SlotProperty?, label: String) {
        activeProp = prop
        activeLabel = label
    }

    /** 点击/重置/跟随/控制位被占用等一次性提示。 */
    fun showTransient(text: String, nowMs: Long, durationMs: Long = 900L) {
        transientText = text
        transientUntilMs = nowMs + durationMs
    }

    /** 每帧调用：处理瞬时提示过期并只在文案变化时写 Compose 状态。 */
    fun update(nowMs: Long, handAvailable: Boolean) {
        if (transientUntilMs != 0L && nowMs >= transientUntilMs) {
            transientText = ""
            transientUntilMs = 0L
        }
        val t = when {
            transientText.isNotEmpty() -> transientText
            activeProp != null -> SlotPropertyUi.name(activeProp!!)
            else -> ""
        }
        val d = when {
            transientText.isNotEmpty() -> ""
            activeProp != null -> activeLabel
            else -> ""
        }
        val s = if (handAvailable) "" else "手部权限未授权"
        val lit = transientText.isNotEmpty() || activeProp != null

        if (title != t) title = t
        if (detail != d) detail = d
        if (status != s) status = s
        if (active != lit) active = lit
    }
}

private val SLOT_HUD_IDLE = Color(0.6f, 0.6f, 0.6f, 0.5f)
private val SLOT_HUD_ACTIVE = Color(0.9f, 0.9f, 0.9f, 0.8f)
private val SLOT_HUD_GOLD = Color(0xFFD9B877)

/**
 * 左上角 HUD：一行“属性|值”，下方可带常显状态行。
 * 无内容时整块隐藏（返回空组合，AttachmentPanel 会收成 0 尺寸）。
 */
@Composable
internal fun SlotHudPanel(state: SlotHudState) {
    if (!state.visible) return
    val tint = if (state.active) SLOT_HUD_ACTIVE else SLOT_HUD_IDLE
    val secondary = SLOT_HUD_GOLD.copy(alpha = tint.alpha)
    // 2026-12-08 用户要求：左上/右上 HUD 底板降到原来的 60%（0.92/0.85 → 0.552/0.51）。
    val plateAlpha = if (state.active) 0.552f else 0.51f

    Column(
        modifier = Modifier
            .background(Color(0xFF0A0F14).copy(alpha = plateAlpha), RoundedCornerShape(10.dp))
            .border(1.dp, tint, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        if (state.title.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(14.dp)
                        .background(SLOT_HUD_GOLD.copy(alpha = tint.alpha), RoundedCornerShape(1.dp))
                )
                Text(
                    text = state.title,
                    color = tint,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
                if (state.detail.isNotEmpty()) {
                    Text(
                        text = ":",
                        color = secondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = state.detail,
                        color = secondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
            }
        }
        if (state.status.isNotEmpty()) {
            Text(
                text = state.status,
                color = secondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/**
 * 共享浮动标签：只保留一块，每帧由 runtime 摆到当前 owner 的标签位；无 owner 时 park。
 * 固定宽高，避免 AttachmentPanel 被测量成巨型白面。
 */
@Composable
internal fun SlotLabelPanel(text: String) {
    Box(
        modifier = Modifier.width(72.dp).height(30.dp),
        contentAlignment = Alignment.Center
    ) {
        if (text.isNotEmpty()) {
            Text(
                text = text,
                color = Color(0xFFEAF7FF),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
    }
}

/**
 * 跟随状态提示（右上角，2026-12-07 用户要求）：
 * 仅在跟随开启时显示「右手快速开合两次关闭跟随」，关闭跟随立即隐藏。
 * 固定宽高，避免 AttachmentPanel 被测量成巨型白面。
 */
@Composable
internal fun SlotFollowHintPanel(show: Boolean) {
    Box(
        modifier = Modifier.width(260.dp).height(34.dp),
        contentAlignment = Alignment.Center
    ) {
        if (show) {
            Row(
                modifier = Modifier
                    .background(
                        Color(0xFF0A0F14).copy(alpha = 0.528f),
                        RoundedCornerShape(10.dp)
                    )
                    .border(1.dp, SLOT_HUD_ACTIVE, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "右手快速开合两次关闭跟随",
                    color = SLOT_HUD_ACTIVE,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * 视野下方提示（主界面未打开时显示）：双掌合拢打开配置窗体。
 * 固定宽高，避免 AttachmentPanel 被测量成巨型白面。
 */
@Composable
internal fun BottomOpenHintPanel(show: Boolean) {
    Box(
        modifier = Modifier.width(360.dp).height(34.dp),
        contentAlignment = Alignment.Center
    ) {
        if (show) {
            Row(
                modifier = Modifier
                    .background(
                        Color(0xFF0A0F14).copy(alpha = 0.56f),
                        RoundedCornerShape(10.dp)
                    )
                    .border(1.dp, SLOT_HUD_ACTIVE.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "双掌合拢打开配置窗体",
                    color = SLOT_HUD_ACTIVE,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}
