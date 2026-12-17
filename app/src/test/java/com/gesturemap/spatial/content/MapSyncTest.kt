package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.MarkerLocator
import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.quatFromEulerUnity
import com.gesturemap.spatial.gesture.rotate
import com.gesturemap.spatial.gesture.slot.yawOnlyAnchorRotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapSyncTest {

    private fun sampleState() = MapState().apply {
        zoom = 1.7f
        contentYawDeg = 33f
        panX = 120f
        panZ = -80f
        posX = 0.12f
        posY = -0.07f
        posDepth = 0.21f
        mapScale = 1.25f
        range01 = 0.62f
        rotXDeg = 12f
        rotYDeg = -25f
        rotZDeg = 7f
        basePos = Vec3(0.3f, 0.8f, -1.2f)
        baseRot = Quat4(0.1f, 0.2f, 0.3f, 0.927f).normalized()
        followHead = true
        circle = true
        renderStyle = RenderStyle.NIGHT
        city = CityOption.LUJIAZUI
        region = RegionOption.ORIENTAL_PEARL
    }

    @Test
    fun snapshotRoundTripKeepsAllFields() {
        val source = sampleState()
        val snap = source.captureSnapshot()
        val target = MapState()
        target.applySnapshot(snap)
        assertEquals(snap, target.captureSnapshot())
        assertEquals(1.7f, target.zoom, 0f)
        assertEquals(true, target.followHead)
        assertEquals(true, target.circle)
        assertEquals(RenderStyle.NIGHT, target.renderStyle)
        assertEquals(RegionOption.ORIENTAL_PEARL, target.region)
    }

    @Test
    fun selectCityResetsViewAndSwitchesCity() {
        val state = sampleState()
        state.panX = 300f
        state.panZ = -200f
        state.zoom = 2f
        state.contentYawDeg = 45f
        state.region = RegionOption.SHANGHAI_TOWER
        state.selectCity(CityOption.GUOMAO)
        assertEquals(CityOption.GUOMAO, state.city)
        assertEquals(0f, state.panX, 0f)
        assertEquals(0f, state.panZ, 0f)
        assertEquals(1f, state.zoom, 0f)
        assertEquals(0f, state.contentYawDeg, 0f)
        assertEquals(RegionOption.ALL, state.region)
    }

    @Test
    fun regionOptionsFollowCurrentCity() {
        assertEquals(
            listOf(RegionOption.ALL, RegionOption.SHANGHAI_TOWER, RegionOption.SWFC,
                RegionOption.JINMAO, RegionOption.ORIENTAL_PEARL),
            RegionOption.forCity(CityOption.LUJIAZUI)
        )
        for (c in CityOption.entries) {
            val list = RegionOption.forCity(c)
            assertEquals(5, list.size)
            assertEquals(RegionOption.ALL, list.first())
            assertEquals("regions of ${c.id} must be unique", list.size, list.toSet().size)
        }
        assertTrue(RegionOption.CITIC_TOWER in RegionOption.forCity(CityOption.GUOMAO))
        assertTrue(RegionOption.PING_AN in RegionOption.forCity(CityOption.FUTIAN))
        assertTrue(RegionOption.CANTON_TOWER in RegionOption.forCity(CityOption.ZHUJIANG))
        assertTrue(RegionOption.HZ_GRAND_THEATRE in RegionOption.forCity(CityOption.QIANJIANG))
    }

    @Test
    fun readOnlyBlocksRenderStyleAndCitySelection() {
        val state = MapState()
        state.readOnly = true
        state.selectCity(CityOption.GUOMAO)
        assertEquals(CityOption.LUJIAZUI, state.city)
        state.selectRenderStyle(RenderStyle.WIREFRAME)
        assertEquals(RenderStyle.CLASSIC, state.renderStyle)
    }

    @Test
    fun readOnlyBlocksRangeAdjustment() {
        val state = MapState()
        state.readOnly = true
        state.adjustRange(-0.2f)
        assertEquals(1f, state.range01, 0f)
        state.readOnly = false
        state.adjustRange(-0.2f)
        assertEquals(0.8f, state.range01, 1e-4f)
    }

    @Test
    fun defaultAndResetPlaceBaseAtOnePointFiveMetersFrontAndFiftyCmBelowHead() {
        assertEquals(1.5f, MapState.USER_FRONT_DISTANCE_M, 0f)
        assertEquals(-0.5f, MapState.BASE_BELOW_HEAD_M, 0f)

        val state = MapState()
        val headPos = Vec3(0f, 1.6f, 0f)
        val headRot = quatFromEulerUnity(0f, 0f, 0f)
        state.placeBaseAtUserFront(headPos, headRot)
        assertEquals(0f, state.basePos.x, 1e-4f)
        assertEquals(1.1f, state.basePos.y, 1e-4f)
        assertEquals(-1.5f, state.basePos.z, 1e-4f)
        assertEquals(1f, state.baseRot.w, 1e-4f)
    }

    @Test
    fun defaultMarkerSitsOneMeterBelowHeadAlignedWithDeviceYaw() {
        assertEquals(1.0f, MapState.DEFAULT_MARKER_BELOW_HEAD_M, 0f)
        val headPos = Vec3(0.3f, 1.6f, -0.2f)
        val headRot = quatFromEulerUnity(8f, 90f, -4f)
        val (markerPos, markerRot) = defaultMarkerPose(headPos, headRot)
        assertEquals(0.3f, markerPos.x, 1e-4f)
        assertEquals(0.6f, markerPos.y, 1e-4f)
        assertEquals(-0.2f, markerPos.z, 1e-4f)
        val expectedFwd = rotate(yawOnlyAnchorRotation(headRot), Vec3(0f, 0f, -1f))
        val markerFwd = rotate(markerRot, Vec3(0f, 0f, -1f))
        assertEquals(expectedFwd.x, markerFwd.x, 1e-4f)
        assertEquals(0f, markerFwd.y, 1e-4f)
        assertEquals(expectedFwd.z, markerFwd.z, 1e-4f)
    }

    @Test
    fun baseOffsetFromDefaultMarkerMatchesFrontPlacement() {
        val headPos = Vec3(0.2f, 1.6f, 0.1f)
        val headRot = quatFromEulerUnity(0f, 35f, 0f)
        val (markerPos, markerRot) = defaultMarkerPose(headPos, headRot)
        val inv = markerRot.conjugate()
        val state = MapState()
        state.placeBaseAtUserFront(
            rotate(inv, headPos - markerPos),
            (inv * headRot).normalized()
        )
        // 标识点局部：基座在头前 1.5m、低于头 0.5m；头在标识点上方 1m → 基座相对标识点为前方 1.5m、上方 0.5m
        assertEquals(0f, state.basePos.x, 1e-3f)
        assertEquals(0.5f, state.basePos.y, 1e-3f)
        assertEquals(-1.5f, state.basePos.z, 1e-3f)
        val worldBase = markerPos + rotate(markerRot, state.basePos)
        val fwd = rotate(headRot, Vec3(0f, 0f, -1f))
        assertEquals(headPos.x + fwd.x * 1.5f, worldBase.x, 1e-3f)
        assertEquals(headPos.y - 0.5f, worldBase.y, 1e-3f)
        assertEquals(headPos.z + fwd.z * 1.5f, worldBase.z, 1e-3f)
    }

    @Test
    fun locatingWithIndexForwardKeepsBaseInFrontAndVisible() {
        val t0 = 1_000_000_000L
        for (yawDeg in listOf(0f, 90f, -135f)) {
            val headPos = Vec3(0f, 1.6f, 0f)
            val headRot = quatFromEulerUnity(0f, yawDeg, 0f)
            val headFwd = rotate(headRot, Vec3(0f, 0f, -1f))
            val (markerPos, markerRot) = defaultMarkerPose(headPos, headRot)
            val inv = markerRot.conjugate()
            val state = MapState()
            state.placeBaseAtUserFront(
                rotate(inv, headPos - markerPos),
                (inv * headRot).normalized()
            )
            // 定位：右手在胸前，食指指向与设备相同的正前方
            val locator = MarkerLocator()
            locator.start(t0)
            val thumb = headPos + rotate(headRot, Vec3(0.15f, -0.35f, -0.35f))
            val index = thumb + headFwd * 0.1f
            val r = locator.update(thumb, index, null, t0 + 100_000_000L)
            assertEquals(yawDeg, r.yawDeg!!, 0.01f)
            val markerQ = quatFromEulerUnity(0f, r.yawDeg!!, 0f)
            val worldBase = thumb + rotate(markerQ, state.basePos)
            // 基座仍在右手前方 1.5m、上方 0.5m（不会转到身后）
            val expected = thumb + headFwd * 1.5f + Vec3(0f, 0.5f, 0f)
            assertEquals(expected.x, worldBase.x, 1e-2f)
            assertEquals(expected.y, worldBase.y, 1e-2f)
            assertEquals(expected.z, worldBase.z, 1e-2f)
            assertTrue(worldBase.y > thumb.y)
            val baseFwd = rotate((markerQ * state.baseRot).normalized(), Vec3(0f, 0f, -1f))
            assertEquals(headFwd.x, baseFwd.x, 1e-3f)
            assertEquals(0f, baseFwd.y, 1e-3f)
            assertEquals(headFwd.z, baseFwd.z, 1e-3f)
        }
    }

    @Test
    fun resetBaseToUserFrontMovesBaseWithoutTouchingScaleOrRotation() {
        val state = sampleState()
        val headPos = Vec3(1f, 1.6f, 2f)
        val headRot = quatFromEulerUnity(0f, 90f, 0f)
        val fwd = rotate(headRot, Vec3(0f, 0f, -1f))
        state.resetBaseToUserFront(headPos, headRot)

        assertEquals(headPos.x + fwd.x * MapState.USER_FRONT_DISTANCE_M, state.basePos.x, 1e-4f)
        assertEquals(headPos.y + MapState.BASE_BELOW_HEAD_M, state.basePos.y, 1e-4f)
        assertEquals(headPos.z + fwd.z * MapState.USER_FRONT_DISTANCE_M, state.basePos.z, 1e-4f)
        val baseFwd = rotate(state.baseRot, Vec3(0f, 0f, -1f))
        assertEquals(fwd.x, baseFwd.x, 1e-4f)
        assertEquals(0f, baseFwd.y, 1e-4f)
        assertEquals(fwd.z, baseFwd.z, 1e-4f)
        // 只重置位置：位置偏移清零、跟随关闭，但缩放/旋转/内容平移保持不变
        assertEquals(0f, state.posX, 0f)
        assertEquals(0f, state.posY, 0f)
        assertEquals(0f, state.posDepth, 0f)
        assertFalse(state.followHead)
        assertEquals(1.7f, state.zoom, 0f)
        assertEquals(1.25f, state.mapScale, 0f)
        assertEquals(33f, state.contentYawDeg, 0f)
        assertEquals(-25f, state.rotYDeg, 0f)
        assertEquals(120f, state.panX, 0f)
        assertEquals(true, state.circle)
    }

    @Test
    fun resetViewToUserFrontAlsoResetsScaleAndRotation() {
        val state = sampleState()
        val headPos = Vec3(1f, 1.6f, 2f)
        val headRot = quatFromEulerUnity(0f, 90f, 0f)
        val fwd = rotate(headRot, Vec3(0f, 0f, -1f))
        state.resetViewToUserFront(headPos, headRot)

        assertEquals(headPos.x + fwd.x * MapState.USER_FRONT_DISTANCE_M, state.basePos.x, 1e-4f)
        assertEquals(headPos.y + MapState.BASE_BELOW_HEAD_M, state.basePos.y, 1e-4f)
        assertEquals(1f, state.zoom, 0f)
        assertEquals(1f, state.mapScale, 0f)
        assertEquals(0f, state.contentYawDeg, 0f)
        assertEquals(0f, state.rotXDeg, 0f)
        assertEquals(0f, state.rotYDeg, 0f)
        assertEquals(0f, state.rotZDeg, 0f)
        assertEquals(0f, state.panX, 0f)
        assertEquals(0f, state.panZ, 0f)
        assertFalse(state.circle)
        assertEquals(RegionOption.ALL, state.region)
        assertFalse(state.followHead)
    }

    @Test
    fun readOnlyBlocksEditingEntryPointsButApplySnapshotWorks() {
        val state = sampleState()
        state.lastAction = "before"
        val original = state.captureSnapshot()
        state.readOnly = true

        state.apply(com.gesturemap.spatial.gesture.slot.SlotProperty.MAP_ZOOM, 9.9f)
        assertEquals(original.zoom, state.zoom, 0f)

        state.toggleShape()
        assertEquals(original.circle, state.circle)

        state.focusRegion(RegionOption.ALL)
        assertEquals(original.region, state.region)

        state.resetView()
        assertEquals(original.zoom, state.zoom, 0f)
        assertEquals(original.panX, state.panX, 0f)

        state.enableFollow(Vec3.ZERO, Quat4(0f, 0f, 0f, 1f))
        assertTrue(state.followHead)
        state.disableFollow()
        assertTrue(state.followHead)

        // 观察者收到主机快照必须可写（绕过只读）
        val remote = MapState().apply {
            zoom = 2.2f
            followHead = false
            circle = false
            region = RegionOption.SWFC
        }.captureSnapshot()
        state.applySnapshot(remote)
        assertEquals(2.2f, state.zoom, 0f)
        assertFalse(state.followHead)
        assertFalse(state.circle)
        assertEquals(RegionOption.SWFC, state.region)
        // 快照应用不改本地 lastAction
        assertEquals("before", state.lastAction)
    }
}
