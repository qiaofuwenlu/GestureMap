package com.gesturemap.spatial.gesture.slot

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromBasis
import com.gesturemap.spatial.gesture.quatFromEulerUnity
import com.gesturemap.spatial.gesture.rotate

/** 锚点位姿（Stage 全局坐标）：位置 + 只含 yaw 的朝向。 */
data class SlotAnchorPose(val position: Vec3, val rotation: Quat4)

/** 面板（视频/黑底）在世界中的位姿与基向量。 */
data class SlotPanelPose(
    val position: Vec3,
    val rotation: Quat4,
    val forward: Vec3,
    val right: Vec3,
    val up: Vec3
)

/** 视频相对黑底沿 −f 的偏移（米），避免 z-fighting。 */
const val SLOT_VIDEO_LIFT_M = 0.005f

/** 默认重置距离：头部前方 1.5m。 */
const val SLOT_RESET_DISTANCE_M = 1.5f

/**
 * 把头部朝向投影到水平面，得到只含 yaw 的锚点旋转。
 *
 * 为什么去掉 pitch/roll：面板必须保持竖直；位置的水平/深度轴只取相机 yaw（用户裁决）。
 * 头部前向在 XZ 上退化时（抬头/低头 90°）回退到 -Z，避免 NaN。
 */
fun yawOnlyAnchorRotation(headRotation: Quat4): Quat4 {
    val f = rotate(headRotation, Vec3(0f, 0f, -1f))
    val flat = Vec3(f.x, 0f, f.z)
    val forward = if (flat.isNearZero()) Vec3(0f, 0f, -1f) else flat.normalized()
    val up = Vec3(0f, 1f, 0f)
    val right = forward.cross(up).normalized()
    if (right.isNearZero()) return Quat4(0f, 0f, 0f, 1f)
    return quatFromBasis(right, up, -forward).normalized()
}

/**
 * 重置锚点：头部 XZ + 前向 1.5m，y=头部高度，yaw=头部 yaw。
 * 面板位置本身由 [computePanelPose] 再加上 posX/posY/posZDepth。
 */
fun resetAnchorPose(
    headPosition: Vec3,
    headRotation: Quat4,
    distance: Float = SLOT_RESET_DISTANCE_M
): SlotAnchorPose {
    val rotation = yawOnlyAnchorRotation(headRotation)
    val forward = rotate(rotation, Vec3(0f, 0f, -1f))
    return SlotAnchorPose(
        position = Vec3(
            headPosition.x + forward.x * distance,
            headPosition.y,
            headPosition.z + forward.z * distance
        ),
        rotation = rotation
    )
}

/**
 * 跟随锚点：与 [resetAnchorPose] 同构，但**保留完整头部旋转**（含 pitch/roll）。
 *
 * 2026-12-07 用户要求（第七轮）：跟随应等价于「Unity 里把视频网格挂成摄像机的子物体」——
 * 触发瞬间的相对位姿被冻结，之后头显 6DoF 怎么动、面板就怎么跟。
 *
 * 锚点放在「头部沿**当前视线**前方 [distance] 米」，因此 `posZDepth = 0` 时面板正好落在
 * 视野正前方 1.5m、且正面朝向使用者（面板 −Z 与视线同向）。
 *
 * 与 [resetAnchorPose] 的差别只有旋转：那条把 pitch/roll 投影掉（面板保持竖直），
 * 这条不投影（面板随头显一起俯仰）。
 */
fun followAnchorPose(
    headPosition: Vec3,
    headRotation: Quat4,
    distance: Float = SLOT_RESET_DISTANCE_M
): SlotAnchorPose {
    val rotation = headRotation.normalized()
    val forward = rotate(rotation, Vec3(0f, 0f, -1f))
    return SlotAnchorPose(
        position = headPosition + forward * distance,
        rotation = rotation
    )
}

/**
 * 面板位姿：
 * ```
 * pos = anchor + right*posX + up*posY − f*posZDepth   // 正深度=靠近用户
 * q   = anchorQuat × localEuler(rotX, rotY, rotZ)
 * ```
 */
fun computePanelPose(
    anchor: SlotAnchorPose,
    posX: Float,
    posY: Float,
    posZDepth: Float,
    rotX: Float,
    rotY: Float,
    rotZ: Float
): SlotPanelPose {
    val right = rotate(anchor.rotation, Vec3(1f, 0f, 0f))
    val up = rotate(anchor.rotation, Vec3(0f, 1f, 0f))
    val forward = rotate(anchor.rotation, Vec3(0f, 0f, -1f))
    val position = anchor.position +
        right * posX +
        up * posY -
        forward * posZDepth
    val rotation = anchor.rotation * quatFromEulerUnity(rotX, rotY, rotZ)
    return SlotPanelPose(position, rotation.normalized(), forward, right, up)
}

/** 视频面板相对黑底沿 −f 抬 5mm（面板自身法线方向，避免 z-fighting）。 */
fun videoLiftPosition(bg: SlotPanelPose, liftM: Float = SLOT_VIDEO_LIFT_M): Vec3 =
    bg.position - bg.forward * liftM
