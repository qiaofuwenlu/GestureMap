package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromEulerUnity
import com.gesturemap.spatial.gesture.rotate
import com.gesturemap.spatial.gesture.slot.SlotProperty
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JoystickMappingTest {

    private fun assertVec(expected: Vec3, actual: Vec3, eps: Float = 1e-4f) {
        assertEquals(expected.x, actual.x, eps)
        assertEquals(expected.y, actual.y, eps)
        assertEquals(expected.z, actual.z, eps)
    }

    @Test
    fun levelBaseMapsWorldPushToLocalXZAndDropsVertical() {
        val rot = quatFromEulerUnity(0f, 0f, 0f)
        val (px, pz) = worldPushToContentPan(Vec3(-0.8f, 0.5f, 0.6f), rot)
        assertEquals(-0.8f, px, 1e-4f)
        assertEquals(0.6f, pz, 1e-4f)
    }

    @Test
    fun worldPushProjectedOntoBasePlaneForArbitraryRotationAndTilt() {
        val rots = listOf(
            quatFromEulerUnity(0f, 35f, 0f),
            quatFromEulerUnity(20f, -70f, 15f),
            quatFromEulerUnity(55f, 120f, -25f),
            quatFromEulerUnity(-12f, 180f, 8f)
        )
        val pushes = listOf(
            Vec3(1f, 0f, 0f),
            Vec3(0f, 0f, 1f),
            Vec3(0f, 1f, 0f),
            Vec3(0.4f, -0.2f, -0.7f),
            Vec3(-0.3f, 0.9f, 0.3f)
        )
        for (r in rots) {
            val baseNormal = rotate(r, Vec3(0f, 1f, 0f))
            for (w in pushes) {
                val (px, pz) = worldPushToContentPan(w, r)
                // 内容在 frame 本地平移 (px,0,pz) 对应的世界位移
                val worldMove = rotate(r, Vec3(px, 0f, pz))
                // 期望 = 世界推动向量在基座平面上的投影
                val expected = w - baseNormal * w.dot(baseNormal)
                assertVec(expected, worldMove)
            }
        }
    }

    @Test
    fun pushRightOfUserMovesWorldRightRegardlessOfBaseYaw() {
        val pushRightWorld = Vec3(1f, 0f, 0f)
        for (yaw in listOf(0f, 30f, 90f, -135f, 180f)) {
            val rot = quatFromEulerUnity(0f, yaw, 0f)
            val (px, pz) = worldPushToContentPan(pushRightWorld, rot)
            val worldMove = rotate(rot, Vec3(px, 0f, pz))
            assertEquals(1f, worldMove.x, 1e-4f)
            assertEquals(0f, worldMove.y, 1e-4f)
            assertEquals(0f, worldMove.z, 1e-4f)
        }
    }

    @Test
    fun contentYawDoesNotChangeWorldPanDirection() {
        // ClippedMapMesh：v = t + zoom * R(yaw) * p；增量加到 t 上，与 yaw 无关。
        val push = Vec3(0.7f, 0f, -0.4f)
        val rot = quatFromEulerUnity(10f, 60f, 5f)
        val (px, pz) = worldPushToContentPan(push, rot)
        val normal = rotate(rot, Vec3(0f, 1f, 0f))
        val expected = push - normal * push.dot(normal)
        assertVec(expected, rotate(rot, Vec3(px, 0f, pz)))
        for (yaw in listOf(0f, 45f, 90f, 180f, -120f)) {
            val mapX = 123f
            val mapZ = -456f
            val rad = Math.toRadians(yaw.toDouble())
            val cy = kotlin.math.cos(rad).toFloat()
            val sy = kotlin.math.sin(rad).toFloat()
            val beforeX = mapX * cy + mapZ * sy
            val beforeZ = -mapX * sy + mapZ * cy
            val afterX = px + mapX * cy + mapZ * sy
            val afterZ = pz - mapX * sy + mapZ * cy
            assertEquals(px, afterX - beforeX, 1e-4f)
            assertEquals(pz, afterZ - beforeZ, 1e-4f)
        }
    }

    @Test
    fun contentYawChangeRotatesPannedContentAroundBaseCenter() {
        val st = MapState()
        st.zoom = 1.3f
        st.panX = 200f
        st.panZ = -90f
        val pX = 300f
        val pZ = 150f
        fun viewPoint(): Pair<Float, Float> {
            val rad = Math.toRadians(st.contentYawDeg.toDouble())
            val cy = kotlin.math.cos(rad).toFloat()
            val sy = kotlin.math.sin(rad).toFloat()
            val vx = st.panX + st.zoom * (pX * cy + pZ * sy)
            val vz = st.panZ + st.zoom * (-pX * sy + pZ * cy)
            return vx to vz
        }
        val geoBefore = st.currentViewGeo()
        val before = viewPoint()
        st.apply(SlotProperty.MAP_CONTENT_YAW, 90f)
        val after = viewPoint()
        // 整个已平移内容绕基座中心（frame 原点）旋转 90°：x' = z, z' = -x
        assertEquals(before.second, after.first, 1e-3f)
        assertEquals(-before.first, after.second, 1e-3f)
        // pan 同步按 R(90°) 旋转
        assertEquals(-90f, st.panX, 1e-3f)
        assertEquals(-200f, st.panZ, 1e-3f)
        // 视口中心对应的地理坐标不变（确实绕基座中心旋转）
        val geoAfter = st.currentViewGeo()
        assertEquals(geoBefore.first, geoAfter.first, 1e-6)
        assertEquals(geoBefore.second, geoAfter.second, 1e-6)
    }

    @Test
    fun geoViewCenterFollowsCityCenterAndPanDirections() {
        val st = MapState()
        val (lat0, lon0) = st.currentViewGeo()
        assertEquals(st.city.centerLat, lat0, 1e-6)
        assertEquals(st.city.centerLon, lon0, 1e-6)

        // 内容向东（本地 +X）移动 → 视口看到地图西侧（经度减小、纬度不变）
        st.panX = 1000f
        val (lat1, lon1) = st.currentViewGeo()
        assertEquals(lat0, lat1, 1e-4)
        assertTrue(lon1 < lon0)

        // 内容向北（本地 -Z）移动 → 视口看到地图南侧（纬度减小）
        st.panX = 0f
        st.panZ = -800f
        val (lat2, lon2) = st.currentViewGeo()
        assertEquals(lon0, lon2, 1e-4)
        assertTrue(lat2 < lat1)
    }
}
